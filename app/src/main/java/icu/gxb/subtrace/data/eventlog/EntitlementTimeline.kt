package icu.gxb.subtrace.data.eventlog

import java.time.LocalDate

internal data class DayRange(val start: Long, val end: Long) {
    init { require(start <= end) { "日期区间无效" } }
    val days: Long get() = end - start
    operator fun contains(day: Long): Boolean = day in start until end
    fun intersection(other: DayRange): DayRange? {
        val first = maxOf(start, other.start)
        val last = minOf(end, other.end)
        return if (first < last) DayRange(first, last) else null
    }
}

internal fun Iterable<DayRange>.unionRanges(): List<DayRange> {
    val merged = mutableListOf<DayRange>()
    for (range in filter { it.days > 0 }.sortedBy { it.start }) {
        val previous = merged.lastOrNull()
        if (previous != null && range.start <= previous.end) {
            merged[merged.lastIndex] = DayRange(previous.start, maxOf(previous.end, range.end))
        } else merged.add(range)
    }
    return merged
}

internal fun Iterable<DayRange>.without(excluded: Iterable<DayRange>): List<DayRange> {
    var result = unionRanges()
    for (cut in excluded.unionRanges()) {
        result = result.flatMap { range ->
            val overlap = range.intersection(cut)
            if (overlap == null) listOf(range) else listOfNotNull(
                DayRange(range.start, overlap.start).takeIf { it.days > 0 },
                DayRange(overlap.end, range.end).takeIf { it.days > 0 },
            )
        }
    }
    return result
}

internal fun BillingPeriod.endFrom(start: LocalDate, anchor: CycleAnchor? = null): LocalDate {
    val end = when (unit) {
        PeriodUnit.DAY, PeriodUnit.FIXED_DAYS -> start.plusDays(count.toLong())
        PeriodUnit.WEEK -> start.plusWeeks(count.toLong())
        PeriodUnit.MONTH -> start.plusMonths(count.toLong())
        PeriodUnit.YEAR -> start.plusYears(count.toLong())
    }
    if (anchor == null || unit !in setOf(PeriodUnit.MONTH, PeriodUnit.YEAR)) return end
    val anchoredMonth = if (unit == PeriodUnit.YEAR && anchor.month != null) end.withMonth(anchor.month) else end
    return anchoredMonth.withDayOfMonth(if (anchor.monthEnd) anchoredMonth.lengthOfMonth() else minOf(anchor.day, anchoredMonth.lengthOfMonth()))
}

internal data class EntitlementPauseWindow(val range: DayRange, val mode: PauseMode)

internal enum class EntitlementSource { HOLD, GRANT, TRIAL, GRACE }

internal data class EntitlementDefinition(
    val id: LedgerId,
    val subscription: LedgerId,
    val plan: LedgerId,
    val source: EntitlementSource,
    val start: Long,
    val end: Long?,
    val kind: EntitlementKind,
    val coverage: CoverageKind,
    val period: BillingPeriod? = null,
    val anchor: CycleAnchor? = null,
    val declaredAmount: RecordedAmount? = null,
    val unknownStart: Boolean = false,
    val conversionPlan: LedgerId? = null,
)

internal data class EntitlementTimeline(
    val definition: EntitlementDefinition,
    val plannedEnd: Long?,
    val actualEnd: Long?,
    val serviceDays: List<DayRange>,
    val amortizationDays: List<DayRange>,
    val plannedAmortization: List<DayRange>,
) {
    val id get() = definition.id
    val subscription get() = definition.subscription
    val lifetime get() = definition.kind == EntitlementKind.LIFETIME
    fun activeOn(day: Long): Boolean = serviceDays.any { day in it }

    companion object {
        private val infinity = LocalDate.of(9999, 12, 31).toEpochDay() + 1

        fun build(definition: EntitlementDefinition, end: Long?, pauses: List<EntitlementPauseWindow>): EntitlementTimeline {
            val start = definition.start
            var plannedEnd = definition.end ?: infinity
            val ordered = pauses.sortedBy { it.range.start }
            var priorEnd = start
            for (pause in ordered) {
                val range = pause.range
                require(range.start >= priorEnd && range.start < plannedEnd) { "暂停区间必须位于权益之内且互不重叠" }
                if (pause.mode == PauseMode.EXTEND && definition.kind != EntitlementKind.LIFETIME) {
                    plannedEnd = Math.addExact(plannedEnd, range.days)
                } else require(range.end <= plannedEnd) { "暂停结束日超出权益期限" }
                require(plannedEnd <= infinity) { "权益期限超出日期范围" }
                priorEnd = range.end
            }
            val actualEnd = end ?: plannedEnd
            require(actualEnd in start..plannedEnd) { "权益结束日期超出服务期限" }
            val fullRange = listOf(DayRange(start, plannedEnd))
            val effective = listOf(DayRange(start, actualEnd))
            val frozen = ordered.filter { it.mode == PauseMode.EXTEND }.map { it.range }
            val allPauses = ordered.map { it.range }
            return EntitlementTimeline(definition, plannedEnd.takeUnless { it == infinity }, actualEnd.takeUnless { it == infinity },
                effective.without(allPauses), effective.without(frozen), fullRange.without(frozen))
        }
    }
}

/** 固定累计分配保证任意期间的分段求和等于整段金额。 */
internal data class EntitlementCost(val entitlement: LedgerId, val source: LedgerId,
    val amount: LedgerValue, val plannedDays: List<DayRange>, val currentDays: List<DayRange>, val retired: Boolean = false) {
    private val totalDays = plannedDays.sumOf { it.days }

    init { require(totalDays > 0) { "固定服务费用需要有效摊销日期" } }

    fun between(from: Long, end: Long): LedgerValue {
        val interval = DayRange(from, end)
        val selected = currentDays.mapNotNull { it.intersection(interval) }
        return selected.map { range ->
            val before = ordinal(range.start)
            val after = ordinal(range.end)
            amount.proportion(after, totalDays) - amount.proportion(before, totalDays)
        }.totalValue()
    }

    fun remaining(on: Long): LedgerValue = if (retired) LedgerValue.ZERO else amount - between(Long.MIN_VALUE, on)

    private fun ordinal(day: Long): Long = plannedDays.sumOf { range ->
        when {
            day <= range.start -> 0L
            day >= range.end -> range.days
            else -> day - range.start
        }
    }
}
