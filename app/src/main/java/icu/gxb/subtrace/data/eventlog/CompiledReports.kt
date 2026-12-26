package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.Report
import icu.gxb.subtrace.domain.ReportCategory
import icu.gxb.subtrace.domain.ReportDay
import icu.gxb.subtrace.domain.ReportExpenseKind
import icu.gxb.subtrace.domain.ReportItem
import icu.gxb.subtrace.domain.ReportPayment
import icu.gxb.subtrace.domain.ReportService
import icu.gxb.subtrace.domain.ReportServiceDaily
import icu.gxb.subtrace.domain.Reports
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Overview
import icu.gxb.subtrace.domain.Renewal
import icu.gxb.subtrace.domain.SubscriptionStatus
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate

internal fun compiledOverview(ledger: CompiledLedger, state: LedgerState, today: Long, queries: LedgerQueries = LedgerQueries(ledger)): Overview {
    val date = LocalDate.ofEpochDay(today)
    val month = date.withDayOfMonth(1)
    val earliest = (ledger.entitlements.values.asSequence().map { it.definition.start } + ledger.cash.values.asSequence().map { it.on } +
        ledger.entries.asSequence().map { it.date }).filter { it <= today }.minOrNull() ?: today
    val reports = CompiledReports(ledger, today)
    val recent = reports.calculate(maxOf(today - 29, earliest), today + 1)
    val monthly = reports.calculate(month.toEpochDay(), today + 1)
    val previous = reports.calculate(month.minusMonths(1).toEpochDay(), date.minusMonths(1).toEpochDay() + 1)
    val active = state.subscriptions.values.filter { it.status != SubscriptionStatus.ARCHIVED && queries.activeOn(LedgerId(it.id), today) }.mapTo(mutableSetOf()) { it.id }
    val renewals = state.subscriptions.values.filter { queries.renewalEnabled(LedgerId(it.id), today) }.mapNotNull { subscription ->
        val id = LedgerId(subscription.id)
        queries.renewalDate(id, today)?.takeUnless { it < today && queries.nextServiceStart(id, today) != null }
            ?.let { Renewal(subscription, it, queries.coverageEnd(id, today) == null) }
    }.sortedWith(compareBy(Renewal::day, { it.subscription.name }, { it.subscription.id }))
    return Overview(monthly.baseCurrency, recent.days.last().amortized, monthly.totalPaid, monthly.totalPaid - previous.totalPaid, recent, active,
        renewals.filter { it.day in (today + 1)..(today + 30) }, renewals.lastOrNull { it.day <= today }, monthly,
        monthly.unknownCashCount == 0 && previous.unknownCashCount == 0)
}

private data class CostGroup(val subscription: LedgerId?, val plan: LedgerId?, val kind: ReportExpenseKind)

/** 报表展示数据直接由已编译的现金、摊销日期和费用调整产生。 */
internal class CompiledReports(private val ledger: CompiledLedger, private val today: Long? = null) {
    private val inputs = LedgerReportInputs(ledger)
    private val bundleNames = ledger.facts.activeFacts.mapNotNull { it.payload as? BundleDefine }.associate { it.bundle to it.name }
    private val currency = ledger.exchange.display.code.value

    private fun display(value: LedgerValue): LedgerValue = ledger.exchange.displayValue(value)

    private fun reasons(value: LedgerValue): List<String> = value.unknown.map { it.reason }.distinct().sorted().map { reason -> when (reason) {
        UnknownReason.USER -> "金额未知"
        UnknownReason.PENDING -> "金额待补录"
        UnknownReason.EXCHANGE -> "缺少汇率依据"
        UnknownReason.ALLOCATION -> "缺少分配依据"
        UnknownReason.COMPENSATION -> "折算补偿待确认"
    } }

    private fun coverage(interval: DayRange): DayRange? {
        val first = (ledger.subscriptions.values.asSequence().map { it.profile.registeredOn.day.toEpochDay() } +
            ledger.entitlements.values.asSequence().filter { !it.definition.unknownStart }.map { it.definition.start } +
            ledger.cash.values.asSequence().map { it.on } + ledger.entries.asSequence().map { it.date }).minOrNull() ?: return null
        val last = maxOf(today?.plus(1) ?: interval.end,
            ledger.entitlements.values.mapNotNull { it.actualEnd }.maxOrNull() ?: first + 1,
            ledger.cash.values.maxOfOrNull { it.on + 1 } ?: first + 1,
            ledger.refunds.values.maxOfOrNull { it.on + 1 } ?: first + 1,
            ledger.entries.maxOfOrNull { it.date + 1 } ?: first + 1)
        return interval.intersection(DayRange(first, last))
    }

    private fun name(subscription: LedgerId?, plan: LedgerId?): String {
        val name = subscription?.let { ledger.subscriptions.getValue(it).profile.name } ?: "未归属费用"
        val label = plan?.let { ledger.plans.getValue(it).name }
        return if (label.isNullOrBlank() || label == name) name else "$name · $label"
    }

    private fun ratio(value: BigDecimal, days: Long): BigDecimal =
        if (days > 0) value.divide(days.toBigDecimal(), MathContext.DECIMAL128) else BigDecimal.ZERO

    private fun payment(row: ReportCashMovement): ReportPayment {
        val timeline = row.entitlement?.let(ledger.entitlements::get)
        val label = row.purchase?.let { bundleNames.getValue(it.bundle) }
            ?: name(row.refund?.owner ?: timeline?.subscription ?: row.payment.subscription, timeline?.definition?.plan)
        val original = row.original as? RecordedAmount.Known
        val amount = original?.value?.number ?: BigDecimal.ZERO
        return ReportPayment(row.day, label, if (row.refund == null) amount else -amount, original?.currency?.value ?: "", display(row.signedValue).known,
            paymentId = row.entitlement?.value?.takeIf { row.purchase == null }, bundleId = row.purchase?.purchase?.value,
            refundOfPaymentId = row.refund?.let { row.entitlement?.value ?: it.payment.value }, factId = row.id.value,
            originalKnown = original != null, unknownCount = row.value.unknown.size, partialPurchase = row.partial,
            excludedBase = display(row.excluded).known, pendingBase = display(row.pendingBalance).known,
            pendingUnknown = !row.unallocated.complete, excludedUnknown = !row.excluded.complete,
            merchantWithdrawal = row.refund?.purpose == RefundPurpose.MERCHANT_WITHDRAWAL,
            merchantDeposit = row.refund == null && row.payment.source == CashSource.PREDEPOSIT,
            unknownReasons = reasons(row.value))
    }

    fun spending(from: Long, to: Long): SpendingReport {
        val movements = inputs.cash(DayRange(from, to))
        val report = calculate(from, to, movements)
        val cash = inputs.cashByCategory(movements).mapValues { (_, value) -> SpendingAmount(value.known, value.unknown.size) }
        val amortized = report.categories.associate { it.id to SpendingAmount(it.cost, it.unknownCount) }.toMutableMap()
        for (service in report.services.filter { it.start == null }) {
            val category = ledger.subscriptions.getValue(LedgerId(service.subscriptionId)).profile.category?.value
            val current = amortized[category] ?: SpendingAmount(BigDecimal.ZERO, 0)
            amortized[category] = current.copy(unknown = current.unknown + 1)
        }
        return SpendingReport(report, cash, amortized)
    }

    fun calculate(from: Long, to: Long): Report = calculate(from, to, inputs.cash(DayRange(from, to)))

    private fun calculate(from: Long, to: Long, movements: List<ReportCashMovement>): Report {
        val interval = DayRange(from, to)
        val count = Math.toIntExact(interval.days)
        val covered = coverage(interval)
        val coveredDays = covered?.days ?: 0L
        val cashByDay = movements.groupBy(ReportCashMovement::day).mapValues { (_, values) -> values.map { it.signedValue }.totalValue() }
        val cashTotal = movements.map { it.signedValue }.totalValue()
        val daily = Array(count) { LedgerValue.ZERO }
        val hasCost = BooleanArray(count)
        val grouped = linkedMapOf<CostGroup, LedgerValue>()
        val serviceIds = mutableMapOf<CostGroup, MutableSet<LedgerId>>()
        val unknownEntitlements = mutableSetOf<LedgerId>()
        val unknownEntries = mutableSetOf<LedgerId>()
        for (cost in inputs.costs) {
            val ranges = cost.currentDays.mapNotNull { it.intersection(interval) }
            if (ranges.isEmpty()) continue
            val timeline = ledger.entitlements.getValue(cost.entitlement)
            val group = CostGroup(timeline.subscription, timeline.definition.plan, ReportExpenseKind.SERVICE)
            val value = cost.between(from, to)
            grouped[group] = (grouped[group] ?: LedgerValue.ZERO) + value
            serviceIds.getOrPut(group) { mutableSetOf() }.add(cost.entitlement)
            if (!value.complete) unknownEntitlements.add(cost.entitlement)
            for (range in ranges) for (day in range.start until range.end) {
                val index = (day - from).toInt()
                daily[index] += cost.between(day, day + 1)
                hasCost[index] = true
            }
        }
        for (entry in inputs.entries(interval)) {
            val kind = when (entry.kind) {
                AllocationTargetKind.LOSS -> ReportExpenseKind.LOSS
                AllocationTargetKind.REFUND_ADJUSTMENT -> ReportExpenseKind.REFUND_ADJUSTMENT
                AllocationTargetKind.EXCHANGE_ADJUSTMENT -> ReportExpenseKind.EXCHANGE_ADJUSTMENT
                AllocationTargetKind.LIFETIME -> ReportExpenseKind.LIFETIME
                else -> continue
            }
            if (kind != ReportExpenseKind.LIFETIME && entry.value.complete && entry.value.known.signum() == 0) continue
            val change = ledger.facts.facts[entry.fact]?.payload as? LedgerEventPayload.EntitlementChange
            val plan = entry.entitlement?.let { ledger.entitlements[it]?.definition?.plan }
                ?: change?.sources?.map { ledger.entitlements.getValue(it).definition.plan }?.distinct()?.singleOrNull()
            val group = CostGroup(entry.subscription, plan, kind)
            grouped[group] = (grouped[group] ?: LedgerValue.ZERO) + entry.value
            if (kind != ReportExpenseKind.LIFETIME) {
                val index = (entry.date - from).toInt()
                daily[index] += entry.value
                hasCost[index] = true
                if (!entry.value.complete) unknownEntries.add(entry.fact)
            }
        }

        val consumption = grouped.filterKeys { it.kind != ReportExpenseKind.LIFETIME }
        val lifetime = grouped.filterKeys { it.kind == ReportExpenseKind.LIFETIME }
        val total = consumption.values.totalValue()
        val lifetimeTotal = lifetime.values.totalValue()
        val unallocated = inputs.unallocated(interval, movements)
        val sharesAvailable = total.known.signum() > 0 && consumption.values.none { it.known.signum() < 0 }
        fun share(value: LedgerValue): BigDecimal? = if (sharesAvailable) value.known.divide(total.known, MathContext.DECIMAL128) else null
        fun serviceDays(ids: Collection<LedgerId>): Long? {
            val timelines = ids.map(ledger.entitlements::getValue)
            if (timelines.any { it.definition.unknownStart }) return null
            return timelines.flatMap { it.serviceDays }.mapNotNull { it.intersection(interval) }.unionRanges().sumOf(DayRange::days)
        }
        fun item(group: CostGroup, value: LedgerValue): ReportItem {
            val subscription = group.subscription?.let(ledger.subscriptions::getValue)
            val category = subscription?.profile?.category?.let(ledger.categories::getValue)
            val known = display(value).known
            val serviceDays = serviceIds[group]?.let(::serviceDays)
            val title = name(group.subscription, group.plan) + when (group.kind) {
                ReportExpenseKind.SERVICE, ReportExpenseKind.LIFETIME -> ""
                ReportExpenseKind.LOSS -> " · 权益损失"
                else -> " · ${group.kind.label}"
            }
            return ReportItem(group.subscription?.value.orEmpty(), title, category?.name ?: "未分类", known, ratio(known, coveredDays),
                share(value).takeUnless { group.kind == ReportExpenseKind.LIFETIME }, group.plan?.let { ledger.plans.getValue(it).name },
                group.kind == ReportExpenseKind.LOSS, category?.id?.value, value.unknown.size, serviceDays,
                serviceDays?.takeIf { it > 0 && value.complete }?.let { ratio(known, it) }, group.kind, group.plan?.value, reasons(value))
        }
        val order = compareByDescending<ReportItem> { it.cost }.thenBy { it.name }.thenBy { it.id }
        val items = consumption.map { item(it.key, it.value) }.sortedWith(order)
        val lifetimeItems = lifetime.map { item(it.key, it.value) }.sortedWith(order)
        val categories = consumption.entries.groupBy { entry -> entry.key.subscription?.let { ledger.subscriptions.getValue(it).profile.category } }.map { (id, rows) ->
            val value = rows.map { it.value }.totalValue()
            ReportCategory(id?.let { ledger.categories.getValue(it).name } ?: "未分类", display(value).known, share(value), id?.value, value.unknown.size)
        }.sortedWith(compareByDescending<ReportCategory> { it.cost }.thenBy { it.name })
        val serviceDaily = serviceIds.entries.groupBy { it.key.subscription }.mapNotNull { (id, groups) ->
            if (id == null) return@mapNotNull null
            val ids = groups.flatMap { it.value }.toSet()
            val days = serviceDays(ids)
            val value = display(groups.map { grouped.getValue(it.key) }.totalValue())
            ReportServiceDaily(id.value, name(id, null), days, days?.takeIf { it > 0 && value.complete }?.let { ratio(value.known, it) }, value.known)
        }.sortedBy { it.name }
        val days = List(count) { index ->
            val day = from + index
            val cash = cashByDay[day] ?: LedgerValue.ZERO
            ReportDay(day, display(daily[index]).known, display(cash).known, hasCost[index], !daily[index].complete, !cash.complete,
                covered = covered?.contains(day) == true, hasCash = day in cashByDay)
        }
        val allocatedEntitlements = serviceIds.values.flatten().toSet()
        val services = ledger.entitlements.values.filter { timeline ->
            inputs.included(timeline.subscription) && (timeline.serviceDays.any { it.intersection(interval) != null } ||
                timeline.definition.unknownStart && timeline.actualEnd?.let { it in interval } == true) &&
                (timeline.definition.unknownStart || timeline.id !in allocatedEntitlements && !timeline.lifetime || timeline.lifetime && lifetimeItems.none { it.id == timeline.subscription.value })
        }.map { timeline ->
            if (timeline.definition.unknownStart) unknownEntitlements.add(timeline.id)
            ReportService(timeline.subscription.value, name(timeline.subscription, timeline.definition.plan),
                timeline.definition.start.takeUnless { timeline.definition.unknownStart }, timeline.actualEnd, timeline.lifetime,
                ledger.subscriptions.getValue(timeline.subscription).profile.category?.let { ledger.categories.getValue(it).name } ?: "未分类")
        }.sortedBy { it.end }
        val allUnknown = cashTotal.unknown + total.unknown + lifetimeTotal.unknown + unallocated.unknown
        return Report(from, to, display(total).known, display(cashTotal).known, ratio(display(total).known, coveredDays), Reports.trend(days), categories,
            items, movements.map(::payment), days, currency, display(unallocated).known, services,
            movements.count { !it.value.complete }, unknownEntitlements.size + unknownEntries.size,
            allUnknown.count { it.reason == UnknownReason.EXCHANGE }, allUnknown.count { it.reason == UnknownReason.ALLOCATION },
            display(lifetimeTotal).known, lifetimeItems.isNotEmpty(), lifetimeTotal.unknown.size, unallocated.unknown.size, lifetimeItems, serviceDaily,
            coverageStart = covered?.start, coverageEndExclusive = covered?.end)
    }
}
