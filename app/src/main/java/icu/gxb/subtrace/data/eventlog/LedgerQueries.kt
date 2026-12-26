package icu.gxb.subtrace.data.eventlog

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import kotlinx.serialization.Serializable

internal data class RemainingDaily(val covered: DayRange, val days: Long, val cost: LedgerValue, val planned: Boolean,
    val hasKnownCost: Boolean) {
    val knownDaily: BigDecimal? get() = if (hasKnownCost && days > 0) cost.known.divide(BigDecimal.valueOf(days), 18, RoundingMode.HALF_UP) else null
    val daily: BigDecimal? get() = knownDaily?.takeIf { cost.complete }
}

internal data class RenewalDaily(val current: RemainingDaily, val next: RemainingDaily, val combined: RemainingDaily?)

internal data class LedgerReport(val interval: DayRange, val cash: LedgerValue, val amortized: LedgerValue,
    val adjustments: LedgerValue, val lifetime: LedgerValue, val unallocated: LedgerValue) {
    val consumptionTotal get() = amortized + adjustments
    val calendarDaily: BigDecimal? get() = if (consumptionTotal.complete && interval.days > 0)
        consumptionTotal.known.divide(BigDecimal.valueOf(interval.days), 18, RoundingMode.HALF_UP) else null
}

internal data class RenewalSuggestion(val amount: RecordedAmount.Known, val on: Long, val fromStandardPrice: Boolean)

internal data class PriceIncrease(val plan: LedgerId, val day: Long, val previous: RecordedAmount.Known, val current: RecordedAmount.Known,
    val fact: LedgerId)

@Serializable
internal enum class LedgerNoticeKind { RENEWAL, ESTIMATED_RENEWAL, EXPIRY, TRIAL_END, FIRST_CHARGE, GRACE_END, ADDON_END, PRICE_INCREASE, SERVICE_START, PAUSE_END, PLAN_CHANGE, CASH_PENDING }
internal data class LedgerNotice(val subscription: LedgerId, val fact: LedgerId, val version: LedgerId, val day: Long, val kind: LedgerNoticeKind)

internal class LedgerQueries(private val ledger: CompiledLedger) {
    private val entitlements = ledger.entitlements.values.groupBy { it.subscription }
    private val allocationsBySubscription = ledger.allocations.mapNotNull { allocation ->
        allocation.destination.reference?.let(ledger.entitlements::get)?.subscription?.let { it to allocation }
    }.groupBy({ it.first }, { it.second })
    private val costsByEntitlement = ledger.costs.groupBy { it.entitlement }
    private val costsBySubscription = ledger.costs.groupBy { ledger.entitlements.getValue(it.entitlement).subscription }
    private val adjustmentsBySubscription = ledger.entries.filter { it.kind in setOf(AllocationTargetKind.LOSS,
        AllocationTargetKind.REFUND_ADJUSTMENT, AllocationTargetKind.EXCHANGE_ADJUSTMENT) }.groupBy { it.subscription }
    private val renewalChanges = ledger.facts.activeFacts.mapNotNull { fact ->
        when (val payload = fact.payload) {
            is LedgerEventPayload.RenewalCancel -> payload.subscription to Triple(payload.effective.day.toEpochDay(), fact.position, false)
            is LedgerEventPayload.RenewalResume -> payload.subscription to Triple(payload.effective.day.toEpochDay(), fact.position, true)
            else -> null
        }
    }.groupBy({ it.first }, { it.second })
    private val schedules = ledger.facts.activeFacts.mapNotNull { fact -> (fact.payload as? LedgerEventPayload.PlanSchedule)?.let { fact to it } }
        .groupBy { it.second.subscription }
    private val prices = ledger.facts.effectivePlanPrices()
    private val ended = ledger.facts.activeFacts.mapNotNull { (it.payload as? LedgerEventPayload.EntitlementEnd)?.entitlement }.toSet()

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
            dailyCosts(eligible, interval, today < segment.start)
        }
    }

    private fun dailyCosts(periods: List<EntitlementTimeline>, interval: DayRange, planned: Boolean): RemainingDaily {
        val days = periods.flatMap { it.amortizationDays }.mapNotNull { it.intersection(interval) }.unionRanges().sumOf(DayRange::days)
        val amounts = periods.flatMap { costsByEntitlement[it.id].orEmpty() }
            .filter { cost -> cost.currentDays.any { it.intersection(interval) != null } }
            .map { it.between(interval.start, interval.end) }
        return RemainingDaily(interval, days, ledger.exchange.displayValue(amounts.totalValue()), planned,
            hasKnownCost = amounts.any { it.complete || it.known.signum() != 0 })
    }

    /** 两期分别使用各自主权益的完整服务期。合并值与详情页共用从今天开始的连续区间。 */
    fun renewalDaily(renewal: LedgerId, today: Long): RenewalDaily? {
        val next = ledger.entitlements.getValue(renewal)
        if (next.lifetime || next.definition.start <= today || next.definition.coverage != CoverageKind.PRIMARY) return null
        val current = primary(next.subscription).singleOrNull { !it.lifetime && it.activeOn(today) } ?: return null
        fun period(item: EntitlementTimeline) = dailyCosts(listOf(item),
            DayRange(item.definition.start, requireNotNull(item.actualEnd)), item.definition.start > today)
        val combined = remainingDaily(next.subscription, today)?.takeIf { today in it.covered && next.definition.start in it.covered }
        return RenewalDaily(period(current), period(next), combined)
    }

    fun renewalEnabled(subscription: LedgerId, today: Long): Boolean {
        val record = requireNotNull(ledger.subscriptions[subscription])
        if (record.archived || record.removed) return false
        val changes = renewalChanges[subscription].orEmpty().filter { it.first <= today }
        return changes.maxWithOrNull(compareBy({ it.first }, { it.second }))?.third ?: true
    }

    private fun primary(subscription: LedgerId) = entitlements[subscription].orEmpty().filter { it.definition.coverage == CoverageKind.PRIMARY }

    private fun primaryRanges(subscription: LedgerId): List<DayRange> = primary(subscription).mapNotNull { timeline ->
        if (timeline.lifetime) null else timeline.actualEnd?.takeIf { it > timeline.definition.start }?.let { DayRange(timeline.definition.start, it) }
    }.unionRanges()

    fun coverageEnd(subscription: LedgerId, today: Long): Long? {
        if (primary(subscription).any { it.lifetime && it.definition.start <= today && (it.actualEnd == null || it.actualEnd > today) }) return null
        val ranges = primaryRanges(subscription)
        ranges.firstOrNull { today in it }?.let { return it.end }
        // 登记当天已经到期的权益仍有到期日，服务天数保持为零。
        val recorded = primary(subscription).filter { it.definition.unknownStart && it.actualEnd == it.definition.start &&
            it.definition.start <= today }.maxOfOrNull { it.definition.start }
        return listOfNotNull(ranges.lastOrNull { it.end <= today }?.end, recorded).maxOrNull()
    }

    /** 从购买指定的日期接续当前连续主权益，已过期或尚未生效的权益保留各自的日期。 */
    fun bundleMemberStart(subscription: LedgerId, from: Long): Long =
        coverageEnd(subscription, from)?.coerceAtLeast(from) ?: from

    fun nextServiceStart(subscription: LedgerId, today: Long): Long? = listOfNotNull(
        primaryRanges(subscription).firstOrNull { it.start > today }?.start,
        primary(subscription).filter { it.lifetime && it.definition.start > today }.minOfOrNull { it.definition.start },
    ).minOrNull()

    private fun effectiveSchedule(subscription: LedgerId, today: Long): Pair<EffectiveFact, LedgerEventPayload.PlanSchedule>? =
        schedules[subscription].orEmpty().filter { it.second.from.day.toEpochDay() <= today }
            .maxWithOrNull(compareBy({ it.second.from.day }, { it.first.position }))

    fun billingRuleOn(subscription: LedgerId, day: Long): LedgerEventPayload.PlanSchedule? = effectiveSchedule(subscription, day)?.second

    fun estimatedRenewalDate(subscription: LedgerId, today: Long): Long? =
        effectiveSchedule(subscription, today)?.second?.takeIf { it.estimated }
            ?.let { schedule -> schedule.term.endFrom(schedule.anchor.origin.day, schedule.anchor).toEpochDay() }

    fun renewalDate(subscription: LedgerId, today: Long): Long? {
        if (primary(subscription).any { it.lifetime && it.definition.start <= today && (it.actualEnd == null || it.actualEnd > today) }) return null
        return coverageEnd(subscription, today) ?: if (primary(subscription).isEmpty()) estimatedRenewalDate(subscription, today) else null
    }

    private fun notice(subscription: LedgerId, fact: LedgerId, day: Long, kind: LedgerNoticeKind): LedgerNotice =
        LedgerNotice(subscription, fact, ledger.facts.facts.getValue(fact).version, day, kind)

    fun notices(today: Long): List<LedgerNotice> = buildList {
        for ((id, subscription) in ledger.subscriptions) {
            if (subscription.archived || subscription.removed) continue
            val end = coverageEnd(id, today)
            val next = nextServiceStart(id, today)
            if (end != null && end >= today - 7 && (end >= today || next == null)) {
                val ending = primary(id).filter { !it.lifetime && it.actualEnd == end }.maxWithOrNull(compareBy({ it.definition.start }, { it.id.value }))
                if (ending != null && ending.definition.source !in setOf(EntitlementSource.TRIAL, EntitlementSource.GRACE)) {
                    add(notice(id, ending.id, end, if (renewalEnabled(id, today)) LedgerNoticeKind.RENEWAL else LedgerNoticeKind.EXPIRY))
                }
            } else if (end == null && primary(id).isEmpty() && renewalEnabled(id, today)) {
                val schedule = effectiveSchedule(id, today)
                val estimate = estimatedRenewalDate(id, today)
                if (schedule != null && estimate != null && estimate >= today - 7) add(notice(id, schedule.first.id, estimate, LedgerNoticeKind.ESTIMATED_RENEWAL))
            }
            if (next != null) {
                val starting = primary(id).filter { it.definition.start == next }.minByOrNull { it.id.value }
                if (starting != null) add(notice(id, starting.id, next, LedgerNoticeKind.SERVICE_START))
            }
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
            if (kind == LedgerNoticeKind.TRIAL_END) {
                if (timeline.id in ended || timeline.actualEnd != timeline.plannedEnd) continue
                val trial = ledger.facts.facts.getValue(timeline.id).payload as LedgerEventPayload.EntitlementTrial
                val paid = allocationsBySubscription[timeline.subscription].orEmpty().any { allocation ->
                    val target = allocation.destination.reference?.let { ledger.entitlements[it] }
                    val cash = ledger.cash.getValue(allocation.cash)
                    target?.subscription == timeline.subscription && target.definition.plan == (timeline.definition.conversionPlan ?: timeline.definition.plan) &&
                        target.definition.source == EntitlementSource.GRANT && target.definition.coverage == CoverageKind.PRIMARY &&
                        target.definition.start >= requireNotNull(timeline.actualEnd) &&
                        cash.on >= timeline.definition.start
                }
                if (paid) continue
                if (renewalEnabled(timeline.subscription, today)) trial.firstChargeDate?.takeIf { it.day.toEpochDay() >= today - 7 }
                    ?.let { add(notice(timeline.subscription, timeline.id, it.day.toEpochDay(), LedgerNoticeKind.FIRST_CHARGE)) }
            }
            if (kind != null && requireNotNull(timeline.actualEnd) >= today - 7) add(notice(timeline.subscription, timeline.id, timeline.actualEnd, kind))
        }
        for (cash in ledger.cash.values) {
            val owner = cash.subscription ?: continue
            val subscription = ledger.subscriptions[owner] ?: continue
            if (subscription.archived || subscription.removed || cash.original != RecordedAmount.Pending) continue
            val event = ledger.facts.facts.getValue(cash.id).payload as LedgerEventPayload.CashPay
            val day = event.pendingReminder?.day?.toEpochDay() ?: continue
            add(notice(owner, cash.id, day, LedgerNoticeKind.CASH_PENDING))
        }
        for (price in priceIncreases()) if (price.day >= today - 7) {
            val plan = ledger.plans.getValue(price.plan)
            val subscription = ledger.subscriptions.getValue(plan.subscription)
            if (!subscription.archived && !subscription.removed) add(notice(plan.subscription, price.fact, price.day, LedgerNoticeKind.PRICE_INCREASE))
        }
        val resumes = ledger.facts.activeFacts.mapNotNull { fact -> (fact.payload as? LedgerEventPayload.EntitlementResume)?.let { it.pause to it.on.day.toEpochDay() } }
            .groupBy({ it.first }, { it.second }).mapValues { (_, days) -> days.min() }
        for (fact in ledger.facts.activeFacts) {
            val pause = fact.payload as? LedgerEventPayload.EntitlementPause ?: continue
            val timeline = ledger.entitlements.getValue(pause.entitlement)
            val subscription = ledger.subscriptions.getValue(timeline.subscription)
            val resumed = resumes[fact.id]
            val end = resumed ?: pause.end.day.toEpochDay()
            if (!subscription.removed && !subscription.archived && end >= today && (timeline.actualEnd == null || end < timeline.actualEnd)) {
                add(notice(timeline.subscription, fact.id, end, LedgerNoticeKind.PAUSE_END))
            }
        }
        for ((id, entries) in schedules) {
            val subscription = ledger.subscriptions.getValue(id)
            if (subscription.archived || subscription.removed) continue
            val dates = entries.groupBy { it.second.from }.values.map { versions -> versions.maxBy { it.first.position } }.sortedBy { it.second.from.day }
            for ((previous, next) in dates.zipWithNext()) {
                val day = next.second.from.day.toEpochDay()
                if (day >= today && (next.second.plan != previous.second.plan || next.second.term != previous.second.term)) {
                    add(notice(id, next.first.id, day, LedgerNoticeKind.PLAN_CHANGE))
                }
            }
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
                    PriceIncrease(current.price.plan, current.price.from.day.toEpochDay(), earlier, later, current.fact.id) else null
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
