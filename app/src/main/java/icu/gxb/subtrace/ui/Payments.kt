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
import androidx.compose.material3.FilterChip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.data.PlanChangePreview
import icu.gxb.subtrace.data.PreparedScreenChange
import icu.gxb.subtrace.data.StalePreviewException
import icu.gxb.subtrace.data.previewPlanChange
import icu.gxb.subtrace.data.removePaymentWithUpgrades
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.BillingPeriod
import icu.gxb.subtrace.data.eventlog.eventUnit
import icu.gxb.subtrace.data.eventlog.endFrom
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.CoverageKind
import icu.gxb.subtrace.data.eventlog.LedgerEventPayload
import icu.gxb.subtrace.data.eventlog.LedgerNoticeKind
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.data.eventlog.RefundPurpose
import icu.gxb.subtrace.data.eventlog.screenUnit
import icu.gxb.subtrace.data.eventlog.RepositoryState
import icu.gxb.subtrace.data.eventlog.totalValue
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.CashIssue
import icu.gxb.subtrace.domain.editableServiceDates
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.PlanPeriods
import icu.gxb.subtrace.domain.PlanUpgrade
import icu.gxb.subtrace.domain.UpgradeCompensationMethod
import icu.gxb.subtrace.domain.ServiceTerm
import icu.gxb.subtrace.domain.currencyFractionDigits
import icu.gxb.subtrace.domain.enteredDecimal
import icu.gxb.subtrace.domain.requireCurrencyPrecision
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.domain.isBundleAllocation
import icu.gxb.subtrace.domain.savePayment
import icu.gxb.subtrace.platform.matchesReminder
import icu.gxb.subtrace.platform.ReminderProof
import icu.gxb.subtrace.platform.businessToday
import icu.gxb.subtrace.platform.SubscriptionAvatar
import icu.gxb.subtrace.platform.newId
import java.math.RoundingMode
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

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
    val related = remember(state.payments, subscription.id) { state.payments.values.filter { it.subscriptionId == subscription.id } }
    val repositoryState by actions.store.repositoryStatus.collectAsStateWithLifecycle()
    val ledger = (repositoryState as? RepositoryState.Ready)?.ledger ?: return EmptyPage("账本正在加载")
    val entitlementId = LedgerId(id)
    val timeline = ledger.entitlements[entitlementId] ?: return EmptyPage("找不到这笔付费记录")
    val name = ledger.plans.getValue(timeline.definition.plan).name
    val end = timeline.actualEnd
    val change = ledger.upgrades.firstOrNull { it.target == entitlementId }
    var rechain by rememberSaveable(id) { mutableStateOf(false) }
    val delete = rememberEntryDeletion(state, subscription.id, id, actions, "删除服务记录",
        "删除服务记录 · ${subscription.name}", "已删除服务记录", "", back) { it.removePaymentWithUpgrades(id) }
    ScrollPage {
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SubscriptionAvatar(subscription)
                    Text(subscription.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                }
                payment.upgrade?.let { DetailLine("折算升级", "${it.previousPlan} → $name") }
                    ?: name.takeIf { it != subscription.name }?.let { DetailLine("套餐", it) }
                payment.amount?.let { AmountFigure(if (state.isBundleAllocation(payment)) "成员分摊" else "实付金额", moneyText(it)) }
                    ?: paymentCashStatus(payment)?.let { DetailLine("实付金额", it) }
                val cashIds = ledger.allocations.filter { it.destination.reference == entitlementId }.map { it.cash }.toSet()
                val refunds = ledger.refunds.values.filter { it.payment in cashIds && (it.entitlement == null || it.entitlement == entitlementId) }
                for (refund in refunds) DetailLine("退款 · ${dateText(refund.on)}", ledgerValueText(ledger.exchange.displayValue(refund.value), ledger.exchange.display.code.value))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val managed = timeline.definition.source in setOf(icu.gxb.subtrace.data.eventlog.EntitlementSource.TRIAL, icu.gxb.subtrace.data.eventlog.EntitlementSource.GRACE) ||
                timeline.definition.coverage != icu.gxb.subtrace.data.eventlog.CoverageKind.PRIMARY
            Button(onClick = { navigate(if (managed) Screen(Page.ENTITLEMENTS, subscription.id) else Screen(Page.EDIT_PAYMENT, payment.id, subscription.id)) }, shapes = ButtonDefaults.shapes()) {
                Text(if (managed) "管理权益" else "编辑记录")
            }
            FilledTonalButton(onClick = { history(RecordKind.PAYMENT, id) }, shapes = ButtonDefaults.shapes()) { Text("修改历史") }
            FilledTonalButton(onClick = {
                val cash = ledger.allocations.firstOrNull { it.destination.reference == entitlementId }?.cash?.value.orEmpty()
                navigate(Screen(Page.FUNDS, subscription.id, cash))
            }, shapes = ButtonDefaults.shapes()) { Text("资金明细") }
        }
        FormGroup {
            if (!payment.onlyExpiry) payment.paidDay?.let { DetailLine(if (payment.lifetime) "付款日期" else "登记日期", dateText(it)) }
            if (!payment.onlyExpiry) DetailLine("服务开始日期", dateText(payment.startDay))
            if (payment.lifetime) {
                DetailLine("权益类型", "终身")
                end?.let { DetailLine("权益结束日", dateText(it)) }
            } else {
                if (end != payment.endDay) DetailLine("原定到期日", dateText(requireNotNull(payment.endDay)))
                val actualEnd = requireNotNull(end)
                DetailLine(if (actualEnd < payment.startDay) "生效前折算升级" else "到期日", dateText(actualEnd))
            }
            payment.refundDay?.let { DetailLine("退款日期", dateText(it)) }
            if ((!payment.onlyExpiry && payment.paidDay != null) || payment.source != PaymentSource.MANUAL) {
                DetailLine("来源", paymentSourceText(payment.source))
            }
            if (payment.note.isNotEmpty()) DetailLine("备注", payment.note)
        }
        if (change != null && payment.upgrade != null) FormGroup("升级明细") {
            val upgrade = payment.upgrade
            DetailLine("折算补偿方式", compensationMethodText(upgrade.compensationMethod))
            upgrade.compensatedDays?.let { DetailLine("折算时长", "$it 天") }
            upgrade.referencePrice?.let { DetailLine("新套餐标准周期价", moneyText(it)) }
            if (upgrade.compensationMethod == UpgradeCompensationMethod.DAYS) {
                DetailLine("续费日期规则", if (upgrade.resetRenewalAnchor) "按延长后到期日" else "保持原计费周期")
            }
            upgrade.merchantCredit?.let { DetailLine("商户抵扣", moneyText(it)) }
            val currencyCode = ledger.exchange.display.code.value
            DetailLine("旧权益转入成本", ledgerValueText(ledger.exchange.displayValue(change.transferred), currencyCode))
            DetailLine("升级未抵扣成本", ledgerValueText(ledger.exchange.displayValue(change.loss), currencyCode))
            if (change.sources.size > 1) for (part in change.sources) {
                val old = ledger.entitlements.getValue(part.entitlement)
                val label = "${ledger.plans.getValue(old.definition.plan).name} · ${dateText(old.definition.start)}"
                DetailLine(label, "剩余 ${ledgerValueText(ledger.exchange.displayValue(part.remaining), currencyCode)} · 转入 ${ledgerValueText(ledger.exchange.displayValue(part.transferred), currencyCode)} · 损失 ${ledgerValueText(ledger.exchange.displayValue(part.loss), currencyCode)}")
            }
            if (!change.discount.complete || change.discount.known.signum() > 0) {
                DetailLine("商户额外优惠", ledgerValueText(ledger.exchange.displayValue(change.discount), currencyCode))
            }
            DetailLine("新套餐成本", ledgerValueText(LedgerQueries(ledger).entitlementCost(entitlementId), currencyCode))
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
                val canRechain = related.none { it.onlyExpiry || it.upgrade != null || it.lifetime }
                if (canRechain) ManagementAction("顺延后续服务区间", Icons.Rounded.DateRange, 0, 2, !actions.busy) { rechain = true }
                ManagementAction("删除记录", Icons.Rounded.Delete, if (canRechain) 1 else 0, if (canRechain) 2 else 1,
                    !actions.busy, destructive = true, onClick = delete)
            }
        }
    }
    if (rechain) ConfirmDialog(
            "顺延后续服务区间", "保留这笔付费的日期，将后续记录按顺序接续，每笔的服务天数保持一致。", "顺延", { rechain = false },
        ) {
            actions.update("顺延付费服务区间 · ${subscription.name}") { current ->
                val next = Billing.rechain(current, subscription.id, id)
                require(current.payments.values.none { current.isBundleAllocation(it) && it != next.payments[it.id] }) {
                    "调整涉及联合会员服务区间，请在联合会员中核对"
                }
                next
            }
            rechain = false
    }
}

internal fun compensationMethodText(method: UpgradeCompensationMethod): String = when (method) {
    UpgradeCompensationMethod.MONEY -> "金额抵扣"
    UpgradeCompensationMethod.DAYS -> "折算时长"
    UpgradeCompensationMethod.NONE -> "无补偿"
    UpgradeCompensationMethod.UNKNOWN -> "补偿金额未知"
}

@Composable
internal fun PaymentForm(state: LedgerState, id: String, subscriptionId: String, actions: LedgerActions, back: () -> Unit,
    renewalDay: Long? = null, renewalProof: ReminderProof? = null) {
    val payment = state.payments[id]
    if (id.isNotEmpty() && payment == null) return EmptyPage("找不到这笔服务记录")
    val subscription = state.subscriptions[payment?.subscriptionId ?: subscriptionId] ?: return EmptyPage("找不到这笔订阅")
    val related = remember(state.payments, subscription.id) { state.payments.values.filter { it.subscriptionId == subscription.id } }
    val repositoryState by actions.store.repositoryStatus.collectAsStateWithLifecycle()
    val compiled = (repositoryState as? RepositoryState.Ready)?.ledger
    val owner = LedgerId(subscription.id)
    val primaryRelated = remember(related, compiled) { related.filter { compiled?.entitlements?.get(LedgerId(it.id))?.definition?.coverage != CoverageKind.ADDON &&
        compiled?.entitlements?.get(LedgerId(it.id))?.definition?.coverage != CoverageKind.PARALLEL } }
    val entryId = rememberSaveable(id, subscriptionId) { payment?.id ?: newId() }
    val currentDraft = unchangedEntryDraft(state, subscription.id)
    val today = state.businessToday()
    val originalChange = payment?.upgrade
    val linkedBundle = payment != null && state.isBundleAllocation(payment)
    var upgradeRequested by rememberSaveable(id) { mutableStateOf(originalChange != null) }
    var lifetime by rememberSaveable(id) { mutableStateOf(payment?.lifetime == true) }
    var paidDay by rememberSaveable(id) { mutableStateOf(payment?.paidDay) }
    val paymentDate = paidDay ?: today
    val previousEnd = compiled?.let { LedgerQueries(it).coverageEnd(owner, today) } ?: Billing.expiry(subscription, primaryRelated, today)
    var startOverride by rememberSaveable(id) { mutableStateOf(payment?.startDay) }
    val start = startOverride ?: if (upgradeRequested || lifetime) paymentDate else maxOf(paymentDate, renewalDay ?: previousEnd ?: paymentDate)
    var endOverride by rememberSaveable(id) { mutableStateOf(payment?.endDay) }
    var termUnit by rememberSaveable(id) { mutableStateOf(payment?.term?.unit) }
    var termCount by rememberSaveable(id) { mutableIntStateOf(payment?.term?.count ?: 1) }
    val sources = remember(subscription, related, start, entryId, upgradeRequested, lifetime) {
        if (upgradeRequested || (payment == null && lifetime)) Billing.upgradeSources(subscription, related, start, entryId) else emptyList()
    }
    val upgrading = upgradeRequested || (lifetime && sources.isNotEmpty())
    var sourceKey by rememberSaveable(id) { mutableStateOf(originalChange?.sourcePaymentId ?: "".takeIf { originalChange != null }) }
    val selected = sources.singleOrNull() ?: sources.firstOrNull { (it.paymentId ?: "") == sourceKey }
    var additionalSourceKeys by rememberSaveable(id) { mutableStateOf(ArrayList(originalChange?.additionalSources.orEmpty())) }
    val additionalOptions = sources.filter { it.paymentId != null && it.paymentId != selected?.paymentId }
    val additionalSources = additionalSourceKeys.filter { key -> additionalOptions.any { it.paymentId == key } }
    val sourceIds = listOfNotNull(selected?.paymentId) + additionalSources
    val transferCurrency = state.fx.baseCurrency
    val previousTransfers = originalChange?.sourceTransfers.orEmpty()
    val originalTransferInputs = previousTransfers.mapValues { (_, money) ->
        if (money.currency == transferCurrency) money.amount else state.fx.display(money.base.toBigDecimal())
            .setScale(currencyFractionDigits(transferCurrency), RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }
    var specifyTransfers by rememberSaveable(id) { mutableStateOf(previousTransfers.isNotEmpty()) }
    var transferInputs by rememberSaveable(id) { mutableStateOf(HashMap(originalTransferInputs)) }
    fun sourceTransfers() = sourceIds.associateWith { source ->
        val input = transferInputs[source].orEmpty()
        previousTransfers[source]?.takeIf { input == originalTransferInputs[source] }
            ?: state.money(input, transferCurrency, "")
    }
    val periods = remember(subscription, primaryRelated) { PlanPeriods(subscription, primaryRelated) }
    val originalPlanName = payment?.let(periods::explicitName).orEmpty()
    val trial = renewalProof?.takeIf { it.kind == LedgerNoticeKind.FIRST_CHARGE }?.let {
        compiled?.facts?.facts?.get(LedgerId(it.fact))?.payload as? LedgerEventPayload.EntitlementTrial
    }
    val rule = compiled?.let { LedgerQueries(it).billingRuleOn(owner, start) }?.takeIf { schedule ->
        primaryRelated.none { it.startDay > schedule.from.day.toEpochDay() && it.startDay <= start }
    }
    val trialDefinition = renewalProof?.takeIf { it.kind == LedgerNoticeKind.FIRST_CHARGE }
        ?.let { compiled?.entitlements?.get(LedgerId(it.fact))?.definition }
    val suggestedPlan = trialDefinition?.let { it.conversionPlan ?: it.plan } ?: rule?.plan
    val ordinaryPlan = payment?.let(periods::name) ?: compiled?.plans?.get(suggestedPlan)?.name ?: periods.currentPlan(start).name
    var nextPlan by rememberLedgerText(id) { originalPlanName }
    val planNameEdited = payment != null && nextPlan.trim() != originalPlanName.trim()
    var previousPlanOverride by rememberOptionalLedgerText(id) { originalChange?.previousPlan }
    val previousPlan = previousPlanOverride ?: selected?.planName.orEmpty()
    val suggestion = remember(compiled, subscription.id, ordinaryPlan, start, termUnit, termCount, upgrading, lifetime) {
        if (upgrading || lifetime || compiled == null) null else {
            val prior = compiled.entitlements.values.filter { it.subscription == owner && it.definition.start <= start &&
                compiled.plans[it.definition.plan]?.name == ordinaryPlan }.maxByOrNull { it.definition.start }
            val plan = prior?.definition?.plan ?: compiled.plans.values.firstOrNull { it.subscription == owner && it.name == ordinaryPlan }?.id
            val term = termUnit?.let { BillingPeriod(it.eventUnit(), termCount) } ?: rule?.term ?: prior?.definition?.period
                ?: periods.currentPlan(start).term?.let { BillingPeriod(it.unit.eventUnit(), it.count) }
            (trial?.firstCharge as? RecordedAmount.Known) ?: if (plan == null || term == null) null else LedgerQueries(compiled).suggestPrice(plan, term, start)?.amount
        }
    }
    val unconverted = payment?.cashIssue as? CashIssue.Unconverted
    var cashMode by rememberSaveable(id) { mutableStateOf(when {
        payment?.cashIssue is CashIssue.Pending -> CashEntryMode.PENDING
        unconverted != null -> CashEntryMode.UNCONVERTED
        payment?.paidDay != null && payment.amount == null && !payment.onlyExpiry -> CashEntryMode.USER_UNKNOWN
        else -> null
    }) }
    var pendingReminder by rememberSaveable(id) { mutableStateOf((payment?.cashIssue as? CashIssue.Pending)?.reminderDay) }
    var amount by rememberSaveable(id) { mutableStateOf(payment?.amount?.amount ?: unconverted?.amount.orEmpty()) }
    var currency by rememberSaveable(id) { mutableStateOf(payment?.amount?.currency ?: unconverted?.currency ?: suggestion?.currency?.value ?: state.fx.baseCurrency) }
    var base by rememberSaveable(id) { mutableStateOf(payment?.amount?.let(state.fx::inputBase).orEmpty()) }
    val previousCredit = originalChange?.merchantCredit
    var compensationMethod by rememberSaveable(id) { mutableStateOf(originalChange?.compensationMethod) }
    var compensatedDays by rememberSaveable(id) { mutableStateOf(originalChange?.compensatedDays?.toString().orEmpty()) }
    var resetRenewalAnchor by rememberSaveable(id) { mutableStateOf(originalChange?.resetRenewalAnchor ?: false) }
    var onlyCompensatedDuration by rememberSaveable(id) { mutableStateOf(originalChange?.compensationMethod == UpgradeCompensationMethod.DAYS &&
        payment?.let { row -> row.endDay?.let { it - row.startDay } } == originalChange?.compensatedDays?.toLong() &&
        payment?.amount?.amount?.toBigDecimal()?.signum() != 1) }
    var credit by rememberSaveable(id) { mutableStateOf(previousCredit?.amount.orEmpty()) }
    var creditCurrency by rememberSaveable(id) { mutableStateOf(previousCredit?.currency ?: currency) }
    var creditBase by rememberSaveable(id) { mutableStateOf(previousCredit?.let(state.fx::inputBase).orEmpty()) }
    val previousReference = originalChange?.referencePrice
    var referencePrice by rememberSaveable(id) { mutableStateOf(previousReference?.amount.orEmpty()) }
    var referenceCurrency by rememberSaveable(id) { mutableStateOf(previousReference?.currency ?: currency) }
    var referenceBase by rememberSaveable(id) { mutableStateOf(previousReference?.let(state.fx::inputBase).orEmpty()) }
    var invoice by rememberSaveable(id) { mutableStateOf("") }
    var showInvoice by rememberSaveable(id) { mutableStateOf(false) }
    val originalRefund = payment?.refund
    val detailedRefunds = payment?.let { row ->
        val entitlement = LedgerId(row.id)
        val cashIds = compiled?.allocations.orEmpty().filter { it.destination.reference == entitlement }.mapTo(mutableSetOf()) { it.cash }
        compiled?.refunds?.values.orEmpty().filter { it.payment in cashIds && (it.entitlement == null || it.entitlement == entitlement) }
            .let { it.size > 1 || it.any { refund -> refund.purpose != RefundPurpose.PRICE_REDUCTION } }
    } == true
    var more by rememberSaveable(id) { mutableStateOf(false) }
    var refund by rememberSaveable(id) { mutableStateOf(originalRefund?.amount.orEmpty()) }
    var refundDay by rememberSaveable(id) { mutableStateOf(payment?.refundDay ?: today) }
    var refundCurrency by rememberSaveable(id) { mutableStateOf(originalRefund?.currency ?: currency) }
    var refundBase by rememberSaveable(id) { mutableStateOf(originalRefund?.let(state.fx::inputBase).orEmpty()) }
    var source by rememberSaveable(id) { mutableStateOf(payment?.source ?: PaymentSource.MANUAL) }
    var note by rememberLedgerText(id) { payment?.note.orEmpty() }
    var submitted by rememberSaveable(id) { mutableStateOf(false) }
    val errors = rememberFormErrors(id)
    val candidatePlan = if (upgrading || planNameEdited) nextPlan.trim().ifBlank { subscription.name } else ordinaryPlan
    val suggestedTerm = rule?.term?.takeIf { payment == null && !upgrading && !lifetime && termUnit == null }
    val recommendation = if (endOverride == null && !lifetime) {
        suggestedTerm?.endFrom(java.time.LocalDate.ofEpochDay(start))?.toEpochDay() ?: Billing.renewalEnd(subscription,
            (if (upgrading) related else primaryRelated).filterNot { it.id == entryId }, start,
            if (upgrading) selected?.planName else candidatePlan, termUnit?.let { ServiceTerm(it, termCount) }, upgrading, selected?.paymentId)
    } else null
    val dayCredit = upgrading && compensationMethod == UpgradeCompensationMethod.DAYS
    val creditDays = compensatedDays.toIntOrNull()?.takeIf { it > 0 && it <= java.time.LocalDate.of(9999, 12, 31).toEpochDay() - start }
    val nominalEnd = termUnit?.let { Billing.advance(start, it, termCount) }
    val calculatedEnd = if (dayCredit && creditDays != null && nominalEnd != null) {
        (if (onlyCompensatedDuration) start else nominalEnd) + creditDays
    } else null
    val selectedEnd = if (dayCredit) calculatedEnd ?: endOverride ?: recommendation else endOverride ?: recommendation
    val onlyExpiry = !lifetime && !upgrading && amount.isBlank() && cashMode == null && termUnit == null &&
        (payment?.onlyExpiry == true && startOverride == payment.startDay || (payment == null && startOverride == null && previousEnd == null && recommendation == null && renewalDay == null))
    val endError = if (lifetime) "权益结束日须在开始日当天或之后".takeIf { selectedEnd != null && selectedEnd < start }
        else serviceEndError(start, selectedEnd, onlyExpiry, payment?.endDay)
    val sourceError = when {
        !upgrading -> null
        sources.isEmpty() -> "升级日没有可折算的权益，请核对服务开始日期"
        selected == null -> "请选择商户收回的旧权益"
        additionalSources.size != additionalSourceKeys.size -> "部分旧权益无法在该日期折算，请重新选择"
        previousPlan.isBlank() -> "请填写原套餐名称"
        else -> null
    }
    val planError = "请输入新套餐名称".takeIf { upgrading && nextPlan.isBlank() }
    fun actualCash() = ordinaryCashDraft(state, cashMode, paymentDate, amount, currency, base, pendingReminder, payment?.amount)
    val moneyError = if (linkedBundle) null else inputError { actualCash() }
    val compensationError = when {
        !upgrading -> null
        compensationMethod == null -> "请选择折算补偿方式"
        dayCredit && lifetime -> "终身权益不能使用有限时长补偿"
        dayCredit && creditDays == null -> "折算天数须为正整数"
        dayCredit && termUnit == null -> "请选择新套餐的标准计费周期"
        dayCredit && calculatedEnd != null && calculatedEnd > java.time.LocalDate.of(9999, 12, 31).toEpochDay() -> "折算后的到期日期超出支持范围"
        dayCredit && onlyCompensatedDuration && amount.isNotBlank() && amount.toBigDecimalOrNull()?.signum() != 0 -> "仅领取折算时长时实付金额须为零"
        dayCredit && onlyCompensatedDuration && refund.isNotBlank() -> "仅领取折算时长时没有现金付款可退款"
        else -> null
    }
    val creditError = when {
        !upgrading -> null
        compensationMethod == UpgradeCompensationMethod.MONEY && credit.isBlank() -> "请填写商户抵扣金额"
        compensationMethod in setOf(UpgradeCompensationMethod.MONEY, UpgradeCompensationMethod.DAYS) && credit.isNotBlank() ->
            inputError { state.money(credit, creditCurrency, creditBase, previousCredit) }
        else -> null
    }
    val manualTransfers = upgrading && specifyTransfers && sourceIds.size > 1 && compensationMethod in setOf(UpgradeCompensationMethod.MONEY, UpgradeCompensationMethod.DAYS)
    val transferError = if (manualTransfers) inputError { sourceTransfers() } else null
    val referenceError = if (dayCredit && referencePrice.isNotBlank()) inputError { state.money(referencePrice, referenceCurrency, referenceBase, previousReference) } else null
    val refundDateError = "退款日期须在付款日期当天或之后".takeIf { refund.isNotBlank() && refundDay < paymentDate }
    var confirmedFxDifference by rememberSaveable(id, amount, currency, base, refund, refundCurrency, refundBase) { mutableStateOf(false) }
    var fxDifference: String? = null
    var lowerRefundConversion = false
    var confirmedExcess: String? = null
    val refundError = if (detailedRefunds || refund.isBlank() || moneyError != null) null else inputError {
        val entered = state.money(refund, refundCurrency, refundBase, originalRefund)
        val principal = if (linkedBundle) payment?.amount else actualCash()?.booked
        if (entered == originalRefund && principal == payment?.amount) confirmedExcess = payment?.confirmedRefundExcess
        else {
            val difference = Billing.refundExcess(principal, entered)
            lowerRefundConversion = difference?.toBigDecimal()?.signum() == -1
            fxDifference = difference?.let { displayAmount(state.fx.display(it.toBigDecimal().abs()), state.fx.baseCurrency) }
            confirmedExcess = difference.takeIf { confirmedFxDifference }
            Billing.requireRefundPrincipal(principal, entered, confirmedExcess)
        }
    }
    fun makeRow(): Payment {
        val refunded = if (detailedRefunds) originalRefund else refund.takeIf(String::isNotBlank)?.let { state.money(it, refundCurrency, refundBase, originalRefund) }
        if (detailedRefunds) confirmedExcess = payment?.confirmedRefundExcess
        val savedPlan = when {
            upgrading -> nextPlan.trim()
            payment == null -> nextPlan.trim().ifBlank { ordinaryPlan }.takeUnless { it == subscription.name }
            planNameEdited -> nextPlan.trim().ifBlank { null }
            else -> payment.planName
        }
        val recordedRefundDay = if (detailedRefunds) payment?.refundDay else refundDay.takeIf { refunded != null }
        if (payment != null && linkedBundle) return payment.copy(planName = savedPlan, refund = refunded,
            endDay = if (lifetime) selectedEnd else payment.endDay, refundDay = recordedRefundDay,
            note = note.trim(), confirmedRefundExcess = confirmedExcess)
        val change = if (upgrading) {
            val method = requireNotNull(compensationMethod)
            PlanUpgrade(requireNotNull(selected).paymentId, previousPlan.trim(),
                credit.takeIf { it.isNotBlank() && method in setOf(UpgradeCompensationMethod.MONEY, UpgradeCompensationMethod.DAYS) }?.let {
                    state.money(it, creditCurrency, creditBase, previousCredit)
                }, method, creditDays.takeIf { dayCredit }, referencePrice.takeIf { dayCredit && it.isNotBlank() }?.let {
                    state.money(it, referenceCurrency, referenceBase, previousReference)
                }, dayCredit && resetRenewalAnchor, additionalSources, if (manualTransfers) sourceTransfers() else emptyMap())
        } else null
        val cash = if (onlyExpiry || dayCredit && onlyCompensatedDuration && amount.isBlank()) null else actualCash()
        return Payment(entryId, subscription.id, cash?.paidDay, start, selectedEnd,
            cash?.booked,
            refund = refunded, source = source, note = note.trim(), confirmedRefundExcess = confirmedExcess,
            upgrade = change, planName = savedPlan,
            onlyExpiry = onlyExpiry, term = termUnit?.takeUnless { lifetime }?.let { ServiceTerm(it, termCount) }
                ?: suggestedTerm?.let { ServiceTerm(it.unit.screenUnit(), it.count) },
            lifetime = lifetime, refundDay = recordedRefundDay, cashIssue = cash?.cashIssue())
    }
    GuardFormBack(id, actions.busy, back, amount, currency, base, refund, refundCurrency, refundBase, source, note,
        paidDay, startOverride, endOverride, termUnit, termCount, upgradeRequested, sourceKey, previousPlanOverride, nextPlan,
        credit, creditCurrency, creditBase, invoice, lifetime, refundDay, compensationMethod, compensatedDays, referencePrice, referenceCurrency,
        referenceBase, resetRenewalAnchor, onlyCompensatedDuration, additionalSourceKeys, cashMode, pendingReminder, specifyTransfers, transferInputs)
    val review = actions.formReviews[entryId]
    var awaitingReview by rememberSaveable(id) { mutableStateOf(false) }
    LaunchedEffect(awaitingReview, review) {
        if (awaitingReview && review == null) { awaitingReview = false; actions.tell("请重新预览服务变更") }
    }
    val operation = when {
        payment != null -> "编辑服务记录"
        lifetime -> "终身买断"
        upgrading -> "折算升级"
        else -> "登记服务"
    }
    val operationDescription = "$operation · ${subscription.name}"
    suspend fun prepare(preview: PlanChangePreview): PreparedScreenChange? =
        actions.store.prepareScreen(operationDescription, validate = { current ->
            require(renewalDay == null || current.matchesReminder(subscription.id, renewalDay, renewalProof)) {
                "这期提醒已更新，请从订阅详情重新登记"
            }
        }, transform = preview::applyTo)
    val liveRow = if (upgrading && currentDraft && sourceError == null && planError == null && endError == null &&
        moneyError == null && refundError == null && refundDateError == null && compensationError == null && referenceError == null && creditError == null && transferError == null) makeRow() else null
    var livePrepared by remember(state, compiled, liveRow) { mutableStateOf<PreparedScreenChange?>(null) }
    var liveError by remember(state, compiled, liveRow) { mutableStateOf<String?>(null) }
    LaunchedEffect(state, compiled, liveRow) {
        if (liveRow != null && liveRow != payment) {
            delay(180)
            liveError = try {
                inputError {
                    val draft = withContext(Dispatchers.Default) {
                        state.previewPlanChange(subscription.id, liveRow.id) { it.savePayment(liveRow, payment, planNameEdited) }
                    }
                    livePrepared = prepare(draft)
                }
            } catch (error: StalePreviewException) {
                error.message
            } catch (error: IOException) {
                error.message ?: "无法读取账本"
            }
        }
    }
    ScrollPage {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SubscriptionAvatar(subscription)
            Section(subscription.name)
        }
        if (payment != null && !upgrading) TextField("套餐名称（可留空）", nextPlan, { nextPlan = it })
        if (linkedBundle) {
            FormGroup {
                payment?.amount?.let { DetailLine("联合会员分摊", moneyText(it)) }
                DetailLine("服务区间", servicePeriodText(start, selectedEnd))
                if (lifetime) LifetimeEndField(selectedEnd, endError.takeIf { submitted }, errors.field("end")) { endOverride = it }
            }
        } else {
            if (payment == null && (related.isNotEmpty() || subscription.expiryDay != null)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!lifetime) FilterChip(upgradeRequested, onClick = { upgradeRequested = !upgradeRequested }, label = { Text("折算升级") })
                    FilterChip(lifetime, onClick = {
                        lifetime = !lifetime
                        endOverride = null
                        termUnit = null
                        if (lifetime && nextPlan.isBlank()) nextPlan = "终身权益"
                        if (!lifetime && nextPlan == "终身权益") nextPlan = ""
                    }, label = { Text("终身买断") })
                }
            }
            if (upgrading) {
                FormGroup {
                    if (sources.size > 1) SelectField("折算哪一笔权益", selected, sources,
                        { option -> option?.let { "${it.planName} · ${dateText(it.startDay)} 至 ${dateText(it.endDay)}" } ?: "选择旧权益" }) {
                        sourceKey = it?.paymentId.orEmpty()
                        additionalSourceKeys = ArrayList(additionalSourceKeys.filterNot { key -> key == it?.paymentId })
                        previousPlanOverride = null
                    }
                    if (selected != null && previousPlan.isNotBlank()) DetailLine("原套餐", previousPlan)
                    if (selected != null && additionalOptions.isNotEmpty()) {
                        Text("同时交回的其他权益", style = MaterialTheme.typography.labelLarge)
                        for (option in additionalOptions) {
                            val key = requireNotNull(option.paymentId)
                            FilterChip(key in additionalSourceKeys, onClick = {
                                additionalSourceKeys = ArrayList(if (key in additionalSourceKeys) additionalSourceKeys - key else additionalSourceKeys + key)
                            }, label = { Text("${option.planName} · ${dateText(option.startDay)} 至 ${dateText(option.endDay)}") })
                        }
                    }
                    if (additionalSources.size != additionalSourceKeys.size) {
                        TextButton(onClick = { additionalSourceKeys = ArrayList(additionalSources) }) { Text("移除不可用权益") }
                    }
                    if (submitted && sourceError != null) Column(errors.field("upgradeSource")) { SubscriptionFieldError(sourceError) }
                    TextField("新套餐名称", nextPlan, { nextPlan = it }, error = planError.takeIf { submitted }, modifier = errors.field("plan"))
                }
            }
            FormGroup {
                MoneyFields("本次实付（可留空）", amount, { amount = it; base = ""; cashMode = null; pendingReminder = null }, currency, {
                    currency = it; base = ""
                    if (cashMode == CashEntryMode.UNCONVERTED) cashMode = null
                    if (refund.isBlank()) refundCurrency = it
                    if (credit.isBlank()) creditCurrency = it
                }, base, { base = it }, error = moneyError.takeIf { submitted }, modifier = errors.field("money"), compactCurrency = true,
                    showConversion = cashMode != CashEntryMode.UNCONVERTED)
                if (!onlyCompensatedDuration) CashIssueOptions(amount, currency, cashMode, pendingReminder,
                    { cashMode = it; if (it != CashEntryMode.PENDING) pendingReminder = null }, { pendingReminder = it })
                if (payment == null && amount.isBlank() && suggestion != null) {
                    FilterChip(false, onClick = {
                        amount = suggestion.value.value; currency = suggestion.currency.value
                        base = ""; cashMode = null; pendingReminder = null
                        if (refund.isBlank()) refundCurrency = currency
                    }, label = { Text("采用 ${displayAmount(suggestion.value.number, suggestion.currency.value)}") })
                }
                if (lifetime) LifetimeEndField(selectedEnd, endError.takeIf { submitted }, errors.field("end")) { endOverride = it }
                else ServiceEndField(selectedEnd, termUnit, endError.takeIf { submitted }, errors.field("end"),
                    chooseDate = { endOverride = it; termUnit = null; termCount = 1 },
                    chooseUnit = { termUnit = it; termCount = 1; endOverride = null })
                DateField(if (lifetime) "权益开始日期" else "服务开始日期", start.takeUnless { onlyExpiry }) { startOverride = it }
                if (!lifetime && !upgrading && payment == null && previousEnd != null && previousEnd < paymentDate) {
                    FilterChip(selected = start == previousEnd, onClick = { startOverride = if (start == previousEnd) null else previousEnd },
                        label = { Text("接上期 · ${dateText(previousEnd)}") })
                }
            }
            if (upgrading) FormGroup {
                Column(errors.field("compensation"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectField<UpgradeCompensationMethod?>("折算补偿方式", compensationMethod,
                        UpgradeCompensationMethod.entries.filter { !lifetime || it != UpgradeCompensationMethod.DAYS },
                        { it?.let(::compensationMethodText) ?: "请选择" }) { compensationMethod = it }
                    if (submitted && compensationError != null) SubscriptionFieldError(compensationError)
                }
                if (dayCredit) {
                    TextField("折算天数", compensatedDays, { compensatedDays = it }, KeyboardType.Number)
                    MoneyFields("新套餐标准周期价（可留空）", referencePrice, { referencePrice = it; referenceBase = "" }, referenceCurrency,
                        { referenceCurrency = it; referenceBase = "" }, referenceBase, { referenceBase = it },
                        currencyLabel = "标准价币种", error = referenceError.takeIf { submitted }, modifier = errors.field("referencePrice"), compactCurrency = true)
                    FilterChip(onlyCompensatedDuration, onClick = { onlyCompensatedDuration = !onlyCompensatedDuration }, label = { Text("仅领取折算时长") })
                    SelectField("续费日期规则", resetRenewalAnchor, listOf(false, true),
                        { if (it) "按延长后到期日" else "保持原计费周期" }) { resetRenewalAnchor = it }
                    calculatedEnd?.let { DetailLine("折算后到期日", dateText(it)) }
                }
                if (compensationMethod == UpgradeCompensationMethod.MONEY || dayCredit) MoneyFields(
                    if (dayCredit) "商户确认的折算金额（可留空）" else "商户抵扣金额", credit, { credit = it; creditBase = "" }, creditCurrency,
                    { creditCurrency = it; creditBase = "" }, creditBase, { creditBase = it },
                    currencyLabel = "抵扣币种", error = creditError.takeIf { submitted }, modifier = errors.field("credit"), compactCurrency = true)
                if (sourceIds.size > 1 && compensationMethod in setOf(UpgradeCompensationMethod.MONEY, UpgradeCompensationMethod.DAYS)) {
                    Column(errors.field("sourceTransfers"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SelectField("旧权益转入分配", specifyTransfers, listOf(false, true),
                            { if (it) "分别指定转入金额" else "按所选权益顺序分配" }) { specifyTransfers = it }
                        for (key in sourceIds) {
                            val item = sources.first { it.paymentId == key }
                            val title = "${item.planName} · ${dateText(item.startDay)}"
                            val remaining = compiled?.let { LedgerQueries(it).remainingCost(LedgerId(key), start) }
                            if (remaining != null) DetailLine(title, "剩余 ${ledgerValueText(remaining, transferCurrency)}")
                            if (specifyTransfers) TextField("$title 转入金额（$transferCurrency）", transferInputs[key].orEmpty(), { value ->
                                transferInputs = HashMap(transferInputs + (key to value))
                            }, KeyboardType.Decimal)
                        }
                        if (submitted && transferError != null) SubscriptionFieldError(transferError)
                    }
                }
                if (compensationMethod == UpgradeCompensationMethod.MONEY && amount.isNotBlank()) {
                    TextButton(onClick = { showInvoice = !showInvoice }) { Text("按成交金额计算抵扣") }
                    if (showInvoice) {
                        TextField("抵扣前成交金额（$currency）", invoice, { invoice = it }, KeyboardType.Decimal)
                        var value: String? = null
                        val invoiceError = if (invoice.isBlank()) null else inputError {
                            val gross = enteredDecimal(invoice, "成交金额")
                            requireCurrencyPrecision(gross, currency)
                            val difference = gross - enteredDecimal(amount, "本次实付")
                            require(difference.signum() >= 0) { "成交金额须大于或等于本次实付" }
                            value = difference.stripTrailingZeros().toPlainString()
                        }
                        if (invoiceError != null) SubscriptionFieldError(invoiceError)
                        value?.let { result ->
                            TextButton(onClick = { credit = result; creditCurrency = currency; creditBase = ""; showInvoice = false }) {
                                Text("采用抵扣 $currency $result")
                            }
                        }
                    }
                }
                if (currentDraft && selected != null && planError == null && sourceError == null && endError == null &&
                    moneyError == null && refundError == null && compensationError == null && referenceError == null && transferError == null &&
                    (creditError == null || compensationMethod == UpgradeCompensationMethod.MONEY && credit.isBlank())) {
                    val row = makeRow()
                    if (compensationMethod == UpgradeCompensationMethod.MONEY && credit.isBlank() && compiled != null) {
                        val queries = LedgerQueries(compiled)
                        val ids = listOfNotNull(selected.paymentId) + additionalSources
                        val remainder = ids.map { queries.remainingCost(LedgerId(it), start) }.totalValue()
                        if (ids.isNotEmpty() && remainder.complete && remainder.known.signum() > 0) {
                            val main = state.fx.baseCurrency
                            val suggested = remainder.known.setScale(currencyFractionDigits(main), RoundingMode.HALF_UP).toPlainString()
                            TextButton(onClick = { credit = suggested; creditCurrency = main; creditBase = "" }) {
                                Text("采用剩余天数估算 ${displayAmount(suggested.toBigDecimal(), main)}")
                            }
                        }
                    }
                    val result = listOfNotNull(
                        "${previousPlan.trim()} 至 ${dateText(start)}",
                        row.upgrade?.merchantCredit?.let { "商户抵扣 ${moneyText(it)}" },
                        row.upgrade?.compensatedDays?.let { "折算 $it 天" },
                        row.amount?.let { "本次实付 ${moneyText(it)}" },
                        if (lifetime) "${nextPlan.trim()} · ${servicePeriodText(start, selectedEnd)}"
                        else "${nextPlan.trim()} 至 ${dateText(requireNotNull(selectedEnd))}",
                    )
                    DetailLine("升级后", result.joinToString("，"))
                    val resultLedger = livePrepared?.preview?.result ?: compiled?.takeIf { liveRow == payment && liveRow != null }
                    resultLedger?.let { ledger ->
                        val target = LedgerId(row.id)
                        val currencyCode = ledger.exchange.display.code.value
                        val change = ledger.upgrades.single { it.target == target }
                        DetailLine("旧权益转入成本", ledgerValueText(ledger.exchange.displayValue(change.transferred), currencyCode))
                        DetailLine("升级未抵扣成本", ledgerValueText(ledger.exchange.displayValue(change.loss), currencyCode))
                        DetailLine("新套餐成本", ledgerValueText(LedgerQueries(ledger).entitlementCost(target), currencyCode))
                    }
                    liveError?.let { SubscriptionFieldError(it) }
                }
            }
        }
        FormDisclosure("更多信息", more) { more = !more }
        if (more) FormGroup {
            if (!linkedBundle) {
                DateField("付款日期", paidDay ?: paymentDate.takeUnless { lifetime && amount.isBlank() }) { paidDay = it }
                if (amount.isNotBlank() || payment != null) SelectField("付款来源", source, individualPaymentSources, ::paymentSourceText) { source = it }
                if (upgrading && selected != null) TextField("原套餐名称", previousPlan, { previousPlanOverride = it })
            }
            if (detailedRefunds) Text("退款已关联多项资金记录，可在资金明细中逐笔更正。", style = MaterialTheme.typography.bodySmall)
            else {
                MoneyFields("退款金额", refund, { refund = it; refundBase = "" }, refundCurrency, { refundCurrency = it; refundBase = "" },
                    refundBase, { refundBase = it }, error = refundError.takeIf { submitted }, currencyLabel = "退款币种",
                    conversionLabel = "退款折算金额（${state.fx.baseCurrency}）", modifier = errors.field("refund"), compactCurrency = true)
                if (refund.isNotBlank()) {
                    DateField("退款日期", refundDay, refundDateError.takeIf { submitted }, errors.field("refundDate")) { refundDay = it }
                }
                fxDifference?.let { difference ->
                    FilterChip(confirmedFxDifference, onClick = { confirmedFxDifference = !confirmedFxDifference },
                        label = { Text("确认退款折算后${if (lowerRefundConversion) "减少" else "多出"} $difference") })
                }
            }
            TextField("备注", note, { note = it }, imeAction = ImeAction.Done)
        }
        BindFormSave {
            submitted = true
            if (renewalDay != null && compiled?.matchesReminder(subscription.id, renewalDay, renewalProof) != true) {
                actions.tell("这期提醒已更新，请从订阅详情重新登记")
                return@BindFormSave
            }
            if (!currentDraft) {
                actions.tell("订阅记录已变更，请重新打开登记")
                return@BindFormSave
            }
            val firstError = when {
                (!linkedBundle || lifetime) && endError != null -> "end"
                sourceError != null -> "upgradeSource"
                planError != null -> "plan"
                moneyError != null -> "money"
                compensationError != null -> "compensation"
                referenceError != null -> "referencePrice"
                creditError != null -> "credit"
                transferError != null -> "sourceTransfers"
                refundError != null -> "refund"
                refundDateError != null -> "refundDate"
                else -> null
            }
            if (firstError != null) {
                if (firstError in setOf("refund", "refundDate") || (firstError == "upgradeSource" && previousPlan.isBlank())) more = true
                errors.reveal(firstError)
                return@BindFormSave
            }
            val row = makeRow()
            var preview: PlanChangePreview? = null
            val message = inputError {
                preview = state.previewPlanChange(subscription.id, row.id) { it.savePayment(row, payment, planNameEdited) }
            }
            if (message != null) actions.tell(message) else actions.run {
                val draft = requireNotNull(preview)
                val shown = livePrepared?.takeIf { row == liveRow }
                val prepared = shown ?: prepare(draft)
                if (prepared == null) { back(); return@run }
                if (draft.requiresReview || prepared.preview.warnings.isNotEmpty() || manualTransfers || (payment?.amount != null && row.amount == null) || (upgrading && shown == null)) {
                    val details = (listOf(prepared.describeEntries(draft.affectedPaymentIds + row.id)) + prepared.preview.warnings.map { it.message })
                        .filter(String::isNotBlank).joinToString("\n")
                    actions.formReviews[entryId] = prepared to details
                    awaitingReview = true
                } else actions.savePreparedWithUndo(prepared, "已保存服务记录", {
                    if (pendingReminder != null) actions.requestReminderPermission()
                    back()
                })
            }
        }
    }
    review?.let { (preview, detail) ->
        ConfirmDialog("核对服务变更", detail, "确认保存", { awaitingReview = false; actions.formReviews.remove(entryId) }) {
            awaitingReview = false
            actions.formReviews.remove(entryId)
            actions.run { actions.savePreparedWithUndo(preview, "已保存服务记录", {
                if (pendingReminder != null) actions.requestReminderPermission()
                back()
            }, warningsConfirmed = true) }
        }
    }
}
