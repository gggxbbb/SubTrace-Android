package com.gggxbbb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.gggxbbb.subtrace.data.RecordKind
import com.gggxbbb.subtrace.domain.Billing
import com.gggxbbb.subtrace.domain.LedgerState
import com.gggxbbb.subtrace.domain.Payment
import com.gggxbbb.subtrace.domain.PaymentSource
import com.gggxbbb.subtrace.domain.TrackingMode
import com.gggxbbb.subtrace.domain.newId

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
        DetailLine("订阅", subscription.name)
        DetailLine("实付金额", moneyText(payment.amount))
        DetailLine("退款金额", "¥${decimalText(payment.refundedBase.toBigDecimal())}")
        DetailLine("付款日期", dateText(payment.paidDay))
        DetailLine("服务开始日期", dateText(payment.startDay))
        DetailLine("到期日", dateText(payment.endDay))
        DetailLine("付款来源", paymentSourceText(payment.source))
        if (payment.note.isNotEmpty()) DetailLine("备注", payment.note)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { navigate(Screen(Page.EDIT_PAYMENT, payment.id, subscription.id)) }) {
                Text(if (payment.amount == null) "补录金额" else "编辑付费")
            }
            TextButton(onClick = { history(RecordKind.PAYMENT, id) }) { Text("修改历史") }
        }
        val bundleId = payment.bundleId
        if (bundleId != null) {
            TextButton(onClick = { navigate(Screen(Page.BUNDLE, bundleId)) }) { Text("查看联合会员") }
        } else {
            TextButton(onClick = { confirmation = PaymentConfirmation.RECHAIN }) { Text("顺延后续服务区间") }
            TextButton(onClick = { confirmation = PaymentConfirmation.DELETE }) { Text("删除付费记录") }
        }
    }
    when (confirmation) {
        PaymentConfirmation.DELETE -> ConfirmDialog(
            "删除付费记录", "订阅的到期日和报表会重新计算。可以从修改历史恢复。", "删除", { confirmation = null },
        ) {
            actions.update("删除付费记录 · ${subscription.name}", done = back) { current ->
                require(current.payments[id]?.bundleId == null) { "请在联合会员中修改该记录" }
                val payments = current.payments - id
                val latest = requireNotNull(current.subscriptions[subscription.id]) { "找不到这笔订阅" }
                current.copy(
                    payments = payments,
                    subscriptions = current.subscriptions + (latest.id to Billing.withPaymentAnchor(latest, payments.values)),
                )
            }
            confirmation = null
        }
        PaymentConfirmation.RECHAIN -> ConfirmDialog(
            "顺延后续服务区间", "保留这笔付费的日期，将后续记录按顺序接续，每笔的服务天数保持一致。", "顺延", { confirmation = null },
        ) {
            actions.update("顺延付费服务区间 · ${subscription.name}") { Billing.rechain(it, subscription.id, id) }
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
    val today = Billing.today()
    val defaultStart = Billing.nextPaymentStart(subscription, related, today)
    val defaultPrice = if (payment == null) subscription.standardPrice else payment.amount
    var amount by rememberSaveable(id) { mutableStateOf(defaultPrice?.amount.orEmpty()) }
    var currency by rememberSaveable(id) { mutableStateOf(defaultPrice?.currency ?: "CNY") }
    var base by rememberSaveable(id) { mutableStateOf(defaultPrice?.base.orEmpty()) }
    var refund by rememberSaveable(id) { mutableStateOf(payment?.refundedBase ?: "") }
    var paidDay by rememberSaveable(id) { mutableStateOf(payment?.paidDay ?: today) }
    var start by rememberSaveable(id) { mutableStateOf(payment?.startDay ?: defaultStart) }
    var end by rememberSaveable(id) { mutableStateOf(payment?.endDay) }
    var source by rememberSaveable(id) { mutableStateOf(payment?.source ?: PaymentSource.MANUAL) }
    var note by rememberSaveable(id) { mutableStateOf(payment?.note.orEmpty()) }
    val linkedBundle = payment?.bundleId != null
    val predicted = if (subscription.mode == TrackingMode.CYCLE) {
        Billing.advance(start, subscription.cycleUnit, subscription.cycleCount)
    } else null

    ScrollPage {
        Section(subscription.name)
        if (linkedBundle) {
            DetailLine("联合会员分摊", moneyText(payment.amount))
            DetailLine("服务区间", "${dateText(start)} 至 ${dateText(requireNotNull(end))}")
        } else {
            DateField("付款日期", paidDay) { paidDay = it }
            DateField("服务开始日期", start) { start = it }
            DateField("到期日", end ?: predicted) { end = it }
            MoneyFields("实付金额（可留空）", amount, { amount = it; base = "" }, currency, { currency = it; base = "" }, base, { base = it })
            SelectField("付款来源", source, PaymentSource.entries.filter { it != PaymentSource.BUNDLE || source == it }, ::paymentSourceText) { source = it }
        }
        TextField("退款金额（人民币）", refund, { refund = it }, KeyboardType.Decimal)
        TextField("备注", note, { note = it })
        SaveButton(actions.busy) {
            actions.update(if (payment == null) "登记付费 · ${subscription.name}" else "编辑付费 · ${subscription.name}", done = back) { current ->
                val latest = if (payment == null) null else requireNotNull(current.payments[id]) { "找不到付费记录" }
                val refunded = refund.trim().ifEmpty { "0" }.toBigDecimalOrNull()
                    ?: throw IllegalArgumentException("请输入有效的退款金额")
                val row = if (latest?.bundleId != null) {
                    latest.copy(refundedBase = refunded.toPlainString(), note = note.trim())
                } else {
                    Payment(
                        id = latest?.id ?: newId(), subscriptionId = subscription.id, paidDay = paidDay,
                        startDay = start, endDay = end ?: predicted ?: throw IllegalArgumentException("请选择到期日"),
                        amount = amount.trim().takeIf(String::isNotEmpty)?.let { Billing.money(it, currency, base, current.rates) },
                        refundedBase = refunded.toPlainString(), source = source, note = note.trim(),
                        bundleWeightBase = latest?.bundleWeightBase, bundleFixedBase = latest?.bundleFixedBase,
                    )
                }
                val payments = current.payments + (row.id to row)
                val latestSubscription = requireNotNull(current.subscriptions[subscription.id]) { "找不到这笔订阅" }
                current.copy(
                    payments = payments,
                    subscriptions = current.subscriptions + (subscription.id to Billing.withPaymentAnchor(latestSubscription, payments.values)),
                )
            }
        }
    }
}
