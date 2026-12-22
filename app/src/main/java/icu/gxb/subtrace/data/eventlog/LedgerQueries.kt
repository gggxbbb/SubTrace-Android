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
    fun entitlementCost(id: LedgerId): LedgerValue {
        val timeline = ledger.entitlements.getValue(id)
        val value = if (timeline.lifetime) {
            ledger.entries.filter { it.entitlement == id && it.kind == AllocationTargetKind.LIFETIME }.map { it.value }.totalValue()
        } else {
            ledger.costs.filter { it.entitlement == id }.map { it.between(Long.MIN_VALUE, Long.MAX_VALUE) }.totalValue()
        }
        return ledger.exchange.displayValue(value)
    }

    fun remainingCost(id: LedgerId, on: Long): LedgerValue = ledger.exchange.displayValue(
        ledger.costs.filter { it.entitlement == id }.map { it.remaining(on) }.totalValue())

    fun activeOn(subscription: LedgerId, day: Long): Boolean = ledger.entitlements.values.any {
        it.subscription == subscription && it.activeOn(day)
    }

    fun remainingDaily(subscription: LedgerId, today: Long): RemainingDaily? = remainingDailySegments(subscription, today).firstOrNull()

    fun remainingDailySegments(subscription: LedgerId, today: Long): List<RemainingDaily> {
        val own = ledger.entitlements.values.filter { it.subscription == subscription }
        if (own.any { it.lifetime && it.activeOn(today) }) return emptyList()
        val primary = own.filter { !it.lifetime && it.definition.coverage == CoverageKind.PRIMARY }
        val consecutive = primary.mapNotNull { timeline -> timeline.actualEnd?.let { DayRange(timeline.definition.start, it) } }.unionRanges()
        return consecutive.filter { it.end > today }.map { segment ->
            val interval = DayRange(maxOf(segment.start, today), segment.end)
            val eligible = own.filter { !it.lifetime && it.definition.start < interval.end && (it.actualEnd ?: Long.MIN_VALUE) > interval.start }
            val days = eligible.flatMap { it.amortizationDays }.mapNotNull { it.intersection(interval) }.unionRanges().sumOf(DayRange::days)
            val ids = eligible.map { it.id }.toSet()
            val value = ledger.costs.filter { it.entitlement in ids }.map { it.between(interval.start, interval.end) }.totalValue()
            RemainingDaily(interval, days, ledger.exchange.displayValue(value), today < segment.start)
        }
    }

    fun renewalEnabled(subscription: LedgerId, today: Long): Boolean {
        val record = requireNotNull(ledger.subscriptions[subscription])
        if (record.archived || record.removed) return false
        val changes = ledger.facts.activeFacts.mapNotNull { fact ->
            when (val payload = fact.payload) {
                is LedgerEventPayload.RenewalCancel -> if (payload.subscription == subscription) payload.effective.day.toEpochDay() to false else null
                is LedgerEventPayload.RenewalResume -> if (payload.subscription == subscription) payload.effective.day.toEpochDay() to true else null
                else -> null
            }
        }.filter { it.first <= today }.toList()
        return changes.sortedBy { it.first }.lastOrNull()?.second ?: true
    }

    fun renewalDate(subscription: LedgerId, today: Long): Long? {
        val own = ledger.entitlements.values.filter { it.subscription == subscription && it.definition.coverage == CoverageKind.PRIMARY }
        if (own.any { it.lifetime && it.activeOn(today) }) return null
        val ranges = own.filter { !it.lifetime }.map { DayRange(it.definition.start, requireNotNull(it.actualEnd)) }.unionRanges()
        return ranges.firstOrNull { it.end > today }?.end ?: ranges.lastOrNull()?.end
            ?: ledger.facts.activeFacts.mapNotNull { it.payload as? LedgerEventPayload.PlanSchedule }
                .filter { it.subscription == subscription && it.estimated && it.from.day.toEpochDay() <= today }
                .toList().sortedBy { it.from.day }.lastOrNull()?.let { schedule -> schedule.term.endFrom(schedule.anchor.origin.day, schedule.anchor).toEpochDay() }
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
        val prices = ledger.facts.activeFacts.mapNotNull { it.payload as? LedgerEventPayload.PlanPrice }
            .filter { it.plan == plan && it.term == term && it.from.day.toEpochDay() <= day }.toList()
        val price = prices.maxByOrNull { it.from.day }
        if (price != null) return (price.amount as? RecordedAmount.Known)?.let { RenewalSuggestion(it, price.from.day.toEpochDay(), true) }
        val upgradeTargets = ledger.upgrades.map { it.target }.toSet()
        val receipts = ledger.allocations.mapNotNull { allocation ->
            val entitlement = allocation.destination.reference?.let { ledger.entitlements[it] } ?: return@mapNotNull null
            val payment = ledger.cash.getValue(allocation.cash)
            val amount = payment.original as? RecordedAmount.Known ?: return@mapNotNull null
            if (entitlement.definition.plan == plan && entitlement.definition.period == term && entitlement.id !in upgradeTargets &&
                payment.bundle == null && payment.source in setOf(CashSource.MANUAL, CashSource.AUTOMATIC) && payment.on <= day &&
                amount.value.number.signum() > 0 && ledger.refunds.values.none { it.payment == payment.id }) RenewalSuggestion(amount, payment.on, false)
            else null
        }
        return receipts.maxByOrNull { it.on }
    }

    fun priceIncreases(): List<PriceIncrease> {
        val prices = ledger.facts.activeFacts.mapNotNull { it.payload as? LedgerEventPayload.PlanPrice }
            .mapNotNull { price -> (price.amount as? RecordedAmount.Known)?.let { price to it } }.toList()
        return prices.groupBy { (price, amount) -> Triple(price.plan, price.term, amount.currency) }.values.flatMap { group ->
            group.sortedBy { it.first.from.day }.zipWithNext().mapNotNull { (previous, current) ->
                if (current.second.value.number > previous.second.value.number) PriceIncrease(current.first.plan, current.first.from.day.toEpochDay(), previous.second, current.second) else null
            }
        }.sortedWith(compareBy({ it.day }, { it.plan.value }))
    }

    fun report(from: Long, to: Long): LedgerReport {
        val interval = DayRange(from, to)
        fun included(id: LedgerId?): Boolean {
            if (id == null) return true
            val subscription = ledger.subscriptions[id] ?: return false
            if (subscription.removed && !subscription.retainCash) return false
            return subscription.profile.reportIncluded ?: !subscription.archived
        }
        val purchases = ledger.facts.activeFacts.mapNotNull { it.payload as? BundlePurchase }.associateBy { it.cash }
        fun owners(payment: LedgerCash): List<LedgerId> = purchases[payment.id]?.members.orEmpty()
            .mapNotNull { ledger.entitlements[it]?.subscription }
        fun pending(payment: LedgerId): LedgerValue = ledger.entries.filter { it.fact == payment && it.kind == AllocationTargetKind.UNALLOCATED }.map { it.value }.totalValue()
        val paid = ledger.cash.values.filter { it.on in interval }.map { payment ->
            if (payment.bundle == null) {
                if (included(payment.subscription)) payment.value else LedgerValue.ZERO
            } else {
                val parts = ledger.allocations.filter { it.cash == payment.id }
                val targetIds = owners(payment)
                when {
                    targetIds.isNotEmpty() && targetIds.all(::included) -> payment.value
                    targetIds.none(::included) -> LedgerValue.ZERO
                    else -> {
                        val known = parts.filter { allocation -> allocation.destination.reference?.let(ledger.entitlements::get)?.subscription?.let(::included) == true }
                            .map { it.amount }.totalValue()
                        val undistributed = pending(payment.id)
                        if (undistributed.known.signum() != 0 || !undistributed.complete) known.withUnknown(payment.id, UnknownReason.ALLOCATION) else known
                    }
                }
            }
        }.totalValue()
        val returned = ledger.refunds.values.filter { it.on in interval && it.purpose != RefundPurpose.MERCHANT_BALANCE }.map { refund ->
            val payment = ledger.cash.getValue(refund.payment)
            val owner = refund.entitlement?.let { ledger.entitlements[it]?.subscription } ?: payment.subscription
            if (owner != null || payment.bundle == null) {
                if (included(owner)) refund.value else LedgerValue.ZERO
            } else {
                val targetIds = owners(payment)
                when {
                    targetIds.isNotEmpty() && targetIds.all(::included) -> refund.value
                    targetIds.none(::included) -> LedgerValue.ZERO
                    else -> LedgerValue.unknown(refund.id, UnknownReason.ALLOCATION)
                }
            }
        }.totalValue()
        val amortized = ledger.costs.filter { included(ledger.entitlements.getValue(it.entitlement).subscription) }.map { it.between(from, to) }.totalValue()
        val entries = ledger.entries.filter { it.date in interval && included(it.subscription) }
        fun sumKinds(vararg kinds: AllocationTargetKind): LedgerValue = entries.filter { it.kind in kinds }.map { it.value }.totalValue()
        return LedgerReport(interval, ledger.exchange.displayValue(paid - returned), ledger.exchange.displayValue(amortized),
            ledger.exchange.displayValue(sumKinds(AllocationTargetKind.LOSS, AllocationTargetKind.REFUND_ADJUSTMENT, AllocationTargetKind.EXCHANGE_ADJUSTMENT)),
            ledger.exchange.displayValue(sumKinds(AllocationTargetKind.LIFETIME)), ledger.exchange.displayValue(sumKinds(AllocationTargetKind.UNALLOCATED)))
    }
}
