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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.BundleShareChange
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.editableServiceDates
import icu.gxb.subtrace.domain.includedInReports
import icu.gxb.subtrace.domain.isEffectiveOn
import icu.gxb.subtrace.domain.isEstimatedRenewal
import icu.gxb.subtrace.domain.withStatus
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.platform.newId
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.domain.saveSubscription
import icu.gxb.subtrace.domain.subscriptionCategories
import icu.gxb.subtrace.platform.SubscriptionAvatar
import icu.gxb.subtrace.platform.SubscriptionIconField
import icu.gxb.subtrace.platform.rememberIconDraft
import icu.gxb.subtrace.platform.LinkedAppField
import icu.gxb.subtrace.platform.LinkedAppOpenButton
import icu.gxb.subtrace.platform.ReminderPermission
import icu.gxb.subtrace.platform.RenewalNotificationPermission
import icu.gxb.subtrace.domain.reminderDate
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
    val expiry = Billing.expiry(subscription, payments)
    val estimated = isEstimatedRenewal(subscription, payments)
    val todayCost = Billing.costOn(subscription, payments, today)
    val unknownCost = Billing.costUnknownOn(subscription, payments, today)
    val unknownCount = payments.count { it.amount == null && it.source != PaymentSource.BUNDLE }
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    ScrollPage {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SubscriptionAvatar(subscription, size = 64.dp)
            Column(Modifier.weight(1f)) {
                Text(subscription.name, style = MaterialTheme.typography.headlineSmall)
                if (expiry != null) {
                    Text("${dateText(expiry)} 到期")
                } else if (estimated && subscription.status == SubscriptionStatus.ACTIVE) {
                    Text("预计续费 · ${dateText(requireNotNull(reminderDate(subscription, payments)))}")
                } else if (subscription.status == SubscriptionStatus.ACTIVE) {
                    Text("待登记到期日")
                }
            }
            if (closeDetail != null) CloseDetailButton(closeDetail)
        }
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AmountFigure("累计实付净额", displayAmount(state.fx.display(payments.sumOf(Billing::paidNet)), state.fx.baseCurrency), large = false)
                DetailLine("今日摊销", if (unknownCost) "含金额未知的服务区间" else displayAmount(state.fx.display(todayCost), state.fx.baseCurrency))
                if (unknownCount > 0) DetailLine("金额待补录", "$unknownCount 笔")
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Button(onClick = { navigate(Screen(Page.EDIT_PAYMENT, related = id)) }, shapes = ButtonDefaults.shapes()) { Text("登记付费") }
            FilledTonalButton(onClick = { navigate(Screen(Page.EDIT_SUBSCRIPTION, id)) }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.Edit, null)
                Text("编辑", Modifier.padding(start = 8.dp))
            }
            FilledTonalButton(onClick = { history(RecordKind.SUBSCRIPTION, id) }, shapes = ButtonDefaults.shapes()) { Text("修改历史") }
            LinkedAppOpenButton(subscription.linkedPackage)
        }
        FormGroup("服务信息") {
            DetailLine("状态", when {
                subscription.status != SubscriptionStatus.ACTIVE -> statusText(subscription.status)
                expiry == null -> "待登记服务区间"
                expiry <= today -> "已到期"
                subscription.isEffectiveOn(today, payments) -> "今日有效"
                else -> "等待服务开始"
            })
            if (subscription.category.isNotEmpty()) DetailLine("分类", subscription.category)
            if (subscription.mode != TrackingMode.DATE_ONLY) DetailLine("开始日期", dateText(subscription.startDay))
            else subscription.expiryDay?.takeIf { it != expiry }?.let { DetailLine("手填到期日", dateText(it)) }
            if (subscription.mode == TrackingMode.CYCLE) {
                DetailLine("计费周期", cycleFrequency(subscription.cycleUnit, subscription.cycleCount))
                subscription.standardPrice?.let { DetailLine("标准价", moneyText(it)) }
            }
            DetailLine("到期提醒", subscription.remindDays.takeIf { it.isNotEmpty() }?.joinToString("、") { "${it} 天" } ?: "关闭")
        }
        Section("付费记录")
        SubscriptionPayments(state, subscription, payments, actions) { navigate(Screen(Page.PAYMENT, it)) }
        SettingsGroup("管理") {
            val archived = subscription.status == SubscriptionStatus.ARCHIVED
            val count = if (archived) 2 else 3
            val active = subscription.status == SubscriptionStatus.ACTIVE
            ManagementAction(if (active) "取消订阅" else "恢复订阅", if (active) Icons.Rounded.Close else Icons.Rounded.Refresh,
                0, count, !actions.busy) {
                updateStatus(actions, id, if (active) SubscriptionStatus.CANCELLED else SubscriptionStatus.ACTIVE)
            }
            if (!archived) ManagementAction("归档", ImageVector.vectorResource(R.drawable.ic_archive), 1, count, !actions.busy) {
                updateStatus(actions, id, SubscriptionStatus.ARCHIVED)
            }
            ManagementAction("删除", Icons.Rounded.Delete, count - 1, count, !actions.busy, destructive = true) { confirmingDelete = true }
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
    if (confirmingDelete) ConfirmDialog(
        "删除订阅", "从账本移除「${subscription.name}」及其付费记录。可以从修改历史恢复。", "删除",
        { confirmingDelete = false },
        destructive = true,
    ) {
        actions.updateWithUndo("删除订阅 ${subscription.name}", "已删除订阅", done = back) { current ->
            require(current.payments.values.none { it.subscriptionId == id && it.bundleId != null }) {
                "请先从关联的联合会员中移除此订阅"
            }
            current.copy(subscriptions = current.subscriptions - id, payments = current.payments.filterValues { it.subscriptionId != id })
        }
        confirmingDelete = false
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

private fun trackingModeText(mode: TrackingMode): String = when (mode) {
    TrackingMode.CYCLE -> "固定周期"
    TrackingMode.MANUAL -> "充值延长"
    TrackingMode.DATE_ONLY -> "仅记录到期日"
}

private enum class FirstAmount(val label: String) {
    STANDARD("采用标准价"), ENTER("填写实付"), UNKNOWN("金额未知"),
}

private enum class CycleEntry(val label: String) {
    RULE("仅存规则"), ESTIMATE("预计续费"), PAYMENT("登记首期"),
}

private data class SubscriptionSave(
    val subscription: Subscription, val previous: Subscription?, val firstPayment: Payment?, val changes: List<BundleShareChange>,
)

@Composable
internal fun SubscriptionForm(state: LedgerState, id: String, actions: LedgerActions, back: () -> Unit, permission: ReminderPermission) {
    val existing = state.subscriptions[id]
    if (id.isNotEmpty() && existing == null) return EmptyPage("找不到这笔订阅")
    val today = BeijingCalendar.today()
    var name by rememberSaveable(id) { mutableStateOf(existing?.name.orEmpty()) }
    var category by rememberSaveable(id) { mutableStateOf(existing?.category.orEmpty()) }
    val categories = remember(state.subscriptions) { state.subscriptions.values.subscriptionCategories().keys.toList() }
    var linkedPackage by rememberSaveable(id) { mutableStateOf(existing?.linkedPackage) }
    var chosenIcon by rememberIconDraft(id, existing?.icon)
    var mode by rememberSaveable(id) { mutableStateOf(existing?.mode ?: TrackingMode.CYCLE) }
    var expiryDay by rememberSaveable(id) { mutableStateOf(existing?.expiryDay) }
    var start by rememberSaveable(id) { mutableStateOf(existing?.startDay ?: today) }
    var cycle by rememberSaveable(id) { mutableStateOf(existing?.cycleUnit ?: CycleUnit.MONTH) }
    var count by rememberSaveable(id) { mutableStateOf(existing?.cycleCount?.toString() ?: "1") }
    var amount by rememberSaveable(id) { mutableStateOf(existing?.standardPrice?.amount.orEmpty()) }
    var currency by rememberSaveable(id) { mutableStateOf(existing?.standardPrice?.currency ?: state.fx.baseCurrency) }
    var base by rememberSaveable(id) { mutableStateOf(existing?.standardPrice?.let(state.fx::inputBase).orEmpty()) }
    var reminderDays by rememberSaveable(id) { mutableStateOf(existing?.remindDays?.joinToString(",") ?: "7,3,0") }
    var cycleEntry by rememberSaveable(id) { mutableStateOf(
        if (existing == null || existing.estimateFirstRenewal) CycleEntry.ESTIMATE else CycleEntry.RULE
    ) }
    var firstPaidDay by rememberSaveable(id) { mutableStateOf(today) }
    var firstStartOverride by rememberSaveable(id) { mutableStateOf<Long?>(null) }
    val firstStart = firstStartOverride ?: start
    var firstSource by rememberSaveable(id) { mutableStateOf(PaymentSource.MANUAL) }
    var amountChoice by rememberSaveable(id) { mutableStateOf<FirstAmount?>(null) }
    var firstAmount by rememberSaveable(id) { mutableStateOf("") }
    var firstCurrency by rememberSaveable(id) { mutableStateOf(state.fx.baseCurrency) }
    var firstBase by rememberSaveable(id) { mutableStateOf("") }
    var end by rememberSaveable(id) { mutableStateOf<Long?>(null) }
    val newEntry = existing == null
    val cyclic = mode == TrackingMode.CYCLE
    val dateOnly = mode == TrackingMode.DATE_ONLY
    val showFirst = newEntry && !dateOnly && (cycleEntry == CycleEntry.PAYMENT || mode == TrackingMode.MANUAL)
    val standardAvailable = cyclic && amount.isNotBlank()
    val choices = FirstAmount.entries.filter { it != FirstAmount.STANDARD || standardAvailable }
    val firstMode = amountChoice?.takeIf { it in choices } ?: if (standardAvailable) FirstAmount.STANDARD else FirstAmount.UNKNOWN
    val length = count.trim().toIntOrNull()?.takeIf { it > 0 }
    var nextCycle: Long? = null
    var suggestedEnd: Long? = null
    val dayError = if (cyclic && length != null) inputError {
        val next = Billing.advance(start, cycle, length)
        if (existing == null || existing.startDay != start || existing.cycleUnit != cycle ||
            existing.cycleCount != length || (cycleEntry == CycleEntry.ESTIMATE && !existing.estimateFirstRenewal)) {
            require(next in editableServiceDates) { "推算日期超出可编辑范围（1900 至 2100 年），请调整周期" }
        }
        nextCycle = next
        if (showFirst && end == null) suggestedEnd = Billing.suggestedEnd(start, cycle, length, firstStart)
    } else null
    val firstEnd = end ?: suggestedEnd
    var submitted by rememberSaveable(id) { mutableStateOf(false) }
    val nameError = if (name.isBlank()) "请输入订阅名称" else null
    val countError = if (cyclic && length == null) "周期长度须为正整数" else dayError
    val standardError = if (standardAvailable) inputError { state.money(amount, currency, base, existing?.standardPrice) } else null
    val firstMoneyError = if (showFirst && firstMode == FirstAmount.ENTER) inputError {
        require(firstAmount.isNotBlank()) { "请输入首笔实付金额" }
        state.money(firstAmount, firstCurrency, firstBase)
    } else null
    val periodError = when {
        dateOnly && expiryDay == null -> "请选择到期日"
        !showFirst -> null
        firstEnd == null -> "请选择到期日"
        firstEnd <= firstStart -> "到期日必须晚于服务开始日期"
        firstEnd !in editableServiceDates -> "到期日须在 1900 至 2100 年之间"
        else -> null
    }
    val reminderError = inputError { parseReminders(reminderDays) }
    GuardFormBack(id, actions.busy, back, name, category, linkedPackage, chosenIcon, mode, expiryDay, start, cycle,
        count, amount, currency, base, reminderDays, cycleEntry, firstPaidDay, firstStartOverride, firstSource,
        amountChoice, firstAmount, firstCurrency, firstBase, end)
    val errors = rememberFormErrors(id)
    var priceReview by remember(id) { mutableStateOf<SubscriptionSave?>(null) }
    suspend fun save(draft: SubscriptionSave) {
        val subscription = draft.subscription
        val description = if (draft.previous == null) "新建订阅 ${subscription.name}" else "编辑订阅 ${subscription.name}"
        actions.store.update(description) { current ->
            current.saveSubscription(subscription, draft.previous, draft.firstPayment, draft.changes)
        }
        actions.changed()
        val payments = state.payments.values.filter { it.subscriptionId == subscription.id } + listOfNotNull(draft.firstPayment)
        if (subscription.status == SubscriptionStatus.ACTIVE && subscription.remindDays.isNotEmpty() &&
            reminderDate(subscription, payments) != null) permission.requestFirst()
        back()
    }

    ScrollPage {
        FormGroup("基本信息") {
            TextField("订阅名称", name, { name = it }, error = nameError.takeIf { submitted }, modifier = errors.field("name"))
            LinkedAppField(linkedPackage, { linkedPackage = it }, onLabelSelected = { if (name.isBlank()) name = it })
            SubscriptionIconField(name, linkedPackage, chosenIcon) { chosenIcon = it }
            SubscriptionCategoryField(category, categories) { category = it }
        }
        FormGroup("计费设置") {
            SelectField("跟踪方式", mode, TrackingMode.entries, ::trackingModeText) { mode = it }
            RevealSection(dateOnly) {
                DateField("到期日", expiryDay, periodError.takeIf { submitted && dateOnly }, errors.field("expiry")) { expiryDay = it }
            }
            RevealSection(!dateOnly) { DateField("服务开始日期", start) { start = it } }
            RevealSection(cyclic) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SelectField("周期单位", cycle, CycleUnit.entries, ::cycleText) { cycle = it }
                    TextField("周期长度", count, { count = it }, KeyboardType.Number,
                        error = countError.takeIf { submitted }, modifier = errors.field("cycle"))
                    MoneyFields("标准价（可留空）", amount, { amount = it; base = "" }, currency, { currency = it; base = "" },
                        base, { base = it }, error = standardError.takeIf { submitted }, modifier = errors.field("standard"))
                    if (newEntry || state.payments.values.none { it.subscriptionId == id }) {
                        val choices = if (newEntry) CycleEntry.entries else listOf(CycleEntry.RULE, CycleEntry.ESTIMATE)
                        ConnectedChoices(choices, cycleEntry, CycleEntry::label) { cycleEntry = it }
                        if (cycleEntry == CycleEntry.ESTIMATE) nextCycle?.let { DetailLine("预计续费日", dateText(it)) }
                        if (cycleEntry == CycleEntry.RULE) Text("登记本期服务后即可按到期日提醒。", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        RevealSection(showFirst) {
            FormGroup("首笔付费") {
                DateField("首笔服务开始日期", firstStart) { firstStartOverride = it }
                DateField("到期日", firstEnd, periodError.takeIf { submitted && showFirst }, errors.field("firstEnd")) { end = it }
                DateField("付款日期", firstPaidDay) { firstPaidDay = it }
                SelectField("付款来源", firstSource, individualPaymentSources, ::paymentSourceText) { firstSource = it }
                SelectField("首笔金额", firstMode, choices, FirstAmount::label) { amountChoice = it }
                RevealSection(firstMode == FirstAmount.ENTER) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MoneyFields("首笔实付金额", firstAmount, { firstAmount = it; firstBase = "" }, firstCurrency, { firstCurrency = it; firstBase = "" },
                            firstBase, { firstBase = it }, error = firstMoneyError.takeIf { submitted }, modifier = errors.field("firstMoney"))
                    }
                }
            }
        }
        FormGroup("到期提醒") {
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
            val firstError = when {
                nameError != null -> "name"
                dateOnly && periodError != null -> "expiry"
                countError != null -> "cycle"
                standardError != null -> "standard"
                periodError != null -> "firstEnd"
                firstMoneyError != null -> "firstMoney"
                reminderError != null -> "reminders"
                else -> null
            }
            if (firstError != null) {
                errors.reveal(firstError)
                return@BindFormSave
            }
            val subscription = Subscription(
                id = existing?.id ?: newId(), name = name.trim(), category = if (category in categories) category else category.trim(),
                startDay = if (dateOnly) existing?.startDay ?: requireNotNull(expiryDay) else start,
                mode = mode, expiryDay = expiryDay.takeIf { dateOnly },
                cycleUnit = cycle, cycleCount = if (cyclic) requireNotNull(length) else 1,
                standardPrice = if (standardAvailable) state.money(amount, currency, base, existing?.standardPrice) else null,
                status = existing?.status ?: SubscriptionStatus.ACTIVE,
                remindDays = parseReminders(reminderDays), linkedPackage = linkedPackage,
                icon = chosenIcon,
                estimateFirstRenewal = cyclic && cycleEntry == CycleEntry.ESTIMATE,
                reportIncluded = existing?.reportIncluded,
            )
            val firstPayment = if (showFirst) {
                val paid = when (firstMode) {
                    FirstAmount.STANDARD -> requireNotNull(subscription.standardPrice)
                    FirstAmount.ENTER -> state.money(firstAmount, firstCurrency, firstBase)
                    FirstAmount.UNKNOWN -> null
                }
                Payment(newId(), subscription.id, firstPaidDay, firstStart, requireNotNull(firstEnd), paid, source = firstSource)
            } else null
            actions.run {
                val changes = if (existing == null || subscription.standardPrice == existing.standardPrice) emptyList()
                    else withContext(Dispatchers.Default) { Billing.priceAllocationChanges(state, subscription) }
                val draft = SubscriptionSave(subscription, existing, firstPayment, changes)
                if (changes.isEmpty()) save(draft) else priceReview = draft
            }
        }
    }
    priceReview?.let { draft ->
        val lines = draft.changes.joinToString("\n") { change ->
            val previous = change.previous?.let(::moneyText) ?: "待确定"
            val amount = change.amount?.let(::moneyText) ?: "待确定"
            val difference = change.refundExcess?.let { "，退款折算后多出 ${displayAmount(state.fx.display(it.toBigDecimal()), state.fx.baseCurrency)}" }.orEmpty()
            "${change.bundleName} · ${change.memberName}：$previous → $amount$difference"
        }
        ConfirmDialog("标准价将调整联合会员分摊", lines, "确认分摊", { priceReview = null }) {
            priceReview = null
            actions.run { save(draft) }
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
