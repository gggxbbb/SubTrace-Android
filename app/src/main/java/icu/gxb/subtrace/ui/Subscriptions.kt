package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Icon
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import icu.gxb.subtrace.R
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.BillingPeriod
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.data.eventlog.effectivePlanPrices
import icu.gxb.subtrace.data.eventlog.eventUnit
import icu.gxb.subtrace.data.eventlog.priceOn
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.RemainingDaily
import icu.gxb.subtrace.data.eventlog.RepositoryState
import icu.gxb.subtrace.data.eventlog.RefundPurpose
import icu.gxb.subtrace.data.eventlog.totalValue
import icu.gxb.subtrace.data.PreparedScreenChange
import icu.gxb.subtrace.data.previewPlanChange
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.ServiceTerm
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.editableServiceDates
import icu.gxb.subtrace.domain.includedInReports
import icu.gxb.subtrace.domain.withStatus
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.PlanPeriods
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.platform.businessToday
import icu.gxb.subtrace.platform.newId
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.domain.savePayment
import icu.gxb.subtrace.domain.saveSubscription
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.availableFieldTemplates
import icu.gxb.subtrace.domain.templateValueErrors
import icu.gxb.subtrace.domain.applyFormCategories
import icu.gxb.subtrace.platform.SubscriptionAvatar
import icu.gxb.subtrace.platform.SubscriptionIconField
import icu.gxb.subtrace.platform.rememberIconDraft
import icu.gxb.subtrace.platform.LinkedAppField
import icu.gxb.subtrace.platform.LinkedAppOpenButton
import icu.gxb.subtrace.platform.ReminderPermission
import icu.gxb.subtrace.platform.RenewalNotificationPermission
import icu.gxb.subtrace.domain.renewalSchedule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
internal fun SubscriptionDetail(
    state: LedgerState,
    id: String,
    today: Long,
    actions: LedgerActions,
    navigate: (Screen) -> Unit,
    back: () -> Unit,
    history: (RecordKind, String) -> Unit,
    closeDetail: (() -> Unit)? = null,
) {
    val subscription = state.subscriptions[id] ?: return EmptyPage("找不到这笔订阅")
    val payments = remember(state.payments, id) { state.payments.values.filter { it.subscriptionId == id }.sortedByDescending(Payment::paidDay) }
    val periods = remember(subscription, payments) { PlanPeriods(subscription, payments) }
    val compiled = (actions.store.repositoryStatus.collectAsStateWithLifecycle().value as? RepositoryState.Ready)?.ledger
        ?: return EmptyPage("账本正在加载")
    val queries = remember(compiled) { LedgerQueries(compiled) }
    val owner = LedgerId(id)
    val active = queries.activeOn(owner, today)
    val expiry = queries.coverageEnd(owner, today)
    val renewal = queries.renewalDate(owner, today)?.let { icu.gxb.subtrace.domain.RenewalSchedule(it, expiry == null) }
    val nextStart = queries.nextServiceStart(owner, today).takeIf { !active && (expiry == null || expiry <= today) }
    val upcomingLifetime = periods.nextLifetime(today)
    val lifetime = periods.latestLifetime(today) ?: upcomingLifetime.takeIf { expiry == null && renewal == null }
    val editableLifetime = lifetime?.takeUnless { it.endDay?.let { end -> end <= today } == true }
    val todayCost = remember(queries, owner, today) { queries.costOn(owner, today) }
    val remaining by produceState<List<RemainingDaily>>(emptyList(), compiled, id, today) {
        value = withContext(Dispatchers.Default) { queries.remainingDailySegments(owner, today) }
    }
    val personal = compiled.cash.values.filter { it.subscription == owner && it.bundle == null }
    val personalIds = personal.mapTo(mutableSetOf()) { it.id }
    val shares = compiled.allocations.filter { allocation -> compiled.cash[allocation.cash]?.bundle != null &&
        compiled.entitlements[allocation.destination.reference]?.subscription == owner }
    val personalRefunds = compiled.refunds.values.filter { refund ->
        refund.purpose != RefundPurpose.MERCHANT_BALANCE && (refund.payment in personalIds || refund.owner == owner) }
    val shareRefunds = compiled.refunds.values.filter { refund -> refund.purpose != RefundPurpose.MERCHANT_BALANCE &&
        shares.any { it.cash == refund.payment && it.destination.reference == refund.entitlement } }
    val currentPlan = Billing.currentPlanDetails(subscription, payments, today)
    val currentPlanId = compiled.entitlements.values.filter { it.subscription == owner && it.activeOn(today) &&
        compiled.plans[it.definition.plan]?.name == currentPlan.name }.maxByOrNull { it.definition.start }?.definition?.plan
        ?: compiled.plans.values.firstOrNull { it.subscription == owner && it.name == currentPlan.name }?.id
    val priceTerm = currentPlan.term?.let { BillingPeriod(it.unit.eventUnit(), it.count) }
        ?: BillingPeriod(subscription.cycleUnit.eventUnit(), subscription.cycleCount)
    val standard = remember(compiled, currentPlanId, priceTerm, today) {
        currentPlanId?.let { compiled.facts.effectivePlanPrices().priceOn(it, priceTerm, today)?.price?.amount }
    }
    val delete = rememberEntryDeletion(state, id, null, actions, "删除订阅", "删除订阅 ${subscription.name}",
        "已删除订阅", "从账本移除「${subscription.name}」及其服务记录。可以从修改历史恢复。", back) { current ->
        require(current.payments.values.none { it.subscriptionId == id && it.bundleId != null }) {
            "请先从关联的联合会员中移除此订阅"
        }
        current.copy(subscriptions = current.subscriptions - id, payments = current.payments.filterValues { it.subscriptionId != id })
    }
    ScrollPage {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SubscriptionAvatar(subscription, size = 64.dp)
            Column(Modifier.weight(1f)) {
                Text(subscription.name, style = MaterialTheme.typography.headlineSmall)
                if (currentPlan.name != subscription.name && currentPlan.name.isNotBlank()) Text(currentPlan.name)
                if (lifetime != null) {
                    Text("终身权益 · ${servicePeriodText(lifetime.startDay, lifetime.endDay)}")
                } else if (nextStart != null) {
                    Text("已预购 · ${dateText(nextStart)} 开始")
                } else if (expiry != null) {
                    Text("${dateText(expiry)} 到期")
                } else if (renewal?.estimated == true && subscription.status == SubscriptionStatus.ACTIVE) {
                    Text("预计续费 · ${dateText(renewal.day)}")
                } else if (subscription.status == SubscriptionStatus.ACTIVE) {
                    Text("待登记到期日")
                }
            }
            if (closeDetail != null) CloseDetailButton(closeDetail)
        }
        if (personal.isNotEmpty() || shares.isNotEmpty()) Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (personal.isNotEmpty()) AmountFigure("已记录实付", ledgerValueText(compiled.exchange.displayValue(
                    personal.map { it.value }.totalValue() - personalRefunds.map { it.value }.totalValue()), state.fx.baseCurrency), large = false)
                if (shares.isNotEmpty()) AmountFigure("联合会员分摊", ledgerValueText(compiled.exchange.displayValue(
                    shares.map { it.amount }.totalValue() - shareRefunds.map { it.value }.totalValue()), state.fx.baseCurrency), large = false)
                todayCost?.let { DetailLine("今日已记录成本", ledgerValueText(it, state.fx.baseCurrency)) }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Button(onClick = { navigate(Screen(Page.EDIT_PAYMENT, editableLifetime?.id.orEmpty(), related = id)) }, shapes = ButtonDefaults.shapes()) {
                Text(if (editableLifetime == null) "记一笔" else "编辑终身权益")
            }
            FilledTonalButton(onClick = { navigate(Screen(Page.EDIT_SUBSCRIPTION, id)) }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.Edit, null)
                Text("编辑", Modifier.padding(start = 8.dp))
            }
            FilledTonalButton(onClick = { history(RecordKind.SUBSCRIPTION, id) }, shapes = ButtonDefaults.shapes()) { Text("修改历史") }
            FilledTonalButton(onClick = { navigate(Screen(Page.ENTITLEMENTS, id)) }, shapes = ButtonDefaults.shapes()) { Text("权益管理") }
            FilledTonalButton(onClick = { navigate(Screen(Page.FUNDS, id)) }, shapes = ButtonDefaults.shapes()) { Text("资金明细") }
            LinkedAppOpenButton(subscription.linkedPackage)
        }
        FormGroup("服务信息") {
            DetailLine("状态", when {
                subscription.status != SubscriptionStatus.ACTIVE -> statusText(subscription.status)
                lifetime?.endDay?.let { it <= today } == true -> "权益已结束"
                lifetime != null && active -> "今日有效"
                lifetime != null -> "等待服务开始"
                nextStart != null -> "等待已购服务开始"
                expiry == null -> "待登记服务区间"
                expiry <= today -> "已到期"
                active -> "今日有效"
                else -> "等待服务开始"
            })
            if (subscription.category.isNotEmpty()) DetailLine("分类", subscription.category)
            subscription.merchant?.let { DetailLine("商户", it) }
            subscription.account?.let { DetailLine("账号标识", it) }
            subscription.url?.let { DetailLine("服务网址", it) }
            if (subscription.note.isNotBlank()) DetailLine("备注", subscription.note)
            if (subscription.aliases.isNotEmpty()) DetailLine("历史订阅名称", subscription.aliases.joinToString("、"))
            if (subscription.mode == TrackingMode.DATE_ONLY) {
                subscription.expiryDay?.takeIf { it != expiry }?.let { DetailLine("手填到期日", dateText(it)) }
            } else if (payments.none { it.onlyExpiry && it.startDay == subscription.startDay }) {
                DetailLine("开始日期", dateText(subscription.startDay))
            }
            currentPlan.term?.let { term ->
                DetailLine("计费周期", cycleFrequency(term.unit, term.count))
            }
            if (standard != null) DetailLine("标准价", when (standard) {
                is RecordedAmount.Known -> displayAmount(standard.value.number, standard.currency.value)
                RecordedAmount.UserUnknown -> "未知"
                RecordedAmount.Pending -> "待确认"
            }) else currentPlan.standardPrice?.let { DetailLine("标准价", moneyText(it)) }
            remaining.filter { it.days > 0 }.forEachIndexed { index, metric ->
                val daily = metric.cost.known.divide(BigDecimal.valueOf(metric.days), 18, RoundingMode.HALF_UP)
                val amount = displayAmount(daily, state.fx.baseCurrency)
                val text = if (metric.cost.complete) "$amount / 天" else "已知 $amount / 天 · ${metric.cost.unknown.size} 项金额未知"
                val label = if (index == 0) "已购权益剩余日均" else "后续已购权益日均"
                DetailLine(label, if (metric.planned) "${dateText(metric.covered.start)} 起 · $text" else text)
                DetailLine("有效服务天数", "${metric.days} 天")
            }
            if (lifetime == null) upcomingLifetime?.let { DetailLine("终身权益生效日", dateText(it.startDay)) }
            if (lifetime == null) DetailLine("到期提醒", subscription.remindDays.takeIf { it.isNotEmpty() }?.joinToString("、") { "${it} 天" } ?: "关闭")
        }
        SubscriptionFieldDetails(state, subscription)
        PlanPriceSettings(compiled, state, subscription, today, actions)
        Section("服务记录")
        SubscriptionPayments(state, subscription, payments, actions) { navigate(Screen(Page.PAYMENT, it)) }
        SettingsGroup("管理") {
            val archived = subscription.status == SubscriptionStatus.ARCHIVED
            val count = if (archived) 3 else 4
            val active = subscription.status == SubscriptionStatus.ACTIVE
            ManagementAction(if (active) "取消订阅" else "恢复订阅", if (active) Icons.Rounded.Close else Icons.Rounded.Refresh,
                0, count, !actions.busy) {
                updateStatus(actions, id, if (active) SubscriptionStatus.CANCELLED else SubscriptionStatus.ACTIVE)
            }
            if (!archived) ManagementAction("归档", ImageVector.vectorResource(R.drawable.ic_archive), 1, count, !actions.busy) {
                updateStatus(actions, id, SubscriptionStatus.ARCHIVED)
            }
            ManagementAction("合并或拆分订阅", Icons.Rounded.Edit, count - 2, count, !actions.busy) { navigate(Screen(Page.TRANSFER_SUBSCRIPTION, id)) }
            ManagementAction("删除", Icons.Rounded.Delete, count - 1, count, !actions.busy, destructive = true, onClick = delete)
        }
        FormGroup("账目统计") {
            ToggleLine("计入报表", subscription.includedInReports, enabled = !actions.busy) { include ->
                actions.updateWithUndo("更改报表范围", if (include) "已计入报表" else "已从报表排除") { current ->
                    val row = requireNotNull(current.subscriptions[id]) { "找不到订阅" }
                    current.copy(subscriptions = current.subscriptions + (id to row.copy(reportIncluded = include)))
                }
            }
            Text("归档会收起订阅并停止提醒。取消状态仅记录在本机，商户端需单独退订。", style = MaterialTheme.typography.bodySmall)
        }
    }
}

internal fun cycleFrequency(unit: CycleUnit, count: Int): String {
    val unitText = when (unit) {
        CycleUnit.DAY, CycleUnit.FIXED_DAYS -> "天"
        CycleUnit.WEEK -> "周"
        CycleUnit.MONTH -> if (count == 1) "月" else "个月"
        CycleUnit.YEAR -> "年"
    }
    return if (count == 1) "每$unitText" else "每 $count $unitText"
}

private fun updateStatus(actions: LedgerActions, id: String, status: SubscriptionStatus) {
    val description = when (status) {
        SubscriptionStatus.ACTIVE -> "恢复订阅"
        SubscriptionStatus.CANCELLED -> "取消订阅"
        SubscriptionStatus.ARCHIVED -> "归档订阅"
    }
    val message = when (status) {
        SubscriptionStatus.ACTIVE -> "已恢复订阅"
        SubscriptionStatus.CANCELLED -> "已取消订阅"
        SubscriptionStatus.ARCHIVED -> "已归档订阅"
    }
    actions.updateWithUndo(description, message) { state ->
        val row = requireNotNull(state.subscriptions[id]) { "找不到订阅" }
        state.copy(subscriptions = state.subscriptions + (id to row.withStatus(status)))
    }
}

@Composable
internal fun SubscriptionForm(state: LedgerState, id: String, actions: LedgerActions, back: () -> Unit, permission: ReminderPermission) {
    val existing = state.subscriptions[id]
    if (id.isNotEmpty() && existing == null) return EmptyPage("找不到这笔订阅")
    val subscriptionId = rememberSaveable(id) { existing?.id ?: newId() }
    val currentDraft = unchangedEntryDraft(state, subscriptionId)
    val entryId = rememberSaveable(id) { newId() }
    val today = state.businessToday()
    val legacyDate = existing?.mode == TrackingMode.DATE_ONLY
    val periods = remember(existing, state.payments) { existing?.let { PlanPeriods(it, state.payments.values) } }
    val editingDay = rememberSaveable(id) { today }
    val planRow = periods?.currentPayment(editingDay) ?: periods?.rows?.takeUnless { legacyDate }
        ?.filter { it.startDay > editingDay }?.minWithOrNull(compareBy(Payment::startDay, Payment::id))
    val legacyEntry = legacyDate && planRow == null
    val entryForm = existing == null || legacyEntry
    val originalPlan = when {
        planRow != null -> requireNotNull(periods).explicitName(planRow)
        legacyEntry -> periods?.currentPlan(editingDay)?.name?.takeUnless { it == existing?.name }
        else -> null
    }.orEmpty()
    var name by rememberLedgerText(id) { existing?.name.orEmpty() }
    var category by rememberLedgerText(id) { existing?.category.orEmpty() }
    var merchant by rememberLedgerText(id) { existing?.merchant.orEmpty() }
    var account by rememberLedgerText(id) { existing?.account.orEmpty() }
    var url by rememberLedgerText(id) { existing?.url.orEmpty() }
    var note by rememberLedgerText(id) { existing?.note.orEmpty() }
    val templates = remember(state.fieldTemplates) { state.availableFieldTemplates() }
    var templateId by rememberSaveable(id) { mutableStateOf(existing?.templateId) }
    var fieldValues by rememberSubscriptionFieldValues(id, templates, existing)
    val enteredFields = existing?.fieldValues.orEmpty().toMutableMap().apply {
        templateId?.let { selected ->
            val values = fieldValues[selected].orEmpty().mapValues { (_, value) -> value.trim() }.filterValues(String::isNotEmpty)
            if (values.isEmpty()) remove(selected) else put(selected, values)
        }
    }
    val templateDraft = (existing ?: Subscription(subscriptionId, name, startDay = today)).copy(
        templateId = templateId, fieldValues = enteredFields,
    )
    val templateErrors = state.templateValueErrors(templateDraft, existing)
    val categories = remember(state.categories) { state.categories.values.map(SubscriptionCategory::name).sorted() }
    var more by rememberSaveable(id) { mutableStateOf(false) }
    var remindersExpanded by rememberSaveable(id) { mutableStateOf(false) }
    var linkedPackage by rememberSaveable(id) { mutableStateOf(existing?.linkedPackage) }
    var chosenIcon by rememberIconDraft(id, existing?.icon)
    var reminderDays by rememberSaveable(id) { mutableStateOf(existing?.remindDays?.joinToString(",") ?: "7,3,0") }
    var lifetime by rememberSaveable(id) { mutableStateOf(false) }
    val currentLifetime = periods?.latestLifetime(today)
    var standard by rememberSaveable(id) { mutableStateOf(existing?.standardPrice?.amount.orEmpty()) }
    var standardCurrency by rememberSaveable(id) { mutableStateOf(existing?.standardPrice?.currency ?: state.fx.baseCurrency) }
    var standardBase by rememberSaveable(id) { mutableStateOf(existing?.standardPrice?.let(state.fx::inputBase).orEmpty()) }
    var paidDay by rememberSaveable(id) { mutableStateOf(today) }
    var startOverride by rememberSaveable(id) { mutableStateOf<Long?>(null) }
    val start = startOverride ?: paidDay
    var endOverride by rememberSaveable(id) { mutableStateOf(existing?.expiryDay) }
    var termUnit by rememberSaveable(id) { mutableStateOf<CycleUnit?>(null) }
    val end = if (lifetime) null else endOverride ?: termUnit?.let { Billing.advance(start, it, 1) }
    var amount by rememberSaveable(id) { mutableStateOf("") }
    var currency by rememberSaveable(id) { mutableStateOf(state.fx.baseCurrency) }
    var base by rememberSaveable(id) { mutableStateOf("") }
    var cashMode by rememberSaveable(id) { mutableStateOf<CashEntryMode?>(null) }
    var pendingReminder by rememberSaveable(id) { mutableStateOf<Long?>(null) }
    var firstSource by rememberSaveable(id) { mutableStateOf(PaymentSource.MANUAL) }
    var plan by rememberLedgerText(id) { originalPlan }
    val editedPlan = plan.trim()
    val planChanged = editedPlan != originalPlan
    val requiredPlan = planRow?.upgrade != null
    val planError = "请输入套餐名称".takeIf { requiredPlan && editedPlan.isEmpty() }
    val onlyExpiry = !lifetime && startOverride == null && termUnit == null && amount.isBlank() && cashMode == null
    val nameError = "请输入订阅名称".takeIf { name.isBlank() }
    val endError = if (entryForm && !lifetime) serviceEndError(start, end, onlyExpiry, existing?.expiryDay) else null
    fun actualCash() = ordinaryCashDraft(state, cashMode, paidDay, amount, currency, base, pendingReminder)
    val moneyError = inputError { actualCash() }
    val standardError = if (standard.isBlank()) null else inputError { state.money(standard, standardCurrency, standardBase, existing?.standardPrice) }
    val reminderError = inputError { parseReminders(reminderDays) }
    var submitted by rememberSaveable(id) { mutableStateOf(false) }
    val errors = rememberFormErrors(id)
    GuardFormBack(id, actions.busy, back, name, category, linkedPackage, chosenIcon, standard, standardCurrency, standardBase,
        reminderDays, paidDay, startOverride, endOverride, termUnit, amount, currency, base, firstSource, plan, templateId, fieldValues, lifetime,
        cashMode, pendingReminder, merchant, account, url, note)
    val confirmation = actions.formReviews[entryId]
    var awaitingReview by rememberSaveable(id) { mutableStateOf(false) }
    LaunchedEffect(awaitingReview, confirmation) {
        if (awaitingReview && confirmation == null) { awaitingReview = false; actions.tell("请重新预览订阅变更") }
    }
    suspend fun commit(prepared: PreparedScreenChange, confirmed: Boolean = false) {
        val ledger = prepared.preview.result
        val owner = LedgerId(subscriptionId)
        val saved = ledger.subscriptions.getValue(owner)
        actions.savePrepared(prepared, confirmed) {
            if (pendingReminder != null || !saved.archived && saved.profile.remindDays.isNotEmpty() && LedgerQueries(ledger).renewalDate(owner, today) != null) {
                actions.requestReminderPermission()
            }
            back()
        }
    }
    ScrollPage {
        FormGroup {
            TextField("订阅名称", name, { name = it }, error = nameError.takeIf { submitted }, modifier = errors.field("name"))
            if (existing != null && (planRow != null || legacyEntry)) {
                TextField(if (requiredPlan) "套餐名称" else "套餐名称（可留空）", plan, { plan = it },
                    error = planError.takeIf { submitted }, modifier = errors.field("plan"))
            }
            if (entryForm) {
                if (existing == null) FilterChip(lifetime, { lifetime = !lifetime }, label = { Text("终身订阅") })
                if (lifetime) DateField("权益开始日期", start) { startOverride = it }
                else ServiceEndField(end, termUnit, endError.takeIf { submitted }, errors.field("end"),
                    chooseDate = { endOverride = it; termUnit = null }, chooseUnit = { termUnit = it; endOverride = null })
                MoneyFields("本次实付（可留空）", amount, { amount = it; base = ""; cashMode = null; pendingReminder = null },
                    currency, { currency = it; base = ""; if (cashMode == CashEntryMode.UNCONVERTED) cashMode = null },
                    base, { base = it }, error = moneyError.takeIf { submitted }, modifier = errors.field("money"), compactCurrency = true,
                    showConversion = cashMode != CashEntryMode.UNCONVERTED)
                CashIssueOptions(amount, currency, cashMode, pendingReminder,
                    { cashMode = it; if (it != CashEntryMode.PENDING) pendingReminder = null }, { pendingReminder = it })
            }
        }
        SubscriptionTemplateFields(templates, templateId, fieldValues[templateId].orEmpty(),
            templateErrors.takeIf { submitted }.orEmpty(), errors.field("template"), choose = { templateId = it }) { fieldId, value ->
            val selected = requireNotNull(templateId)
            fieldValues = fieldValues + (selected to (fieldValues[selected].orEmpty() + (fieldId to value)))
        }
        FormDisclosure("更多信息", more) { more = !more }
        if (more) FormGroup {
            if (entryForm) {
                if (!lifetime) DateField("服务开始日期", startOverride ?: start.takeUnless { onlyExpiry }) { startOverride = it }
                if (amount.isNotBlank() || cashMode != null) {
                    DateField("付款日期", paidDay) { paidDay = it }
                    SelectField("付款来源", firstSource, individualPaymentSources, ::paymentSourceText) { firstSource = it }
                }
            }
            if (existing == null) TextField("套餐名称（可留空）", plan, { plan = it })
            LinkedAppField(linkedPackage, { linkedPackage = it }, onLabelSelected = { if (name.isBlank()) name = it })
            SubscriptionIconField(name, linkedPackage, chosenIcon) { chosenIcon = it }
            SubscriptionCategoryField(category, categories) { category = it }
            TextField("商户（可留空）", merchant, { merchant = it })
            TextField("账号标识（可留空）", account, { account = it })
            TextField("服务网址（可留空）", url, { url = it })
            TextField("备注（可留空）", note, { note = it })
            MoneyFields("标准价（可留空）", standard, { standard = it; standardBase = "" }, standardCurrency,
                { standardCurrency = it; standardBase = "" }, standardBase, { standardBase = it },
                error = standardError.takeIf { submitted }, modifier = errors.field("standard"))
        }
        if (!lifetime && currentLifetime == null) FormDisclosure("到期提醒", remindersExpanded) { remindersExpanded = !remindersExpanded }
        if (remindersExpanded && !lifetime && currentLifetime == null) FormGroup {
            val tokens = reminderTokens(reminderDays)
            val selectedDays = tokens.mapNotNull(String::toIntOrNull).toSet()
            if (selectedDays.any { it >= 0 } && !permission.enabled) RenewalNotificationPermission(permission)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (day in listOf(0, 1, 3, 7, 14, 30)) {
                    FilterChip(day in selectedDays, onClick = {
                        val chosen = if (day in selectedDays) selectedDays - day else selectedDays + day
                        val invalid = tokens.filter { it.toIntOrNull()?.let { value -> value >= 0 } != true }
                        reminderDays = (chosen.filter { it >= 0 }.sortedDescending().map(Int::toString) + invalid).joinToString(",")
                    }, label = { Text(if (day == 0) "当天" else "提前 $day 天") })
                }
            }
            TextField("自定义提醒天数", reminderDays, { reminderDays = it }, error = reminderError.takeIf { submitted },
                modifier = errors.field("reminders"), imeAction = ImeAction.Done)
            Text("用逗号分隔，0 表示当天。", style = MaterialTheme.typography.bodySmall)
        }
        BindFormSave {
            submitted = true
            if (!currentDraft) {
                actions.tell("订阅记录已变更，请重新打开编辑")
                return@BindFormSave
            }
            val firstError = when {
                nameError != null -> "name"
                planError != null -> "plan"
                endError != null -> "end"
                moneyError != null -> "money"
                templateErrors.isNotEmpty() -> "template"
                standardError != null -> "standard"
                reminderError != null -> "reminders"
                else -> null
            }
            if (firstError != null) {
                if (firstError == "standard") more = true
                if (firstError == "reminders") remindersExpanded = true
                if (firstError == "end" && end != null && end <= start && !onlyExpiry) more = true
                errors.reveal(firstError)
                return@BindFormSave
            }
            val materialize = legacyEntry && (!onlyExpiry || planChanged)
            val categoryName = if (category in categories) category else category.trim()
            val choice = categoryName.takeIf(String::isNotBlank)?.let { selected ->
                state.categories.values.firstOrNull { it.name == selected } ?: SubscriptionCategory(newId(), selected)
            }
            val updated = (existing ?: Subscription(subscriptionId, name.trim(), startDay = start, mode = TrackingMode.MANUAL)).copy(
                name = name.trim(), category = categoryName, categoryId = choice?.id,
                merchant = merchant.trim().ifBlank { null }, account = account.trim().ifBlank { null },
                url = url.trim().ifBlank { null }, note = note.trim(),
                templateId = templateId, fieldValues = enteredFields,
                standardPrice = standard.takeIf(String::isNotBlank)?.let { state.money(it, standardCurrency, standardBase, existing?.standardPrice) },
                remindDays = parseReminders(reminderDays), linkedPackage = linkedPackage, icon = chosenIcon,
                mode = if (materialize) TrackingMode.MANUAL else existing?.mode ?: TrackingMode.MANUAL,
                expiryDay = if (legacyDate && !materialize) end else null,
            )
            val entryStart = if (materialize && onlyExpiry) requireNotNull(existing).startDay else start
            val cash = actualCash()
            val entry = if (existing == null || materialize) Payment(entryId, subscriptionId,
                cash?.paidDay, entryStart, end, cash?.booked, source = firstSource,
                onlyExpiry = onlyExpiry, term = termUnit?.takeUnless { lifetime }?.let { ServiceTerm(it) },
                planName = editedPlan.ifBlank { null }, lifetime = lifetime, cashIssue = cash?.cashIssue()) else null
            actions.run {
                val preview = state.previewPlanChange(subscriptionId) { current ->
                    val saved = current.applyFormCategories(state, listOfNotNull(choice))
                        .saveSubscription(updated, existing, entry.takeIf { existing == null })
                    if (planRow != null && planChanged) {
                        val row = saved.payments.getValue(planRow.id)
                        saved.savePayment(row.copy(planName = editedPlan.ifBlank { null }), row, planNameEdited = true)
                    } else if (materialize && entry != null) {
                        val migrated = saved.payments.mapValues { (_, row) ->
                            val upgrade = row.upgrade
                            if (row.subscriptionId == subscriptionId && upgrade != null && upgrade.sourcePaymentId == null) {
                                row.copy(upgrade = upgrade.copy(sourcePaymentId = entry.id,
                                    previousPlan = if (planChanged) editedPlan.ifBlank { updated.name } else upgrade.previousPlan))
                            } else row
                        }
                        saved.copy(payments = migrated + (entry.id to entry))
                    } else saved
                }
                val description = if (existing == null) "新建订阅 ${name.trim()}" else "编辑订阅 ${name.trim()}"
                val prepared = actions.store.prepareScreen(description, transform = preview::applyTo)
                if (prepared == null) { back(); return@run }
                val message = buildList {
                    if (preview.requiresReview) add(prepared.describeEntries(preview.affectedPaymentIds))
                    addAll(prepared.preview.warnings.map { it.message })
                }.filter(String::isNotBlank).joinToString("\n")
                if (message.isBlank()) commit(prepared) else {
                    actions.formReviews[entryId] = prepared to message
                    awaitingReview = true
                }
            }
        }
    }
    confirmation?.let { (preview, detail) ->
        ConfirmDialog("核对服务变更", detail, "确认保存", { awaitingReview = false; actions.formReviews.remove(entryId) }) {
            awaitingReview = false
            actions.formReviews.remove(entryId)
            actions.run { commit(preview, true) }
        }
    }
}

@Composable
private fun ToggleLine(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

internal val individualPaymentSources = listOf(PaymentSource.MANUAL, PaymentSource.AUTO, PaymentSource.PROMO)

private fun reminderTokens(text: String): List<String> =
    if (text.isBlank()) emptyList() else text.split(',', '，').map(String::trim)

private fun parseReminders(text: String): List<Int> =
    reminderTokens(text).map {
        requireNotNull(it.toIntOrNull()?.takeIf { value -> value >= 0 }) { "提醒天数须为大于或等于 0 的整数" }
    }.distinct().sortedDescending()

private fun statusText(status: SubscriptionStatus): String = when (status) {
    SubscriptionStatus.ACTIVE -> "进行中"
    SubscriptionStatus.CANCELLED -> "已取消"
    SubscriptionStatus.ARCHIVED -> "已归档"
}

internal fun paymentSourceText(source: PaymentSource): String = when (source) {
    PaymentSource.AUTO -> "商户扣款"
    PaymentSource.MANUAL -> "手动续费"
    PaymentSource.PROMO -> "活动价"
    PaymentSource.BUNDLE -> "联合会员"
}
