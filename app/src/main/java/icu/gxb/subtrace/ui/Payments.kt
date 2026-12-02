package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.domain.isBundleAllocation
import icu.gxb.subtrace.domain.savePayment
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.platform.SubscriptionAvatar
import icu.gxb.subtrace.platform.newId

private enum class PaymentConfirmation { DELETE, RECHAIN }

@Composable
internal fun PaymentDetail(
    state: LedgerState,
    id: String,
    actions: LedgerActions,
    navigate: (Screen) -> Unit,
    back: () -> Unit,
    history: (RecordKind, String) -> Unit,
) {
    val payment = state.payments[id] ?: return EmptyPage("找不到这笔付费记录")
    val subscription = requireNotNull(state.subscriptions[payment.subscriptionId])
    var confirmation by rememberSaveable { mutableStateOf<PaymentConfirmation?>(null) }
    ScrollPage {
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SubscriptionAvatar(subscription)
                    Text(subscription.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                }
                AmountFigure("实付金额", paymentAmountText(payment))
                payment.refund?.let { DetailLine("退款金额", moneyText(it)) }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { navigate(Screen(Page.EDIT_PAYMENT, payment.id, subscription.id)) }, shapes = ButtonDefaults.shapes()) {
                Text(if (payment.amount == null && !state.isBundleAllocation(payment)) "补录金额" else "编辑付费")
            }
            FilledTonalButton(onClick = { history(RecordKind.PAYMENT, id) }, shapes = ButtonDefaults.shapes()) { Text("修改历史") }
        }
        FormGroup {
            DetailLine("付款日期", dateText(payment.paidDay))
            DetailLine("服务开始日期", dateText(payment.startDay))
            DetailLine("到期日", dateText(payment.endDay))
            DetailLine("付款来源", paymentSourceText(payment.source))
            if (payment.note.isNotEmpty()) DetailLine("备注", payment.note)
        }
        val bundleId = payment.bundleId
        val receipt = state.bundleReceipts.values.firstOrNull { payment.id in it.memberIds }
        if (bundleId != null) {
            FilledTonalButton(onClick = { navigate(Screen(Page.BUNDLE, bundleId)) }, shapes = ButtonDefaults.shapes()) { Text("查看联合会员") }
        } else if (receipt != null) {
            DetailLine("联合会员", receipt.bundle.name)
            FilledTonalButton(onClick = { history(RecordKind.BUNDLE, receipt.bundle.id) }, shapes = ButtonDefaults.shapes()) { Text("联合会员历史") }
        } else {
            SettingsGroup("管理") {
                ManagementAction("顺延后续服务区间", Icons.Rounded.DateRange, 0, 2, !actions.busy) { confirmation = PaymentConfirmation.RECHAIN }
                ManagementAction("删除付费记录", Icons.Rounded.Delete, 1, 2, !actions.busy, destructive = true) { confirmation = PaymentConfirmation.DELETE }
            }
        }
    }
    when (confirmation) {
        PaymentConfirmation.DELETE -> ConfirmDialog(
            "删除付费记录", "订阅的到期日和报表会重新计算。可以从修改历史恢复。", "删除", { confirmation = null },
            destructive = true,
        ) {
            actions.updateWithUndo("删除付费记录 · ${subscription.name}", "已删除付费记录", done = back) { current ->
                require(!current.isBundleAllocation(current.payments.getValue(id))) { "请在联合会员中修改该记录" }
                current.copy(payments = current.payments - id)
            }
            confirmation = null
        }
        PaymentConfirmation.RECHAIN -> ConfirmDialog(
            "顺延后续服务区间", "保留这笔付费的日期，将后续记录按顺序接续，每笔的服务天数保持一致。", "顺延", { confirmation = null },
        ) {
            actions.update("顺延付费服务区间 · ${subscription.name}") { current ->
                val next = Billing.rechain(current, subscription.id, id)
                require(current.payments.values.none { current.isBundleAllocation(it) && it != next.payments[it.id] }) {
                    "调整涉及联合会员服务区间，请在联合会员中核对"
                }
                next
            }
            confirmation = null
        }
        null -> Unit
    }
}

@Composable
internal fun PaymentForm(state: LedgerState, id: String, subscriptionId: String, actions: LedgerActions, back: () -> Unit) {
    val payment = state.payments[id]
    if (id.isNotEmpty() && payment == null) return EmptyPage("找不到这笔付费记录")
    val subscription = state.subscriptions[payment?.subscriptionId ?: subscriptionId] ?: return EmptyPage("找不到这笔订阅")
    val related = state.payments.values.filter { it.subscriptionId == subscription.id }
    val today = BeijingCalendar.today()
    val defaultStart = Billing.nextPaymentStart(subscription, related)
    val defaultPrice = if (payment == null) subscription.standardPrice else payment.amount
    var amount by rememberSaveable(id) { mutableStateOf(defaultPrice?.amount.orEmpty()) }
    var currency by rememberSaveable(id) { mutableStateOf(defaultPrice?.currency ?: state.fx.baseCurrency) }
    var base by rememberSaveable(id) { mutableStateOf(payment?.amount?.let(state.fx::inputBase).orEmpty()) }
    val originalRefund = payment?.refund
    var refund by rememberSaveable(id) { mutableStateOf(originalRefund?.amount.orEmpty()) }
    var refundCurrency by rememberSaveable(id) { mutableStateOf(originalRefund?.currency ?: state.fx.baseCurrency) }
    var refundBase by rememberSaveable(id) { mutableStateOf(originalRefund?.let(state.fx::inputBase).orEmpty()) }
    var paidDay by rememberSaveable(id) { mutableStateOf(payment?.paidDay ?: today) }
    var start by rememberSaveable(id) { mutableStateOf(payment?.startDay ?: defaultStart) }
    var end by rememberSaveable(id) { mutableStateOf(payment?.endDay) }
    var source by rememberSaveable(id) { mutableStateOf(payment?.source ?: PaymentSource.MANUAL) }
    var note by rememberSaveable(id) { mutableStateOf(payment?.note.orEmpty()) }
    val linkedBundle = payment != null && state.isBundleAllocation(payment)
    var submitted by rememberSaveable(id) { mutableStateOf(false) }
    var suggestedEnd: Long? = null
    val suggestionError = if (end == null) inputError { suggestedEnd = Billing.suggestedEnd(subscription, start) } else null
    val selectedEnd = end ?: suggestedEnd
    val endError = when {
        suggestionError != null -> suggestionError
        selectedEnd == null -> "请选择到期日"
        selectedEnd <= start -> "到期日必须晚于服务开始日期"
        else -> null
    }
    val moneyError = if (!linkedBundle && amount.isNotBlank()) inputError { state.money(amount, currency, base, payment?.amount) } else null
    val refundError = if (refund.isBlank()) null else inputError {
        val entered = state.money(refund, refundCurrency, refundBase, originalRefund)
        require(amount.isNotBlank() || entered.amount.toBigDecimal().signum() == 0) { "请先补录付费金额，再填写退款金额" }
    }
    GuardFormBack(id, actions.busy, back, amount, currency, base, refund, refundCurrency, refundBase,
        paidDay, start, end, source, note)
    val errors = rememberFormErrors(id)
    errors.ScrollToError()

    ScrollPage {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SubscriptionAvatar(subscription)
            Section(subscription.name)
        }
        if (linkedBundle) {
            FormGroup {
                DetailLine("联合会员分摊", paymentAmountText(requireNotNull(payment)))
                DetailLine("服务区间", "${dateText(start)} 至 ${dateText(requireNotNull(end))}")
            }
        } else {
            FormGroup("付费信息") {
                MoneyFields("实付金额（可留空）", amount, { amount = it; base = "" }, currency, { currency = it; base = "" },
                    base, { base = it }, error = moneyError.takeIf { submitted }, modifier = errors.field("money"))
                DateField("付款日期", paidDay) { paidDay = it }
                SelectField("付款来源", source, listOf(PaymentSource.MANUAL, PaymentSource.PROMO), ::paymentSourceText) { source = it }
            }
            FormGroup("服务区间") {
                DateField("服务开始日期", start) { start = it }
                DateField("到期日", selectedEnd, endError.takeIf { submitted }, errors.field("end")) { end = it }
            }
        }
        FormGroup {
            MoneyFields("退款金额", refund, { refund = it; refundBase = "" }, refundCurrency, { refundCurrency = it; refundBase = "" },
                refundBase, { refundBase = it }, error = refundError.takeIf { submitted }, currencyLabel = "退款币种",
                conversionLabel = "退款折算金额（${state.fx.baseCurrency}）", modifier = errors.field("refund"))
            TextField("备注", note, { note = it }, imeAction = ImeAction.Done)
        }
        SaveButton(actions.busy) {
            submitted = true
            val firstError = when {
                moneyError != null -> "money"
                !linkedBundle && endError != null -> "end"
                refundError != null -> "refund"
                else -> null
            }
            if (firstError != null) {
                errors.reveal(firstError)
                return@SaveButton
            }
            val refunded = if (refund.isBlank()) null else state.money(refund, refundCurrency, refundBase, originalRefund)
            val row = if (payment != null && linkedBundle) {
                payment.copy(refund = refunded, note = note.trim())
            } else {
                Payment(
                    id = payment?.id ?: newId(), subscriptionId = subscription.id, paidDay = paidDay,
                    startDay = start, endDay = requireNotNull(selectedEnd),
                    amount = amount.trim().takeIf(String::isNotEmpty)?.let { state.money(it, currency, base, payment?.amount) },
                    refund = refunded, source = source, note = note.trim(),
                    bundleWeight = payment?.bundleWeight, bundleFixed = payment?.bundleFixed,
                )
            }
            actions.update(if (payment == null) "登记付费 · ${subscription.name}" else "编辑付费 · ${subscription.name}", done = back) { current ->
                current.savePayment(row, payment)
            }
        }
    }
}
