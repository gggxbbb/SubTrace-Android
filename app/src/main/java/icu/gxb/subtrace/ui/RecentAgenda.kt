package icu.gxb.subtrace.ui

import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.LedgerNoticeKind
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.ScreenLedgerProjection
import icu.gxb.subtrace.data.eventlog.compiledOverview
import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.domain.ReportPayment
import icu.gxb.subtrace.domain.Overview
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.platform.canRegister
import icu.gxb.subtrace.platform.proof
import icu.gxb.subtrace.platform.ReminderEntry
import icu.gxb.subtrace.platform.ReminderProof
import java.time.LocalDate

internal data class AgendaItem(
    val subscription: Subscription,
    val kind: LedgerNoticeKind,
    val action: Screen?,
    val proof: ReminderProof,
)

internal data class RecentAgenda(
    val overview: Overview,
    val days: Map<Long, List<AgendaItem>>,
    val emptyLedger: Boolean,
    val recentPayments: List<Pair<ReportPayment, Screen?>>,
) {
    fun onDate(today: Long, selected: Long?, pending: Set<ReminderProof> = emptySet(), month: Long? = null): Map<Long, List<AgendaItem>> {
        if (selected != null) return days.filterKeys { it == selected }
        if (month != null) {
            val start = LocalDate.ofEpochDay(month).withDayOfMonth(1)
            val range = start.toEpochDay() until start.plusMonths(1).toEpochDay()
            return days.filterKeys { it in range }
        }
        val remaining = days.mapValues { (_, items) -> items.filterNot { it.proof in pending } }
            .filterValues { it.isNotEmpty() }
        return remaining.filterKeys { it <= today + 30 }.ifEmpty {
            remaining.keys.minOrNull()?.let { mapOf(it to remaining.getValue(it)) }.orEmpty()
        }
    }

    fun pending(entries: List<ReminderEntry>): List<Pair<ReminderEntry, AgendaItem>> {
        val items = days.values.flatten().associateBy { it.subscription.id to it.proof }
        return entries.mapNotNull { entry ->
            items[entry.card.subscriptionId to entry.card.proof]?.let { entry to it }
        }
    }
}

/** 日程与通知共用账本查询和付款凭据。选择日历日期只筛选已返回的事项。 */
internal fun recentAgenda(compiled: CompiledLedger, today: Long): RecentAgenda {
    val ledger = ScreenLedgerProjection(compiled, today).state()
    val queries = LedgerQueries(compiled)
    val days = queries.notices(today).groupBy({ it.day }) { notice ->
        val id = notice.subscription.value
        val destination = when {
            notice.kind.canRegister -> Screen(Page.EDIT_PAYMENT, related = id, renewalDay = notice.day,
                renewalProof = notice.proof(compiled))
            notice.kind == LedgerNoticeKind.CASH_PENDING -> Screen(Page.FUNDS, id, notice.fact.value)
            else -> null
        }
        AgendaItem(ledger.subscriptions.getValue(id), notice.kind, destination, notice.proof(compiled))
    }.toSortedMap()
    val overview = compiledOverview(compiled, ledger, today, queries)
    val payments = overview.recent.payments.sortedByDescending { it.day }.take(3).map { row ->
        val target = when {
            row.paymentId != null -> if (row.paymentId in ledger.payments) Screen(Page.PAYMENT, row.paymentId)
                else Screen(Page.HISTORY, row.paymentId, RecordKind.PAYMENT.name)
            row.bundleId != null -> if (row.bundleId in ledger.bundles) Screen(Page.BUNDLE, row.bundleId)
                else Screen(Page.HISTORY, row.bundleId, RecordKind.BUNDLE.name)
            row.factId != null -> compiled.cashFactOwner(LedgerId(row.factId))?.let { Screen(Page.FUNDS, it.value, row.factId) }
                ?: Screen(Page.HISTORY, row.factId, RecordKind.FACT.name)
            else -> null
        }
        row to target
    }
    return RecentAgenda(overview, days, ledger.subscriptions.isEmpty(), payments)
}
