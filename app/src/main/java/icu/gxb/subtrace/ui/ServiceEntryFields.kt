package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.data.PlanChangePreview
import icu.gxb.subtrace.data.PreparedScreenChange
import icu.gxb.subtrace.data.StalePreviewException
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.LedgerValue
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.data.eventlog.RepositoryState
import icu.gxb.subtrace.data.previewPlanChange
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.isBundleAllocation
import icu.gxb.subtrace.domain.editableServiceDates
import kotlinx.serialization.json.Json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
internal fun FormDisclosure(label: String, expanded: Boolean, toggle: () -> Unit) {
    TextButton(onClick = toggle, modifier = Modifier.semantics {
        stateDescription = if (expanded) "已展开" else "已收起"
    }) { Text(label); DisclosureArrow(expanded) }
}

@Composable
internal fun LifetimeEndField(day: Long?, error: String?, modifier: Modifier = Modifier, change: (Long?) -> Unit) {
    DateField("权益结束日（可留空）", day, error, modifier) { change(it) }
    if (day != null) TextButton(onClick = { change(null) }) { Text("清除结束日期") }
}

private fun LedgerState.entryStamp(subscriptionId: String) =
    fingerprint(Json.encodeToString(subscriptions[subscriptionId]) +
        Json.encodeToString(payments.values.filter { it.subscriptionId == subscriptionId }.sortedBy(Payment::id)) +
        Json.encodeToString(fx))

@Composable
internal fun unchangedEntryDraft(state: LedgerState, subscriptionId: String): Boolean {
    val stamp = remember(state, subscriptionId) { state.entryStamp(subscriptionId) }
    return rememberSaveable(subscriptionId) { stamp } == stamp
}

@Composable
internal fun rememberEntryDeletion(
    state: LedgerState, subscriptionId: String, paymentId: String?, actions: LedgerActions,
    title: String, change: String, message: String, introduction: String, done: () -> Unit,
    transform: (LedgerState) -> LedgerState,
): () -> Unit {
    var expected by rememberSaveable(subscriptionId, paymentId) { mutableStateOf<String?>(null) }
    var expectedHead by rememberSaveable(subscriptionId, paymentId) { mutableStateOf<String?>(null) }
    expected?.let { stamp ->
        var prepared by remember(stamp, expectedHead) { mutableStateOf<PreparedScreenChange?>(null) }
        var detail by remember(stamp, expectedHead) { mutableStateOf<String?>(null) }
        var error by remember(stamp, expectedHead) { mutableStateOf<String?>(null) }
        LaunchedEffect(stamp, expectedHead) {
            error = try {
                inputError {
                    require(state.entryStamp(subscriptionId) == stamp) { "账本已更新，请重新预览" }
                    val draft = withContext(Dispatchers.Default) { state.previewPlanChange(subscriptionId, paymentId, transform) }
                    val candidate = requireNotNull(actions.store.prepareScreen(change, draft::applyTo)) { "相关记录已经移除" }
                    require(candidate.preview.transaction.expectedHead == expectedHead) { "账本已更新，请重新预览" }
                    detail = listOf(introduction, candidate.describeEntries(draft.affectedPaymentIds)).filter(String::isNotBlank).joinToString("\n\n")
                    prepared = candidate
                }
            } catch (problem: StalePreviewException) {
                problem.message
            } catch (problem: IOException) {
                problem.message ?: "无法读取账本"
            }
        }
        val candidate = prepared
        val problem = error
        if (problem != null) {
            AlertDialog(onDismissRequest = { expected = null }, title = { Text(title) }, text = { Text(problem) },
                confirmButton = { TextButton(onClick = { expected = null }) { Text("关闭") } })
        } else if (candidate != null) {
            ConfirmDialog(title, requireNotNull(detail), "删除", { expected = null }, destructive = true) {
                expected = null
                actions.run { actions.savePreparedWithUndo(candidate, message, done) }
            }
        } else {
            AlertDialog(onDismissRequest = { expected = null }, title = { Text(title) }, text = { Text("正在预览") },
                confirmButton = { TextButton(onClick = { expected = null }) { Text("取消") } })
        }
    }
    return {
        expectedHead = (actions.store.repositoryStatus.value as? RepositoryState.Ready)?.inspection?.head
        expected = state.entryStamp(subscriptionId)
    }
}

@Composable
internal fun ServiceEndField(
    end: Long?, selectedUnit: CycleUnit?, error: String?, modifier: Modifier,
    chooseDate: (Long) -> Unit, chooseUnit: (CycleUnit) -> Unit,
) {
    DateField("到期日", end, error, modifier, chooseDate)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((unit, label) in listOf(CycleUnit.MONTH to "一个月", CycleUnit.YEAR to "一年")) {
            FilterChip(selectedUnit == unit, onClick = { chooseUnit(unit) }, label = { Text(label) })
        }
    }
}

internal fun serviceEndError(start: Long, end: Long?, onlyExpiry: Boolean, previous: Long? = null): String? = when {
    end == null -> "请选择到期日"
    end !in editableServiceDates && end != previous -> "到期日须在 1900 至 2100 年之间"
    !onlyExpiry && end <= start -> "到期日必须晚于服务开始日期"
    else -> null
}

internal fun PlanChangePreview.describeEntries(ids: Set<String>): String {
    val changes = effects.associateBy { it.paymentId }
    fun describe(state: LedgerState, row: Payment, previous: Boolean): String {
        val sub = state.subscriptions.getValue(row.subscriptionId)
        val related = state.payments.values.filter { it.subscriptionId == sub.id }
        val end = Billing.effectiveEnd(sub, row, related)
        val effect = if (previous) changes[row.id]?.before else changes[row.id]?.after
        return listOfNotNull(
            Billing.planName(sub, row, related),
            if (row.onlyExpiry) "到期 ${dateText(requireNotNull(end))}" else servicePeriodText(row.startDay, end),
            row.amount?.let {
                val label = if (row.source == PaymentSource.BUNDLE || state.isBundleAllocation(row)) "分摊" else "实付"
                "$label ${moneyText(it)}"
            },
            row.refund?.let { "退款 ${moneyText(it)}" + (row.refundDay?.let { day -> " · ${dateText(day)}" } ?: "") },
            row.upgrade?.merchantCredit?.let { "商户抵扣 ${moneyText(it)}" },
            effect?.serviceCost?.let { "服务成本 ${displayAmount(it, effect.currency)}" },
            effect?.transfer?.let { "转入 ${displayAmount(it, effect.currency)}" },
            effect?.loss?.let { "未抵扣 ${displayAmount(it, effect.currency)}" },
        ).joinToString(" · ")
    }
    return ids.sortedBy { after.payments[it]?.startDay ?: before.payments[it]?.startDay }.joinToString("\n\n") { id ->
        listOfNotNull(
            before.payments[id]?.let { "原记录　${describe(before, it, true)}" },
            after.payments[id]?.let { "保存后　${describe(after, it, false)}" } ?: "保存后移除此记录",
        ).joinToString("\n")
    }
}

internal fun ledgerValueText(value: LedgerValue, currency: String): String = when {
    value.complete -> displayAmount(value.known, currency)
    value.known.signum() == 0 -> "金额未知"
    else -> "${displayAmount(value.known, currency)}（另有未知金额）"
}

internal fun PreparedScreenChange.describeEntries(ids: Set<String>): String {
    val after = preview.result
    fun describe(ledger: CompiledLedger, id: LedgerId): String? {
        val timeline = ledger.entitlements[id] ?: return null
        val plan = ledger.plans.getValue(timeline.definition.plan)
        val upgrade = ledger.upgrades.firstOrNull { it.target == id }
        val currency = ledger.exchange.display.code.value
        fun amount(value: LedgerValue) = ledgerValueText(ledger.exchange.displayValue(value), currency)
        val allocations = ledger.allocations.filter { it.destination.reference == id }.map { allocation ->
            val cash = ledger.cash.getValue(allocation.cash)
            val label = if (cash.bundle == null) "实付" else "分摊"
            val original = allocation.original ?: (cash.original as? RecordedAmount.Known)?.takeIf { cash.bundle == null }
            val originalText = original?.takeIf { it.currency.value != currency }?.let { displayAmount(it.value.number, it.currency.value) + " · " }.orEmpty()
            "$label ${dateText(cash.on)} · $originalText${amount(allocation.amount)}"
        }
        val refunds = ledger.refunds.values.filter { it.entitlement == id }.map { refund ->
            "退款 ${dateText(refund.on)} · ${amount(refund.value)}"
        }
        return (listOfNotNull(
            plan.name,
            servicePeriodText(timeline.definition.start, timeline.actualEnd),
            "服务成本 ${ledgerValueText(LedgerQueries(ledger).entitlementCost(id), currency)}",
            upgrade?.let { "转入 ${amount(it.transferred)}" },
            upgrade?.let { "损失 ${amount(it.loss)}" },
        ) + allocations + refunds + upgrade?.sources.orEmpty().takeIf { it.size > 1 }.orEmpty().map { source ->
            val old = ledger.entitlements.getValue(source.entitlement)
            "${ledger.plans.getValue(old.definition.plan).name} ${dateText(old.definition.start)}：剩余 ${amount(source.remaining)}，转入 ${amount(source.transferred)}，损失 ${amount(source.loss)}"
        }).joinToString(" · ")
    }
    return ids.map(::LedgerId).sortedBy { after.entitlements[it]?.definition?.start ?: before.entitlements[it]?.definition?.start }.joinToString("\n\n") { id ->
        listOfNotNull(describe(before, id)?.let { "原记录　$it" },
            describe(after, id)?.let { "保存后　$it" } ?: "保存后移除此记录").joinToString("\n")
    }
}
