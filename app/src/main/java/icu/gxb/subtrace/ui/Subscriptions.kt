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
import androidx.compose.material3.FilterChip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.RepositoryState
import icu.gxb.subtrace.data.PreparedScreenChange
import icu.gxb.subtrace.data.previewPlanChange
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.CycleUnit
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
import icu.gxb.subtrace.platform.SubscriptionIconField
import icu.gxb.subtrace.platform.rememberIconDraft
import icu.gxb.subtrace.platform.LinkedAppField
import icu.gxb.subtrace.platform.LinkedAppOpenButton
import icu.gxb.subtrace.platform.ReminderPermission
import icu.gxb.subtrace.platform.RenewalNotificationPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
    val compiled = (actions.store.repositoryStatus.collectAsStateWithLifecycle().value as? RepositoryState.Ready)?.ledger
        ?: return EmptyPage("账本正在加载")
    val queries = remember(compiled) { SubscriptionDetailQueries(compiled) }
    val baseCurrency = state.fx.baseCurrency
    val presentation = remember(queries, subscription, payments, today, baseCurrency) {
        queries.prepare(subscription, payments, today, baseCurrency)
    }
    val remaining by produceState<List<SubscriptionDetailLine>>(emptyList(), queries, id, today, baseCurrency) {
        value = withContext(Dispatchers.Default) { queries.remainingDetails(id, today, baseCurrency) }
    }
    val delete = rememberEntryDeletion(state, id, null, actions, "删除订阅", "删除订阅 ${subscription.name}",
        "已删除订阅", "从账本移除「${subscription.name}」及其服务记录。可以从修改历史恢复。", back) { current ->
        require(current.payments.values.none { it.subscriptionId == id && it.bundleId != null }) {
            "请先从关联的联合会员中移除此订阅"
        }
        current.copy(subscriptions = current.subscriptions - id, payments = current.payments.filterValues { it.subscriptionId != id })
    }
    SubscriptionDetailLayout(subscription, presentation.coverage, closeDetail, actions = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { navigate(Screen(Page.EDIT_PAYMENT, presentation.editableLifetimeId.orEmpty(), related = id)) },
                modifier = Modifier.weight(1f),
                shapes = ButtonDefaults.shapes(),
            ) {
                Icon(if (presentation.editableLifetimeId == null) Icons.Rounded.Add else Icons.Rounded.Edit, null)
                Text(if (presentation.editableLifetimeId == null) "记一笔" else "编辑终身权益", Modifier.padding(start = 8.dp))
            }
            IconButton(onClick = { navigate(Screen(Page.EDIT_SUBSCRIPTION, id)) }) { Icon(Icons.Rounded.Edit, "编辑") }
            IconButton(onClick = { history(RecordKind.SUBSCRIPTION, id) }) {
                Icon(ImageVector.vectorResource(R.drawable.ic_history), "修改历史")
            }
        }
    }, overview = {
        if (presentation.paymentSummary.isNotEmpty()) Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                presentation.paymentSummary.forEach { AmountFigure(it.label, it.value, large = false) }
                presentation.todayCost?.let { DetailLine("今日已记录成本", it) }
            }
        }
        SettingsGroup("账本") {
            SettingsAction("资金明细", 0, 2) { navigate(Screen(Page.FUNDS, id)) }
            SettingsAction("权益管理", 1, 2) { navigate(Screen(Page.ENTITLEMENTS, id)) }
        }
        FormGroup("服务信息") {
            presentation.serviceDetails.forEach { DetailLine(it.label, it.value) }
            remaining.forEach { DetailLine(it.label, it.value) }
            presentation.reminderDetails.forEach { DetailLine(it.label, it.value) }
        }
        SubscriptionReminders(compiled, subscription, today, state.reminderPolicy, actions)
        PlanPriceSettings(compiled, state, subscription, today, actions)
    }, records = {
        SubscriptionPayments(state, subscription, payments, actions) { navigate(Screen(Page.PAYMENT, it)) }
    }, profile = {
        if (presentation.profileDetails.isNotEmpty()) {
            FormGroup("订阅信息") {
                presentation.profileDetails.forEach { DetailLine(it.label, it.value) }
            }
        }
        LinkedAppOpenButton(subscription.linkedPackage)
        SubscriptionFieldDetails(state, subscription)
        SettingsGroup("管理") {
            val archived = subscription.status == SubscriptionStatus.ARCHIVED
            val count = if (archived) 4 else 5
            val active = subscription.status == SubscriptionStatus.ACTIVE
            ManagementAction(if (active) "标记已取消" else "恢复订阅", if (active) Icons.Rounded.Close else Icons.Rounded.Refresh,
                0, count, !actions.busy, supporting = if (active) "仅更改本机记录，需另行向商户退订" else null) {
                updateStatus(actions, id, if (active) SubscriptionStatus.CANCELLED else SubscriptionStatus.ACTIVE)
            }
            if (!archived) ManagementAction("归档", ImageVector.vectorResource(R.drawable.ic_archive), 1, count, !actions.busy,
                supporting = "收起订阅并停止提醒") {
                updateStatus(actions, id, SubscriptionStatus.ARCHIVED)
            }
            ManagementAction("存为服务模板", ImageVector.vectorResource(R.drawable.ic_layers), count - 3, count, !actions.busy) {
                navigate(Screen(Page.EDIT_SERVICE_TEMPLATE, related = id))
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
        }
    })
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
        SubscriptionStatus.CANCELLED -> "标记已取消"
        SubscriptionStatus.ARCHIVED -> "归档订阅"
    }
    val message = when (status) {
        SubscriptionStatus.ACTIVE -> "已恢复订阅"
        SubscriptionStatus.CANCELLED -> "已在本机标记取消"
        SubscriptionStatus.ARCHIVED -> "已归档订阅"
    }
    actions.updateWithUndo(description, message) { state ->
        val row = requireNotNull(state.subscriptions[id]) { "找不到订阅" }
        state.copy(subscriptions = state.subscriptions + (id to row.withStatus(status)))
    }
}

@Composable
internal fun SubscriptionForm(state: LedgerState, id: String, actions: LedgerActions, back: () -> Unit, permission: ReminderPermission,
    chooseAppInitially: Boolean = false,
) {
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
    var more by rememberSaveable(id, chooseAppInitially) { mutableStateOf(chooseAppInitially && existing == null) }
    var openAppOnEnter by rememberSaveable(id, chooseAppInitially) { mutableStateOf(chooseAppInitially && existing == null) }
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
    var termCount by rememberSaveable(id) { mutableStateOf("1") }
    var appliedTemplate by rememberSaveable(id) { mutableStateOf<String?>(null) }
    val termError = if (lifetime) null else inputError { templateTerm(termUnit, termCount) }
    val term = if (lifetime || termError != null) null else templateTerm(termUnit, termCount)
    val end = if (lifetime) null else endOverride ?: term?.let { Billing.advance(start, it.unit, it.count) }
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
    val remindersApplicable = !lifetime && currentLifetime == null
    val reminderError = if (remindersApplicable) inputError { parseReminders(reminderDays) } else null
    var submitted by rememberSaveable(id) { mutableStateOf(false) }
    val errors = rememberFormErrors(id)
    GuardFormBack(id, actions.busy, back, name, category, linkedPackage, chosenIcon, standard, standardCurrency, standardBase,
        reminderDays, paidDay, startOverride, endOverride, termUnit, termCount, amount, currency, base, firstSource, plan, templateId, fieldValues, lifetime,
        cashMode, pendingReminder, merchant, account, url, note)
    val confirmation = actions.formReviews[entryId]
    val standardPriceFields: @Composable () -> Unit = {
        FormGroup("计费") {
            MoneyFields("标准价（可留空）", standard, { standard = it; standardBase = "" }, standardCurrency,
                { standardCurrency = it; standardBase = "" }, standardBase, { standardBase = it },
                error = standardError.takeIf { submitted }, modifier = errors.field("standard"))
        }
    }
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
        FormGroup("订阅信息") {
            TextField("订阅名称", name, { name = it }, error = nameError.takeIf { submitted },
                modifier = errors.field("name").initialEditorFocus(existing == null && !chooseAppInitially))
            SubscriptionIconField(name, linkedPackage, chosenIcon) { chosenIcon = it }
            if (existing == null && state.serviceTemplates.isNotEmpty()) {
                val choices = remember(state.serviceTemplates) { state.serviceTemplates.values.sortedBy { it.name }.map { it.id } }
                SelectField("服务模板", appliedTemplate.orEmpty(), choices, { state.serviceTemplates[it]?.name ?: "选择模板（可选）" }) { key ->
                    val selected = state.serviceTemplates.getValue(key)
                    appliedTemplate = key
                    plan = selected.plan
                    lifetime = selected.lifetime
                    termUnit = selected.term?.unit
                    termCount = (selected.term?.count ?: 1).toString()
                    if (selected.term != null || lifetime) endOverride = null
                    standard = selected.amount.orEmpty()
                    standardCurrency = selected.currency ?: state.fx.baseCurrency
                    standardBase = ""
                }
            }
            if (appliedTemplate != null) TextField("套餐名称（可留空）", plan, { plan = it })
            if (existing != null && (planRow != null || legacyEntry)) {
                TextField(if (requiredPlan) "套餐名称" else "套餐名称（可留空）", plan, { plan = it },
                    error = planError.takeIf { submitted }, modifier = errors.field("plan"))
            }
        }
        if (entryForm) {
            FormGroup("本期权益") {
                if (existing == null) FilterChip(lifetime, { lifetime = !lifetime }, label = { Text("终身订阅") })
                if (lifetime) DateField("权益开始日期", start) { startOverride = it }
                else if (appliedTemplate != null) {
                    TemplateTermFields(termUnit, termCount, termError.takeIf { submitted }, errors.field("term"),
                        { termUnit = it; endOverride = null }, { termCount = it; endOverride = null })
                    DateField("到期日", end, endError.takeIf { submitted && termError == null }, errors.field("end")) {
                        endOverride = it
                        termUnit = null
                        termCount = "1"
                    }
                } else ServiceEndField(end, termUnit, endError.takeIf { submitted }, errors.field("end"),
                    chooseDate = { endOverride = it; termUnit = null }, chooseUnit = { termUnit = it; endOverride = null })
            }
            if (appliedTemplate != null) standardPriceFields()
            FormGroup("付款") {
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
        if (more) {
            if (entryForm && (!lifetime || amount.isNotBlank() || cashMode != null)) FormGroup("服务与付款日期") {
                if (!lifetime) DateField("服务开始日期", startOverride ?: start.takeUnless { onlyExpiry }) { startOverride = it }
                if (amount.isNotBlank() || cashMode != null) {
                    DateField("付款日期", paidDay) { paidDay = it }
                    SelectField("付款来源", firstSource, individualPaymentSources, ::paymentSourceText) { firstSource = it }
                }
            }
            FormGroup("资料") {
                if (existing == null && appliedTemplate == null) TextField("套餐名称（可留空）", plan, { plan = it })
                LinkedAppField(linkedPackage, { linkedPackage = it }, onLabelSelected = { if (name.isBlank()) name = it },
                    initiallyChoosing = openAppOnEnter)
                LaunchedEffect(openAppOnEnter) { if (openAppOnEnter) openAppOnEnter = false }
                SubscriptionCategoryField(category, categories) { category = it }
                TextField("商户（可留空）", merchant, { merchant = it })
                TextField("账号标识（可留空）", account, { account = it })
                TextField("服务网址（可留空）", url, { url = it })
                TextField("备注（可留空）", note, { note = it })
            }
            if (appliedTemplate == null) standardPriceFields()
        }
        if (remindersApplicable) FormDisclosure("到期提醒", remindersExpanded) { remindersExpanded = !remindersExpanded }
        if (remindersExpanded && remindersApplicable) FormGroup {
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
                termError != null -> "term"
                endError != null -> "end"
                standardError != null && appliedTemplate != null -> "standard"
                moneyError != null -> "money"
                templateErrors.isNotEmpty() -> "template"
                standardError != null -> "standard"
                reminderError != null -> "reminders"
                else -> null
            }
            if (firstError != null) {
                if (firstError == "standard" && appliedTemplate == null) more = true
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
                cycleUnit = existing?.cycleUnit ?: term?.unit ?: CycleUnit.MONTH,
                cycleCount = existing?.cycleCount ?: term?.count ?: 1,
                standardPrice = standard.takeIf(String::isNotBlank)?.let { state.money(it, standardCurrency, standardBase, existing?.standardPrice) },
                remindDays = if (remindersApplicable) parseReminders(reminderDays) else existing?.remindDays.orEmpty(),
                linkedPackage = linkedPackage, icon = chosenIcon,
                mode = if (materialize) TrackingMode.MANUAL else existing?.mode ?: TrackingMode.MANUAL,
                expiryDay = if (legacyDate && !materialize) end else null,
            )
            val entryStart = if (materialize && onlyExpiry) requireNotNull(existing).startDay else start
            val cash = actualCash()
            val entry = if (existing == null || materialize) Payment(entryId, subscriptionId,
                cash?.paidDay, entryStart, end, cash?.booked, source = firstSource,
                onlyExpiry = onlyExpiry, term = term,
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

internal fun paymentSourceText(source: PaymentSource): String = when (source) {
    PaymentSource.AUTO -> "商户扣款"
    PaymentSource.MANUAL -> "手动续费"
    PaymentSource.PROMO -> "活动价"
    PaymentSource.BUNDLE -> "联合会员"
}
