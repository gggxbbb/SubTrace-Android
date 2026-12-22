package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import icu.gxb.subtrace.data.PreparedScreenChange
import icu.gxb.subtrace.data.eventlog.CashDraft
import icu.gxb.subtrace.data.eventlog.CashSource
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.CreditSource
import icu.gxb.subtrace.data.eventlog.CurrencyCode
import icu.gxb.subtrace.data.eventlog.DecimalValue
import icu.gxb.subtrace.data.eventlog.LedgerCommand
import icu.gxb.subtrace.data.eventlog.LedgerEventPayload
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.LedgerValue
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.data.eventlog.RefundPurpose
import icu.gxb.subtrace.data.eventlog.RepositoryState
import icu.gxb.subtrace.data.eventlog.ScreenLedgerProjection
import icu.gxb.subtrace.data.eventlog.refundPrincipal
import icu.gxb.subtrace.data.eventlog.withdrawPrincipal
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.enteredDecimal
import icu.gxb.subtrace.domain.originalCurrencyCode
import icu.gxb.subtrace.domain.plain
import icu.gxb.subtrace.domain.requireCurrencyPrecision
import icu.gxb.subtrace.platform.newId
import icu.gxb.subtrace.platform.rememberBusinessDay
import java.io.IOException
import kotlinx.coroutines.CancellationException

private enum class FundsAction(val title: String) {
    CORRECT("更正付款"), REFUND("登记退款"), CORRECT_REFUND("更正退款"), CREDIT("新增余额"), SPEND("使用余额"), WITHDRAW("提取余额"), EXPIRE("确认余额过期"),
}

private val actualCashModes = listOf(CashEntryMode.KNOWN, CashEntryMode.PENDING, CashEntryMode.USER_UNKNOWN, CashEntryMode.UNCONVERTED)

private fun amountModeText(mode: CashEntryMode): String = when (mode) {
    CashEntryMode.KNOWN -> "金额已知"
    CashEntryMode.PENDING -> "金额待确认"
    CashEntryMode.USER_UNKNOWN -> "金额不记"
    CashEntryMode.UNCONVERTED -> "已知原币，折算待确认"
    else -> mode.label
}

internal fun CompiledLedger.cashFactOwner(fact: LedgerId): LedgerId? {
    val refund = refunds[fact]
    val payment = cash[refund?.payment ?: fact] ?: return null
    return refund?.owner ?: refund?.entitlement?.let { entitlements[it]?.subscription } ?: payment.subscription
        ?: allocations.firstOrNull { it.cash == payment.id }?.destination?.reference?.let { entitlements[it]?.subscription }
}

@Composable
internal fun FundsScreen(initialState: LedgerState, subscriptionId: String, focusFact: String, actions: LedgerActions) {
    val state by actions.store.state.collectAsStateWithLifecycle(initialValue = initialState)
    val repository by actions.store.repositoryStatus.collectAsStateWithLifecycle()
    val compiled = (repository as? RepositoryState.Ready)?.ledger ?: return LoadingLedger()
    val subscription = state.subscriptions[subscriptionId] ?: return EmptyPage("找不到订阅")
    val owner = LedgerId(subscriptionId)
    val today = rememberBusinessDay(compiled.timezone)
    val ownEntitlements = remember(compiled, owner) { compiled.entitlements.values.filter { it.subscription == owner }.mapTo(mutableSetOf()) { it.id } }
    val allocations = remember(compiled) { compiled.allocations.groupBy { it.cash } }
    val cash = remember(compiled, owner, focusFact) {
        val focusedCash = compiled.refunds.values.firstOrNull { it.id.value == focusFact }?.payment?.value ?: focusFact
        compiled.cash.values.filter { it.subscription == owner || allocations[it.id].orEmpty().any { part -> part.destination.reference in ownEntitlements } }
            .sortedWith(compareByDescending<icu.gxb.subtrace.data.eventlog.LedgerCash> { it.id.value == focusedCash }.thenByDescending { it.on })
    }
    val credits = remember(compiled, owner) { compiled.merchantBalances.values.filter { it.subscription == owner }.sortedByDescending { it.on } }
    var action by rememberSaveable { mutableStateOf<FundsAction?>(null) }
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    fun open(operation: FundsAction, id: LedgerId? = null) { action = operation; target = id?.value }
    fun amount(value: LedgerValue) = ledgerValueText(compiled.exchange.displayValue(value), compiled.exchange.display.code.value)
    ScrollPage {
        Text(subscription.name, style = MaterialTheme.typography.headlineSmall)
        Section("商户余额")
        Button(onClick = { open(FundsAction.CREDIT) }) { Text("新增余额") }
        if (credits.isEmpty()) Text("暂无商户余额", color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (credit in credits) FormGroup(creditSourceText(credit.source)) {
            DetailLine("登记日期", dateText(credit.on))
            DetailLine("余额原币", credit.remainingOriginal?.let(::recordedAmountText) ?: "金额未知")
            DetailLine("成本余额", amount(credit.balance))
            credit.expires?.let { DetailLine("失效日期", dateText(it)) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (credit.expires == null || today < credit.expires) {
                    if (ownEntitlements.isNotEmpty()) TextButton(onClick = { open(FundsAction.SPEND, credit.id) }) { Text("使用余额") }
                    if (credit.source != CreditSource.GIFT) TextButton(onClick = { open(FundsAction.WITHDRAW, credit.id) }) { Text("提取余额") }
                } else if (compiled.facts.activeFacts.none { (it.payload as? icu.gxb.subtrace.data.eventlog.MerchantExpire)?.credit == credit.id })
                    TextButton(onClick = { open(FundsAction.EXPIRE, credit.id) }) { Text("确认过期") }
            }
        }
        Section("现金记录")
        if (cash.isEmpty()) Text("暂无实际付款", color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (payment in cash) FormGroup(if (payment.source == CashSource.PREDEPOSIT) "商户预存" else if (payment.bundle != null) "联合会员购买" else "付款") {
            DetailLine("付款日期", dateText(payment.on))
            DetailLine("实付原币", recordedAmountText(payment.original))
            DetailLine("账本金额", amount(payment.value))
            if (payment.bundle != null) {
                val parts = allocations[payment.id].orEmpty().filter { it.destination.reference in ownEntitlements }
                for (part in parts) DetailLine("本订阅分摊", amount(part.amount))
            }
            val raw = compiled.facts.facts.getValue(payment.id).payload as LedgerEventPayload.CashPay
            raw.pendingReminder?.let { DetailLine("补录提醒日期", it.value) }
            for (refund in compiled.refunds.values.filter { it.payment == payment.id &&
                (it.owner == owner || it.entitlement in ownEntitlements || payment.subscription == owner && it.owner == null) }.sortedBy { it.on }) {
                DetailLine(refundPurposeText(refund.purpose), "${dateText(refund.on)} · ${recordedAmountText(refund.original)} · ${amount(refund.value)}")
                if (refund.purpose != RefundPurpose.MERCHANT_WITHDRAWAL) TextButton(onClick = { open(FundsAction.CORRECT_REFUND, refund.id) }) { Text("更正退款") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (payment.subscription == owner) TextButton(onClick = { open(FundsAction.CORRECT, payment.id) }) {
                    Text(if (payment.original == RecordedAmount.Pending || !payment.value.complete) "补录金额" else "更正付款")
                }
                if (payment.source != CashSource.PREDEPOSIT) TextButton(onClick = { open(FundsAction.REFUND, payment.id) }) { Text("登记退款") }
            }
        }
    }
    val selected = action
    if (selected != null) FundsEditor(selected, target?.let(::LedgerId), state, compiled, owner, today, actions) { action = null; target = null }
}

@Composable
private fun FundsEditor(action: FundsAction, target: LedgerId?, state: LedgerState, compiled: CompiledLedger, owner: LedgerId,
    today: Long, actions: LedgerActions, dismiss: () -> Unit) {
    val correctingRefund = action == FundsAction.CORRECT_REFUND
    val refundAction = action == FundsAction.REFUND || correctingRefund
    val oldRefund = if (correctingRefund) target?.let { compiled.facts.facts[it]?.payload as? LedgerEventPayload.CashRefund } else null
    val payment = (oldRefund?.payment ?: target)?.let(compiled.cash::get)
    val credit = target?.let(compiled.merchantBalances::get)
    val oldCash = if (action == FundsAction.CORRECT) payment?.let { compiled.facts.facts[it.id]?.payload as? LedgerEventPayload.CashPay } else null
    val original = payment?.original as? RecordedAmount.Known ?: credit?.remainingOriginal
    val oldAmount = oldCash?.amount ?: oldRefund?.amount
    val oldMoney = oldAmount?.let { ScreenLedgerProjection(compiled, today).money(it, oldCash?.booking ?: oldRefund?.booking) }
    val oldOriginal = oldAmount as? RecordedAmount.Known
    val entitlements = compiled.entitlements.values.filter { it.subscription == owner && (!refundAction ||
        compiled.allocations.any { allocation -> allocation.cash == payment?.id && allocation.destination.reference == it.id }) }
    val requestId = rememberSaveable { newId() }
    var mode by rememberSaveable { mutableStateOf(when {
        oldAmount == RecordedAmount.Pending -> CashEntryMode.PENDING
        oldAmount == RecordedAmount.UserUnknown -> CashEntryMode.USER_UNKNOWN
        oldOriginal != null && oldMoney == null -> CashEntryMode.UNCONVERTED
        else -> CashEntryMode.KNOWN
    }) }
    var day by rememberSaveable { mutableStateOf((oldCash?.on ?: oldRefund?.on)?.day?.toEpochDay() ?: today) }
    var amount by rememberSaveable { mutableStateOf(oldOriginal?.value?.value.orEmpty()) }
    var currency by rememberSaveable { mutableStateOf(oldOriginal?.currency?.value ?: original?.currency?.value ?: state.fx.baseCurrency) }
    var base by rememberSaveable { mutableStateOf(oldMoney?.let(state.fx::inputBase).orEmpty()) }
    var pending by rememberSaveable { mutableStateOf(oldCash?.pendingReminder?.day?.toEpochDay()) }
    var purpose by rememberSaveable { mutableStateOf(oldRefund?.purpose ?: RefundPurpose.PRICE_REDUCTION) }
    var principal by rememberSaveable { mutableStateOf(oldRefund?.principalReduction?.value.orEmpty()) }
    var confirmDifference by rememberSaveable { mutableStateOf(oldRefund?.confirmedExchangeDifference != null) }
    var actualEnd by rememberSaveable { mutableStateOf(compiled.facts.activeFacts.mapNotNull { it.payload as? LedgerEventPayload.EntitlementEnd }
        .firstOrNull { it.entitlement == oldRefund?.entitlement }?.on?.day?.toEpochDay() ?: today) }
    var source by rememberSaveable { mutableStateOf(CreditSource.PREDEPOSIT) }
    var expiry by rememberSaveable { mutableStateOf(compiled.facts.activeFacts.mapNotNull { it.payload as? icu.gxb.subtrace.data.eventlog.MerchantCredit }
        .firstOrNull { it.reference == target && oldRefund != null }?.expires?.day?.toEpochDay()) }
    var selectedEntitlement by rememberSaveable { mutableStateOf(if (correctingRefund) oldRefund?.entitlement?.value.orEmpty() else entitlements.singleOrNull()?.id?.value.orEmpty()) }
    var reviewHead by rememberSaveable { mutableStateOf<String?>(null) }
    var resultHead by rememberSaveable { mutableStateOf<String?>(null) }
    var prepared by remember { mutableStateOf<PreparedScreenChange?>(null) }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    val crossCurrency = original != null && currency.uppercase() != original.currency.value
    val requirePrincipal = (refundAction || action == FundsAction.WITHDRAW) && original != null &&
        (crossCurrency || mode in setOf(CashEntryMode.PENDING, CashEntryMode.USER_UNKNOWN) || oldRefund?.principalReduction != null)
    fun principalValue(): DecimalValue? = principal.takeIf { requirePrincipal && it.isNotBlank() }?.let { raw ->
        val value = enteredDecimal(raw, "原币本金")
        original?.let { requireCurrencyPrecision(value, it.currency.value) }
        DecimalValue(value.plain())
    }
    fun draft() = requireNotNull(cashDraft(state, mode, day, amount, currency, base, if (action in setOf(FundsAction.CORRECT, FundsAction.CREDIT)) pending else null, oldMoney))
    fun command(): LedgerCommand = when (action) {
        FundsAction.CORRECT -> LedgerCommand.CorrectCash(owner, requireNotNull(target), draft())
        FundsAction.REFUND, FundsAction.CORRECT_REFUND -> {
            val entitlement = selectedEntitlement.takeIf(String::isNotBlank)?.let(::LedgerId)
            require(correctingRefund || entitlements.isEmpty() || entitlement != null) { "请选择退款归属的权益" }
            require(!crossCurrency || principalValue() != null) { "跨币种退款须填写原币本金" }
            LedgerCommand.Refund(owner, requireNotNull(payment).id, entitlement, if (correctingRefund) requireNotNull(target) else LedgerId(requestId), draft(), purpose,
                principalValue(), confirmDifference, actualEnd, expiry, correctingRefund)
        }
        FundsAction.CREDIT -> LedgerCommand.AddCredit(owner, LedgerId(requestId), draft(), source, expiry)
        FundsAction.SPEND -> {
            val balance = requireNotNull(credit)
            val units = enteredDecimal(amount, "消费金额")
            val code = balance.remainingOriginal?.currency?.value ?: originalCurrencyCode(currency)
            requireCurrencyPrecision(units, code)
            require(selectedEntitlement.isNotBlank()) { "请选择余额用于的权益" }
            LedgerCommand.SpendCredit(owner, balance.id, LedgerId(selectedEntitlement), CashDraft(day, RecordedAmount.Known(DecimalValue(units.plain()), CurrencyCode(code))))
        }
        FundsAction.WITHDRAW -> {
            require(!requirePrincipal || principalValue() != null) { "请填写原币提取本金" }
            LedgerCommand.WithdrawCredit(owner, requireNotNull(target), draft(), principalValue(), confirmDifference)
        }
        FundsAction.EXPIRE -> LedgerCommand.ExpireCredit(owner, requireNotNull(target), day)
    }
    fun canonical(value: LedgerValue) = ledgerValueText(compiled.exchange.displayValue(value), compiled.exchange.display.code.value)
    val difference = if (refundAction || action == FundsAction.WITHDRAW) runCatching {
        val draft = draft()
        val returned = draft.booked?.let { LedgerValue(it.base.toBigDecimal()) } ?: compiled.exchange.value(LedgerId(requestId), draft.original)
        val portion = if (refundAction) compiled.refundPrincipal(requireNotNull(payment), draft.original, principalValue(), if (correctingRefund) requireNotNull(target) else LedgerId(requestId))
            else compiled.withdrawPrincipal(requireNotNull(credit), draft.original, principalValue(), day)
        returned - portion
    }.getOrNull() else null
    LaunchedEffect(reviewHead, compiled.facts.head) {
        if (resultHead != null && resultHead == compiled.facts.head?.value) { dismiss(); return@LaunchedEffect }
        val head = reviewHead ?: return@LaunchedEffect
        if (prepared == null) {
            problem = try { inputError {
                prepared = requireNotNull(actions.store.prepareCommand(action.title, head, command())) { "没有需要保存的变更" }
                resultHead = prepared?.preview?.transaction?.newHead
            } } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: IOException) { error.message ?: "无法读取账本" }
            catch (error: IllegalStateException) { error.message ?: "无法预览资金变更" }
            if (problem != null) reviewHead = null
        }
    }
    val candidate = prepared
    if (candidate != null) {
        val after = candidate.preview.result
        val before = candidate.before
        val queriesBefore = LedgerQueries(before)
        val queriesAfter = LedgerQueries(after)
        val affected = after.entitlements.values.filter { it.subscription == owner && (before.entitlements[it.id] != it ||
            (before.entitlements[it.id] != null && queriesBefore.entitlementCost(it.id) != queriesAfter.entitlementCost(it.id))) }.mapTo(linkedSetOf()) { it.id.value }
        AlertDialog(onDismissRequest = { if (!actions.busy) { prepared = null; reviewHead = null; resultHead = null } }, title = { Text("确认${action.title}") },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (cash in after.cash.values.filter { before.cash[it.id] != it }) DetailLine("实际付款", "${dateText(cash.on)} · ${recordedAmountText(cash.original)} · ${canonical(cash.value)}")
                for (refund in after.refunds.values.filter { before.refunds[it.id] != it }) {
                    DetailLine(refundPurposeText(refund.purpose), "${dateText(refund.on)} · ${recordedAmountText(refund.original)} · ${canonical(refund.value)}")
                    DetailLine("核减成本本金", canonical(refund.principal))
                    if (!refund.exchangeDifference.complete || refund.exchangeDifference.known.signum() != 0) DetailLine("汇兑差额", canonical(refund.exchangeDifference))
                }
                for (balance in after.merchantBalances.values.filter { before.merchantBalances[it.id] != it }) {
                    DetailLine("保存后商户余额", balance.remainingOriginal?.let(::recordedAmountText) ?: "金额未知")
                    DetailLine("保存后成本余额", canonical(balance.balance))
                }
                if (affected.isNotEmpty()) Text(candidate.describeEntries(affected))
                for (warning in candidate.preview.warnings) Text(warning.message, color = MaterialTheme.colorScheme.error)
            } }, confirmButton = { TextButton(enabled = !actions.busy, onClick = {
                actions.run { actions.savePreparedWithUndo(candidate, "已保存${action.title}", {
                    if (pending != null) actions.requestReminderPermission()
                    dismiss()
                }, warningsConfirmed = candidate.preview.warnings.isNotEmpty()) }
            }) { Text("确认保存") } }, dismissButton = { TextButton(enabled = !actions.busy, onClick = { prepared = null; reviewHead = null; resultHead = null }) { Text("返回") } })
        return
    }
    AlertDialog(onDismissRequest = { if (!actions.busy) dismiss() }, title = { Text(action.title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (refundAction) {
                if (correctingRefund) DetailLine("退款用途", refundPurposeText(purpose)) else SelectField("退款用途", purpose, RefundPurpose.entries - RefundPurpose.MERCHANT_WITHDRAWAL, ::refundPurposeText) { purpose = it }
                if (!correctingRefund && entitlements.isNotEmpty()) SelectField("退款归属权益", selectedEntitlement, entitlements.map { it.id.value }, { key ->
                    entitlements.find { it.id.value == key }?.let { "${compiled.plans.getValue(it.definition.plan).name} · ${servicePeriodText(it.definition.start, it.actualEnd)}" } ?: "请选择"
                }) { selectedEntitlement = it }
                if (purpose == RefundPurpose.EARLY_END) DateField("实际权益结束日", actualEnd) { actualEnd = it }
            }
            if (action == FundsAction.CREDIT) SelectField("余额来源", source, listOf(CreditSource.PREDEPOSIT, CreditSource.GIFT), ::creditSourceText) { source = it; mode = CashEntryMode.KNOWN }
            if (action in setOf(FundsAction.CORRECT, FundsAction.REFUND, FundsAction.CORRECT_REFUND, FundsAction.CREDIT, FundsAction.WITHDRAW)) {
                CashDraftFields(mode, day, amount, currency, base, pending, { mode = it; confirmDifference = false }, { day = it; confirmDifference = false },
                    { amount = it; confirmDifference = false }, { currency = it; base = ""; confirmDifference = false }, { base = it; confirmDifference = false }, { pending = it },
                    modes = if (action == FundsAction.CREDIT && source == CreditSource.GIFT) listOf(CashEntryMode.KNOWN, CashEntryMode.UNCONVERTED) else actualCashModes,
                    dateLabel = when (action) { FundsAction.REFUND, FundsAction.CORRECT_REFUND -> "退款日期"; FundsAction.WITHDRAW -> "提取日期"; FundsAction.CREDIT -> "到账日期"; else -> "付款日期" },
                    amountLabel = when (action) { FundsAction.REFUND, FundsAction.CORRECT_REFUND -> "退款金额"; FundsAction.WITHDRAW -> "提取金额"; FundsAction.CREDIT -> "余额金额"; else -> "实付金额" },
                    allowReminder = action == FundsAction.CORRECT || action == FundsAction.CREDIT && source == CreditSource.PREDEPOSIT,
                    modeLabel = "金额状态", labelForMode = ::amountModeText)
            }
            if (requirePrincipal) TextField("核减原币本金（${original?.currency?.value}）", principal, { principal = it; confirmDifference = false }, keyboard = KeyboardType.Decimal)
            if (difference?.complete == true && difference.known.signum() != 0) {
                DetailLine("汇兑差额", canonical(difference))
                FilterChip(confirmDifference, { confirmDifference = !confirmDifference }, label = { Text("确认汇兑差额") })
            }
            if (action == FundsAction.CREDIT || refundAction && purpose == RefundPurpose.MERCHANT_BALANCE) {
                DateField("余额失效日期（可留空）", expiry) { expiry = it }
                if (expiry != null) TextButton(onClick = { expiry = null }) { Text("清除失效日期") }
            }
            if (action == FundsAction.SPEND) {
                SelectField("用于权益", selectedEntitlement, entitlements.map { it.id.value }, { key ->
                    entitlements.find { it.id.value == key }?.let { "${compiled.plans.getValue(it.definition.plan).name} · ${servicePeriodText(it.definition.start, it.actualEnd)}" } ?: "请选择"
                }) { selectedEntitlement = it }
                DateField("实际消费日期", day) { day = it }
                if (credit?.remainingOriginal == null) TextField("消费币种", currency, { currency = it.uppercase() })
                TextField("消费金额（${credit?.remainingOriginal?.currency?.value ?: currency}）", amount, { amount = it }, keyboard = KeyboardType.Decimal)
                DetailLine("可用余额", credit?.remainingOriginal?.let(::recordedAmountText) ?: "金额未知")
            }
            if (action == FundsAction.EXPIRE) DateField("实际失效日期", day) { day = it }
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton(enabled = !actions.busy && reviewHead == null, onClick = {
        problem = inputError { command() }
        if (problem == null) reviewHead = compiled.facts.head?.value
    }) { Text("预览") } }, dismissButton = { TextButton(enabled = !actions.busy, onClick = dismiss) { Text("取消") } })
}
