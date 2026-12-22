package icu.gxb.subtrace.data.eventlog

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

internal data class RemainingDaily(val covered: DayRange, val days: Long, val cost: LedgerValue, val planned: Boolean) {
    val daily: BigDecimal? get() = if (cost.complete && days > 0) cost.known.divide(BigDecimal.valueOf(days), 18, RoundingMode.HALF_UP) else null
}

internal data class LedgerReport(val interval: DayRange, val cash: LedgerValue, val amortized: LedgerValue,
    val adjustments: LedgerValue, val lifetime: LedgerValue, val unallocated: LedgerValue) {
    val consumptionTotal get() = amortized + adjustments
    val calendarDaily: BigDecimal? get() = if (consumptionTotal.complete && interval.days > 0)
        consumptionTotal.known.divide(BigDecimal.valueOf(interval.days), 18, RoundingMode.HALF_UP) else null
}

internal data class RenewalSuggestion(val amount: RecordedAmount.Known, val on: Long, val fromStandardPrice: Boolean)

internal data class PriceIncrease(val plan: LedgerId, val day: Long, val previous: RecordedAmount.Known, val current: RecordedAmount.Known)

internal enum class LedgerNoticeKind { RENEWAL, EXPIRY, TRIAL_END, FIRST_CHARGE, GRACE_END, ADDON_END, PRICE_INCREASE }
internal data class LedgerNotice(val subscription: LedgerId, val fact: LedgerId, val day: Long, val kind: LedgerNoticeKind)

internal class LedgerQueries(private val ledger: CompiledLedger) {
    private val entitlements = ledger.entitlements.values.groupBy { it.subscription }
    private val costsByEntitlement = ledger.costs.groupBy { it.entitlement }
    private val costsBySubscription = ledger.costs.groupBy { ledger.entitlements.getValue(it.entitlement).subscription }
    private val adjustmentsBySubscription = ledger.entries.filter { it.kind in setOf(AllocationTargetKind.LOSS,
        AllocationTargetKind.REFUND_ADJUSTMENT, AllocationTargetKind.EXCHANGE_ADJUSTMENT) }.groupBy { it.subscription }
    private val renewalChanges = ledger.facts.activeFacts.mapNotNull { fact ->
        when (val payload = fact.payload) {
            is LedgerEventPayload.RenewalCancel -> payload.subscription to (payload.effective.day.toEpochDay() to false)
            is LedgerEventPayload.RenewalResume -> payload.subscription to (payload.effective.day.toEpochDay() to true)
            else -> null
        }
    }.groupBy({ it.first }, { it.second })
    private val estimatedSchedules = ledger.facts.activeFacts.mapNotNull { it.payload as? LedgerEventPayload.PlanSchedule }
        .filter { it.estimated }.groupBy { it.subscription }
    private val prices = ledger.facts.effectivePlanPrices()

    fun priceHistory(subscription: LedgerId): List<EffectivePlanPrice> = prices.filter { ledger.plans[it.price.plan]?.subscription == subscription }

    fun entitlementCost(id: LedgerId): LedgerValue {
        val timeline = ledger.entitlements.getValue(id)
        val value = if (timeline.lifetime) {
            ledger.entries.filter { it.entitlement == id && it.kind == AllocationTargetKind.LIFETIME }.map { it.value }.totalValue()
        } else {
            costsByEntitlement[id].orEmpty().map { it.between(Long.MIN_VALUE, Long.MAX_VALUE) }.totalValue()
        }
        return ledger.exchange.displayValue(value)
    }

    fun remainingCost(id: LedgerId, on: Long): LedgerValue = ledger.exchange.displayValue(
        costsByEntitlement[id].orEmpty().map { it.remaining(on) }.totalValue())

    fun activeOn(subscription: LedgerId, day: Long): Boolean = entitlements[subscription].orEmpty().any { it.activeOn(day) }

    fun costOn(subscription: LedgerId, day: Long): LedgerValue? {
        val costs = costsBySubscription[subscription].orEmpty().filter { cost -> cost.currentDays.any { day in it } }
        val entries = adjustmentsBySubscription[subscription].orEmpty().filter { it.date == day }
        if (costs.isEmpty() && entries.isEmpty()) return null
        return ledger.exchange.displayValue(costs.map { it.between(day, day + 1) }.totalValue() + entries.map { it.value }.totalValue())
    }

    fun remainingDaily(subscription: LedgerId, today: Long): RemainingDaily? = remainingDailySegments(subscription, today).firstOrNull()

    fun remainingDailySegments(subscription: LedgerId, today: Long): List<RemainingDaily> {
        val own = entitlements[subscription].orEmpty()
        if (own.any { it.lifetime && it.activeOn(today) }) return emptyList()
        val primary = own.filter { !it.lifetime && it.definition.coverage == CoverageKind.PRIMARY }
        val consecutive = primary.mapNotNull { timeline -> timeline.actualEnd?.let { DayRange(timeline.definition.start, it) } }.unionRanges()
        return consecutive.filter { it.end > today }.map { segment ->
            val interval = DayRange(maxOf(segment.start, today), segment.end)
            val eligible = own.filter { !it.lifetime && it.definition.start < interval.end && (it.actualEnd ?: Long.MIN_VALUE) > interval.start }
            val days = eligible.flatMap { it.amortizationDays }.mapNotNull { it.intersection(interval) }.unionRanges().sumOf(DayRange::days)
            val ids = eligible.map { it.id }.toSet()
            val value = ids.flatMap { costsByEntitlement[it].orEmpty() }.map { it.between(interval.start, interval.end) }.totalValue()
            RemainingDaily(interval, days, ledger.exchange.displayValue(value), today < segment.start)
        }
    }

    fun renewalEnabled(subscription: LedgerId, today: Long): Boolean {
        val record = requireNotNull(ledger.subscriptions[subscription])
        if (record.archived || record.removed) return false
        val changes = renewalChanges[subscription].orEmpty().filter { it.first <= today }
        return changes.sortedBy { it.first }.lastOrNull()?.second ?: true
    }

    fun coverageEnd(subscription: LedgerId, today: Long): Long? {
        val own = entitlements[subscription].orEmpty().filter { it.definition.coverage == CoverageKind.PRIMARY }
        if (own.any { it.lifetime && it.activeOn(today) }) return null
        val ranges = own.filter { !it.lifetime }.map { DayRange(it.definition.start, requireNotNull(it.actualEnd)) }.unionRanges()
        return ranges.firstOrNull { it.end > today }?.end ?: ranges.lastOrNull()?.end
    }

    fun estimatedRenewalDate(subscription: LedgerId, today: Long): Long? =
        estimatedSchedules[subscription].orEmpty().filter { it.from.day.toEpochDay() <= today }.maxByOrNull { it.from.day }
            ?.let { schedule -> schedule.term.endFrom(schedule.anchor.origin.day, schedule.anchor).toEpochDay() }

    fun renewalDate(subscription: LedgerId, today: Long): Long? {
        if (entitlements[subscription].orEmpty().any { it.lifetime && it.activeOn(today) }) return null
        return coverageEnd(subscription, today) ?: estimatedRenewalDate(subscription, today)
    }

    fun notices(today: Long): List<LedgerNotice> = buildList {
        for ((id, subscription) in ledger.subscriptions) {
            if (subscription.archived || subscription.removed) continue
            val end = renewalDate(id, today)
            if (end != null) add(LedgerNotice(id, id, end, if (renewalEnabled(id, today)) LedgerNoticeKind.RENEWAL else LedgerNoticeKind.EXPIRY))
        }
        for (timeline in ledger.entitlements.values) {
            val subscription = ledger.subscriptions.getValue(timeline.subscription)
            if (subscription.archived || subscription.removed || timeline.actualEnd == null) continue
            val kind = when {
                timeline.definition.source == EntitlementSource.TRIAL -> LedgerNoticeKind.TRIAL_END
                timeline.definition.source == EntitlementSource.GRACE -> LedgerNoticeKind.GRACE_END
                timeline.definition.coverage == CoverageKind.ADDON -> LedgerNoticeKind.ADDON_END
                else -> null
            }
            if (kind != null) add(LedgerNotice(timeline.subscription, timeline.id, requireNotNull(timeline.actualEnd), kind))
            if (timeline.definition.source == EntitlementSource.TRIAL && renewalEnabled(timeline.subscription, today)) {
                val trial = ledger.facts.facts.getValue(timeline.id).payload as LedgerEventPayload.EntitlementTrial
                trial.firstChargeDate?.let { add(LedgerNotice(timeline.subscription, timeline.id, it.day.toEpochDay(), LedgerNoticeKind.FIRST_CHARGE)) }
            }
        }
        for (price in priceIncreases()) if (price.day >= today) {
            val plan = ledger.plans.getValue(price.plan)
            val subscription = ledger.subscriptions.getValue(plan.subscription)
            if (!subscription.archived && !subscription.removed) add(LedgerNotice(plan.subscription, plan.id, price.day, LedgerNoticeKind.PRICE_INCREASE))
        }
    }.distinct().sortedWith(compareBy({ it.day }, { it.subscription.value }, { it.kind }))

    fun suggestPrice(plan: LedgerId, term: BillingPeriod, day: Long): RenewalSuggestion? {
        val price = prices.priceOn(plan, term, day)?.price
        if (price != null) return (price.amount as? RecordedAmount.Known)?.let { RenewalSuggestion(it, price.from.day.toEpochDay(), true) }
        val upgradeTargets = ledger.upgrades.map { it.target }.toSet()
        val allocatedCash = ledger.allocations.groupingBy { it.cash }.eachCount()
        val refundedCash = ledger.refunds.values.mapTo(mutableSetOf()) { it.payment }
        val receipts = ledger.allocations.mapNotNull { allocation ->
            val entitlement = allocation.destination.reference?.let { ledger.entitlements[it] } ?: return@mapNotNull null
            val payment = ledger.cash.getValue(allocation.cash)
            val amount = payment.original as? RecordedAmount.Known ?: return@mapNotNull null
            if (entitlement.definition.plan == plan && entitlement.definition.period == term && entitlement.id !in upgradeTargets &&
                payment.bundle == null && payment.source in setOf(CashSource.MANUAL, CashSource.AUTOMATIC) && payment.on <= day &&
                amount.value.number.signum() > 0 && allocation.amount == payment.value && allocatedCash[payment.id] == 1 &&
                payment.id !in refundedCash) RenewalSuggestion(amount, payment.on, false)
            else null
        }
        return receipts.maxByOrNull { it.on }
    }

    fun priceIncreases(): List<PriceIncrease> {
        return prices.groupBy { it.price.plan to it.price.term }.values.flatMap { group ->
            group.zipWithNext().mapNotNull { (previous, current) ->
                val earlier = previous.price.amount as? RecordedAmount.Known ?: return@mapNotNull null
                val later = current.price.amount as? RecordedAmount.Known ?: return@mapNotNull null
                if (later.currency == earlier.currency && later.value.number > earlier.value.number)
                    PriceIncrease(current.price.plan, current.price.from.day.toEpochDay(), earlier, later) else null
            }
        }.sortedWith(compareBy({ it.day }, { it.plan.value }))
    }

    fun report(from: Long, to: Long): LedgerReport {
        val interval = DayRange(from, to)
        val inputs = LedgerReportInputs(ledger)
        val movements = inputs.cash(interval)
        val cash = movements.map { it.signedValue }.totalValue()
        val amortized = inputs.costs.map { it.between(from, to) }.totalValue()
        val entries = inputs.entries(interval)
        fun sumKinds(vararg kinds: AllocationTargetKind): LedgerValue = entries.filter { it.kind in kinds }.map { it.value }.totalValue()
        return LedgerReport(interval, ledger.exchange.displayValue(cash), ledger.exchange.displayValue(amortized),
            ledger.exchange.displayValue(sumKinds(AllocationTargetKind.LOSS, AllocationTargetKind.REFUND_ADJUSTMENT, AllocationTargetKind.EXCHANGE_ADJUSTMENT)),
            ledger.exchange.displayValue(sumKinds(AllocationTargetKind.LIFETIME)), ledger.exchange.displayValue(inputs.unallocated(interval, movements)))
    }
}
