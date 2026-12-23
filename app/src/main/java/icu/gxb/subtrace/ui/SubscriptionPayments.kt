package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.CashIssue
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PlanPeriods
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.isBundleAllocation
import kotlinx.serialization.json.Json

internal inline fun inputError(validate: () -> Unit): String? = try {
    validate()
    null
} catch (error: IllegalArgumentException) {
    error.message ?: "请检查输入内容"
}

@Composable
internal fun SubscriptionFieldError(message: String) {
    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall)
}

internal data class ServiceBreak(val start: Long, val end: Long, val overlap: Boolean)

internal fun serviceBreaks(payments: List<Payment>): List<ServiceBreak> {
    val sorted = payments.sortedWith(compareBy(Payment::startDay, Payment::endDay, Payment::id))
    var previousEnd = sorted.firstOrNull()?.endDay ?: return emptyList()
    return buildList {
        for (row in sorted.drop(1)) {
            if (row.startDay > previousEnd) add(ServiceBreak(previousEnd, row.startDay, false))
            val end = row.endDay
            if (row.startDay < previousEnd) add(ServiceBreak(row.startDay, end?.coerceAtMost(previousEnd) ?: previousEnd, true))
            if (end == null) break
            previousEnd = maxOf(previousEnd, end)
        }
    }
}

internal fun matchingPayments(
    payments: List<Payment>, note: String, source: PaymentSource?, fromDay: Long?, untilDay: Long?,
): List<Payment> = payments.filter {
    it.note.contains(note.trim(), ignoreCase = true) && (source == null || source == it.source) &&
        (fromDay == null || it.paidDay?.let { day -> day >= fromDay } == true) &&
        (untilDay == null || it.paidDay?.let { day -> day <= untilDay } == true)
}

private val repairOrder = compareBy(Payment::startDay, Payment::endDay, Payment::id)

private fun repairBaseline(state: LedgerState, sorted: List<Payment>): String =
    fingerprint(Json.encodeToString(sorted.map { it to state.isBundleAllocation(it) }))

@Composable
internal fun SubscriptionPayments(
    state: LedgerState, subscription: Subscription, payments: List<Payment>, actions: LedgerActions,
    open: (String) -> Unit,
) {
    var showFilters by rememberSaveable(subscription.id) { mutableStateOf(false) }
    var note by rememberSaveable(subscription.id) { mutableStateOf("") }
    var source by rememberSaveable(subscription.id) { mutableStateOf<PaymentSource?>(null) }
    var fromDay by rememberSaveable(subscription.id) { mutableStateOf<Long?>(null) }
    var untilDay by rememberSaveable(subscription.id) { mutableStateOf<Long?>(null) }
    var visibleCount by rememberSaveable(subscription.id, note, source, fromDay, untilDay) { mutableIntStateOf(20) }
    val matches = remember(payments, note, source, fromDay, untilDay) { matchingPayments(payments, note, source, fromDay, untilDay) }
    val periods = remember(subscription, payments) { PlanPeriods(subscription, payments) }
    val breaks = remember(periods) {
        serviceBreaks(payments.mapNotNull { row ->
            val end = periods.end(row)
            if (row.onlyExpiry || (end != null && end <= row.startDay)) null else row.copy(endDay = end)
        })
    }
    var showBreaks by rememberSaveable(subscription.id) { mutableStateOf(false) }
    var repairPreview by rememberSaveable(subscription.id) { mutableStateOf<String?>(null) }
    if (payments.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(showFilters, { showFilters = !showFilters }, label = { Text("筛选服务记录") },
            trailingIcon = { DisclosureArrow(showFilters) })
        if (breaks.isNotEmpty()) {
            FilterChip(showBreaks, { showBreaks = !showBreaks }, label = { Text("核对服务区间（${breaks.size}）") },
                trailingIcon = { DisclosureArrow(showBreaks) })
        }
    }
    if (breaks.isNotEmpty()) {
        RevealSection(showBreaks) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                breaks.forEach { DetailLine(if (it.overlap) "服务重叠" else "服务空档", "${dateText(it.start)} 至 ${dateText(it.end)}（${it.end - it.start} 天）") }
                if (payments.none { it.upgrade != null || it.onlyExpiry || it.lifetime }) TextButton(onClick = { repairPreview = repairBaseline(state, payments.sortedWith(repairOrder)) }) {
                    Text("调整后续服务区间")
                }
            }
        }
    }
    repairPreview?.let { baseline ->
        val sorted = remember(payments) { payments.sortedWith(repairOrder) }
        val matchesBaseline = remember(state, sorted, baseline) { repairBaseline(state, sorted) == baseline }
        if (!matchesBaseline || sorted.isEmpty()) {
            AlertDialog(onDismissRequest = { repairPreview = null }, title = { Text("付费记录已更新") },
                text = { Text("请重新核对服务区间。") },
                confirmButton = { TextButton(onClick = { repairPreview = null }) { Text("关闭") } })
            return@let
        }
        val repaired = remember(state, sorted) { Billing.rechain(state, subscription.id, sorted.first().id) }
        val changed = sorted.filter { it != repaired.payments[it.id] }
        val locked = changed.any(state::isBundleAllocation)
        if (locked) {
            AlertDialog(onDismissRequest = { repairPreview = null }, title = { Text("联合会员分摊") },
                text = { Text("调整涉及联合会员的服务区间。请在联合会员中核对分摊记录。") },
                confirmButton = { TextButton(onClick = { repairPreview = null }) { Text("关闭") } })
        } else {
            val text = changed.joinToString("\n") { prior ->
                val next = repaired.payments.getValue(prior.id)
                "${servicePeriodText(prior.startDay, prior.endDay)} → ${servicePeriodText(next.startDay, next.endDay)}"
            }
            ConfirmDialog("调整 ${changed.size} 笔服务区间", text, "调整", { repairPreview = null }) {
                actions.update("调整后续服务区间 · ${subscription.name}") { current ->
                    val currentPayments = current.payments.values.filter { it.subscriptionId == subscription.id }.sortedWith(repairOrder)
                    require(repairBaseline(current, currentPayments) == baseline) {
                        "付费记录已更新，请重新核对"
                    }
                    require(changed.none(current::isBundleAllocation)) { "联合会员分摊已更新，请重新核对" }
                    Billing.rechain(current, subscription.id, sorted.first().id)
                }
                repairPreview = null
            }
        }
    }
    if (payments.isNotEmpty()) {
        RevealSection(showFilters) {
            FormGroup {
                TextField("搜索备注", note, { note = it }, checkCredentials = false)
                val sources = remember(payments) { payments.map(Payment::source).distinct().sorted() }
                SelectField("付款来源", source, listOf(null) + sources, { it?.let(::paymentSourceText) ?: "全部" }) { source = it }
                DateField("付款起始日期", fromDay) { fromDay = it }
                DateField("付款截止日期", untilDay) { untilDay = it }
                if (fromDay != null && untilDay != null && fromDay!! > untilDay!!) SubscriptionFieldError("截止日期须在起始日期当天或之后")
                TextButton(onClick = { note = ""; source = null; fromDay = null; untilDay = null }) { Text("清除付费筛选") }
            }
        }
    }
    if (matches.isEmpty()) Text(if (payments.isEmpty()) "暂无逐笔记录" else "没有符合条件的服务记录")
    val visible = matches.take(visibleCount)
    if (visible.isNotEmpty()) Column {
        visible.forEachIndexed { index, payment ->
            val plan = periods.name(payment)
            val heading = payment.upgrade?.let { "${it.previousPlan} → $plan" } ?: plan
            val end = periods.end(payment)
            val dates = when {
                end != null && end < payment.startDay -> "${dateText(end)} 生效前折算升级"
                payment.onlyExpiry -> "${dateText(requireNotNull(end))} 到期"
                payment.lifetime -> "终身权益 · ${servicePeriodText(payment.startDay, end)}"
                else -> servicePeriodText(payment.startDay, end)
            }
            val timelineLabel = when {
                payment.onlyExpiry -> "到期记录"
                payment.paidDay != null -> "${dateText(payment.paidDay)} · ${paymentSourceText(payment.source)}"
                else -> "服务开始 · ${dateText(payment.startDay)}"
            }
            ServiceTimelineEntry(timelineLabel, first = index == 0, last = index == visible.lastIndex) {
                SegmentedListItem(
                    onClick = { open(payment.id) },
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ListItemDefaults.segmentedShapes(0, 1),
                    overlineContent = if (payment.amount != null || payment.paidDay != null && !payment.onlyExpiry) {{ Text(heading) }} else null,
                    supportingContent = { Text(dates) },
                ) {
                    Text(payment.amount?.let(::moneyText) ?: paymentCashStatus(payment) ?: heading,
                        style = MaterialTheme.typography.titleMediumEmphasized.tabularNumbers())
                }
            }
        }
    }
    if (matches.size > visibleCount) TextButton(onClick = { visibleCount += 20 }) { Text("更多服务记录") }
}

@Composable
private fun ServiceTimelineEntry(
    label: String,
    first: Boolean,
    last: Boolean,
    content: @Composable () -> Unit,
) {
    val line = MaterialTheme.colorScheme.outlineVariant
    val marker = MaterialTheme.colorScheme.primary
    Column(
        Modifier.fillMaxWidth().drawBehind {
            val x = 7.dp.toPx()
            val y = 10.dp.toPx()
            drawLine(line, Offset(x, if (first) y else 0f), Offset(x, if (last) y else size.height),
                strokeWidth = 2.dp.toPx())
            drawCircle(marker, 4.dp.toPx(), Offset(x, y))
        }.padding(start = 24.dp, bottom = if (last) 0.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

internal fun paymentAmountText(payment: Payment): String =
    payment.amount?.let(::moneyText) ?: paymentCashStatus(payment) ?: moneyText(null)

internal fun paymentCashStatus(payment: Payment): String? = when (val issue = payment.cashIssue) {
    is CashIssue.Pending -> "实付金额待确认"
    is CashIssue.Unconverted -> "${issue.currency} ${issue.amount} · 折算待确认"
    null -> "实付金额未知".takeIf { payment.paidDay != null && !payment.onlyExpiry && payment.amount == null }
}
