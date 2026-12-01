package com.gggxbbb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.gggxbbb.subtrace.data.RecordKind
import com.gggxbbb.subtrace.domain.Billing
import com.gggxbbb.subtrace.domain.CycleUnit
import com.gggxbbb.subtrace.domain.LedgerState
import com.gggxbbb.subtrace.domain.Payment
import com.gggxbbb.subtrace.domain.PaymentSource
import com.gggxbbb.subtrace.domain.Subscription
import com.gggxbbb.subtrace.domain.SubscriptionStatus
import com.gggxbbb.subtrace.domain.TrackingMode
import com.gggxbbb.subtrace.domain.newId
import com.gggxbbb.subtrace.platform.LinkedAppAvatar
import com.gggxbbb.subtrace.platform.LinkedAppField
import com.gggxbbb.subtrace.platform.LinkedAppOpenButton

private enum class SubscriptionFilter(val label: String) {
    ACTIVE("进行中"), DUE("临期"), UNKNOWN("待补金额"), INACTIVE("已停用"),
}

private data class SubscriptionRow(val subscription: Subscription, val expiry: Long?, val unknown: Boolean)

@Composable
internal fun SubscriptionList(state: LedgerState, open: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(SubscriptionFilter.ACTIVE) }
    val today = Billing.today()
    val paymentGroups = state.payments.values.groupBy(Payment::subscriptionId)
    val rows = state.subscriptions.values.map { subscription ->
        val payments = paymentGroups[subscription.id].orEmpty()
        SubscriptionRow(subscription, Billing.expiry(subscription, payments, today), payments.any { it.amount == null })
    }
    val activeRows = rows.filter { it.subscription.status == SubscriptionStatus.ACTIVE }
    val dueRows = activeRows.filter { row -> row.expiry?.let { it in today..(today + 14) } == true }
    val unknown = rows.count(SubscriptionRow::unknown)
    val filtered = when (filter) {
        SubscriptionFilter.ACTIVE -> activeRows
        SubscriptionFilter.DUE -> dueRows
        SubscriptionFilter.UNKNOWN -> rows.filter(SubscriptionRow::unknown)
        SubscriptionFilter.INACTIVE -> rows.filter { it.subscription.status != SubscriptionStatus.ACTIVE }
    }.filter {
        (category.isEmpty() || it.subscription.category == category) &&
            (it.subscription.name.contains(query.trim(), ignoreCase = true) ||
                it.subscription.category.contains(query.trim(), ignoreCase = true))
    }.sortedWith(compareBy<SubscriptionRow> { it.expiry ?: Long.MAX_VALUE }.thenBy { it.subscription.name })
    val categories = rows.map { it.subscription.category }.filter(String::isNotBlank).distinct().sorted()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp)) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("${dueRows.size}", style = MaterialTheme.typography.headlineMedium)
                        Text("14 天内到期")
                    }
                    Column(Modifier.weight(1f)) {
                        Text("$unknown", style = MaterialTheme.typography.headlineMedium)
                        Text("待补金额")
                    }
                }
            }
        }
        item { TextField("搜索订阅", query, { query = it }) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SubscriptionFilter.entries.forEach { value ->
                    FilterChip(filter == value, { filter = value }, label = { Text(value.label) })
                }
            }
        }
        if (categories.isNotEmpty()) {
            item { SelectField("分类", category, listOf("") + categories, { it.ifEmpty { "全部" } }) { category = it } }
        }
        if (filtered.isEmpty()) item { Text("暂无订阅", Modifier.padding(vertical = 24.dp)) }
        items(filtered, key = { it.subscription.id }) { row ->
            val subscription = row.subscription
            val status = when {
                subscription.status != SubscriptionStatus.ACTIVE -> statusText(subscription.status)
                row.expiry == null -> "待登记到期日"
                row.expiry < today -> "已到期 · ${dateText(row.expiry)}"
                row.expiry == today -> "今天到期"
                else -> "${dateText(row.expiry)} 到期"
            }
            val subtitle = listOfNotNull(subscription.category.takeIf(String::isNotBlank), status, "待补金额".takeIf { row.unknown })
            ListItem(
                modifier = Modifier.clickable { open(subscription.id) },
                headlineContent = { Text(subscription.name) },
                supportingContent = { Text(subtitle.joinToString(" · ")) },
                leadingContent = { LinkedAppAvatar(subscription.linkedPackage, fallbackText = subscription.name) },
            )
            HorizontalDivider()
        }
    }
}

@Composable
internal fun SubscriptionDetail(
    state: LedgerState,
    id: String,
    actions: LedgerActions,
    navigate: (Screen) -> Unit,
    back: () -> Unit,
    history: (RecordKind, String) -> Unit,
) {
    val subscription = state.subscriptions[id] ?: return EmptyPage("找不到这笔订阅")
    val payments = state.payments.values.filter { it.subscriptionId == id }.sortedByDescending { it.startDay }
    val expiry = Billing.expiry(subscription, payments, Billing.today())
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    ScrollPage {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LinkedAppAvatar(subscription.linkedPackage, fallbackText = subscription.name)
            Column(Modifier.weight(1f)) {
                Text(subscription.name, style = MaterialTheme.typography.headlineSmall)
                Text(expiry?.let { "${dateText(it)} 到期" } ?: "待登记到期日")
            }
            LinkedAppOpenButton(subscription.linkedPackage)
        }
        DetailLine("状态", statusText(subscription.status))
        if (subscription.category.isNotEmpty()) DetailLine("分类", subscription.category)
        DetailLine("开始日期", dateText(subscription.startDay))
        if (subscription.mode == TrackingMode.CYCLE) {
            DetailLine("计费周期", "每 ${subscription.cycleCount} ${cycleText(subscription.cycleUnit)}")
            subscription.standardPrice?.let { DetailLine("标准价", moneyText(it)) }
            DetailLine("服务自动续费", if (subscription.autoRenew) "开启" else "关闭")
        }
        DetailLine("到期提醒", subscription.remindDays.takeIf { it.isNotEmpty() }?.joinToString("、") { "${it} 天" } ?: "关闭")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { navigate(Screen(Page.EDIT_SUBSCRIPTION, id)) }) { Text("编辑") }
            TextButton(onClick = { history(RecordKind.SUBSCRIPTION, id) }) { Text("修改历史") }
        }
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Section("付费记录") }
            Button(onClick = { navigate(Screen(Page.EDIT_PAYMENT, related = id)) }) { Text("登记付费") }
        }
        if (payments.isEmpty()) Text("暂无付费记录")
        payments.forEach { payment ->
            ListItem(
                modifier = Modifier.clickable { navigate(Screen(Page.PAYMENT, payment.id)) },
                headlineContent = { Text(moneyText(payment.amount)) },
                supportingContent = { Text("${dateText(payment.startDay)} 至 ${dateText(payment.endDay)}") },
                trailingContent = { Text(paymentSourceText(payment.source)) },
            )
            HorizontalDivider()
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (subscription.status == SubscriptionStatus.ACTIVE) {
                TextButton(onClick = { updateStatus(actions, id, SubscriptionStatus.CANCELLED) }) { Text("取消订阅") }
            } else {
                TextButton(onClick = { updateStatus(actions, id, SubscriptionStatus.ACTIVE) }) { Text("恢复订阅") }
            }
            if (subscription.status != SubscriptionStatus.ARCHIVED) {
                TextButton(onClick = { updateStatus(actions, id, SubscriptionStatus.ARCHIVED) }) { Text("归档") }
            }
            TextButton(onClick = { confirmingDelete = true }) { Text("删除") }
        }
    }
    if (confirmingDelete) ConfirmDialog(
        "删除订阅", "从账本移除「${subscription.name}」及其付费记录。可以从修改历史恢复。", "删除",
        { confirmingDelete = false },
    ) {
        actions.update("删除订阅 ${subscription.name}", done = back) { current ->
            require(current.payments.values.none { it.subscriptionId == id && it.bundleId != null }) {
                "请先从关联的联合会员中移除此订阅"
            }
            current.copy(subscriptions = current.subscriptions - id, payments = current.payments.filterValues { it.subscriptionId != id })
        }
        confirmingDelete = false
    }
}

private fun updateStatus(actions: LedgerActions, id: String, status: SubscriptionStatus) {
    val description = when (status) {
        SubscriptionStatus.ACTIVE -> "恢复订阅"
        SubscriptionStatus.CANCELLED -> "取消订阅"
        SubscriptionStatus.ARCHIVED -> "归档订阅"
    }
    actions.update(description) { state ->
        val row = requireNotNull(state.subscriptions[id]) { "找不到订阅" }
        state.copy(subscriptions = state.subscriptions + (id to row.copy(status = status)))
    }
}

private enum class Scenario(val label: String) {
    CYCLE("固定周期"), EXTEND("充值延长"), KNOWN_DATE("仅记录到期日"),
}

@Composable
internal fun SubscriptionForm(state: LedgerState, id: String, actions: LedgerActions, back: () -> Unit) {
    val existing = state.subscriptions[id]
    if (id.isNotEmpty() && existing == null) return EmptyPage("找不到这笔订阅")
    val today = Billing.today()
    var name by rememberSaveable(id) { mutableStateOf(existing?.name.orEmpty()) }
    var category by rememberSaveable(id) { mutableStateOf(existing?.category.orEmpty()) }
    var linkedPackage by rememberSaveable(id) { mutableStateOf(existing?.linkedPackage) }
    var scenario by rememberSaveable(id) { mutableStateOf(if (existing?.mode == TrackingMode.MANUAL) Scenario.EXTEND else Scenario.CYCLE) }
    var start by rememberSaveable(id) { mutableStateOf(existing?.startDay ?: today) }
    var anchor by rememberSaveable(id) { mutableStateOf(existing?.anchorDay ?: today) }
    var cycle by rememberSaveable(id) { mutableStateOf(existing?.cycleUnit ?: CycleUnit.MONTH) }
    var count by rememberSaveable(id) { mutableStateOf(existing?.cycleCount?.toString() ?: "1") }
    var amount by rememberSaveable(id) { mutableStateOf(existing?.standardPrice?.amount.orEmpty()) }
    var currency by rememberSaveable(id) { mutableStateOf(existing?.standardPrice?.currency ?: "CNY") }
    var base by rememberSaveable(id) { mutableStateOf(existing?.standardPrice?.base.orEmpty()) }
    var autoRenew by rememberSaveable(id) { mutableStateOf(existing?.autoRenew ?: true) }
    var reminderDays by rememberSaveable(id) { mutableStateOf(existing?.remindDays?.joinToString(",") ?: "7,3,0") }
    var recordFirst by rememberSaveable(id) { mutableStateOf(false) }
    var firstPaidDay by rememberSaveable(id) { mutableStateOf(today) }
    var firstAmount by rememberSaveable(id) { mutableStateOf("") }
    var firstCurrency by rememberSaveable(id) { mutableStateOf("CNY") }
    var firstBase by rememberSaveable(id) { mutableStateOf("") }
    var end by rememberSaveable(id) { mutableStateOf<Long?>(null) }
    val newEntry = existing == null
    val showFirst = newEntry && (recordFirst || scenario != Scenario.CYCLE)

    ScrollPage {
        TextField("订阅名称", name, { name = it })
        LinkedAppField(linkedPackage, { linkedPackage = it }, onLabelSelected = { if (name.isBlank()) name = it })
        TextField("分类", category, { category = it })
        SelectField("跟踪方式", scenario, if (newEntry) Scenario.entries else Scenario.entries.take(2), Scenario::label) { scenario = it }
        DateField("服务开始日期", start) {
            if (anchor == start) anchor = it
            start = it
        }
        if (scenario == Scenario.CYCLE) {
            SelectField("周期单位", cycle, CycleUnit.entries, ::cycleText) { cycle = it }
            TextField("周期长度", count, { count = it }, KeyboardType.Number)
            DateField("计费锚定日期", anchor) { anchor = it }
            MoneyFields("标准价（可留空）", amount, { amount = it; base = "" }, currency, { currency = it; base = "" }, base, { base = it })
            ToggleLine("服务自动续费", autoRenew) { autoRenew = it }
            if (newEntry) ToggleLine("同时登记首笔付费", recordFirst) { recordFirst = it }
        }
        if (showFirst) {
            Section(if (scenario == Scenario.KNOWN_DATE) "当前有效期" else "首笔付费")
            val predictedDay = if (scenario == Scenario.CYCLE && (count.toIntOrNull() ?: 0) in 1..3660) {
                Billing.advance(start, cycle, count.toInt())
            } else null
            DateField("到期日", end ?: predictedDay) { end = it }
            if (scenario != Scenario.KNOWN_DATE) {
                DateField("付款日期", firstPaidDay) { firstPaidDay = it }
                MoneyFields("实付金额（可留空）", firstAmount, { firstAmount = it }, firstCurrency, { firstCurrency = it }, firstBase, { firstBase = it })
            }
        }
        TextField("提前提醒天数", reminderDays, { reminderDays = it })
        Text("用逗号分隔，0 表示到期当天。", style = MaterialTheme.typography.bodySmall)
        SaveButton(actions.busy) {
            actions.update(if (newEntry) "新建订阅 ${name.trim()}" else "编辑订阅 ${name.trim()}", done = back) { current ->
                val currentRecord = if (newEntry) null else requireNotNull(current.subscriptions[id]) { "找不到订阅" }
                val nameValue = name.trim()
                require(nameValue.isNotEmpty()) { "请输入订阅名称" }
                val subscriptionId = currentRecord?.id ?: newId()
                val cyclic = scenario == Scenario.CYCLE
                val length = if (cyclic) requireNotNull(count.trim().toIntOrNull()?.takeIf { it > 0 }) { "周期长度须为正整数" } else 1
                val subscription = Subscription(
                    id = subscriptionId, name = nameValue, category = category.trim(), startDay = start,
                    mode = if (cyclic) TrackingMode.CYCLE else TrackingMode.MANUAL,
                    cycleUnit = cycle, cycleCount = length, anchorDay = anchor,
                    standardPrice = amount.trim().takeIf { cyclic && it.isNotEmpty() }?.let { Billing.money(it, currency, base, current.rates) },
                    autoRenew = cyclic && autoRenew, status = currentRecord?.status ?: SubscriptionStatus.ACTIVE,
                    remindDays = parseReminders(reminderDays), linkedPackage = linkedPackage,
                )
                val payment = if (showFirst) {
                    val endDay = end ?: if (cyclic) Billing.advance(start, cycle, length) else throw IllegalArgumentException("请选择到期日")
                    Payment(newId(), subscriptionId, firstPaidDay, start, endDay,
                        firstAmount.trim().takeIf { scenario != Scenario.KNOWN_DATE && it.isNotEmpty() }
                            ?.let { Billing.money(it, firstCurrency, firstBase, current.rates) })
                } else null
                val payments = payment?.let { current.payments + (it.id to it) } ?: current.payments
                val saved = if (payment == null) subscription else Billing.withPaymentAnchor(subscription, payments.values)
                current.copy(subscriptions = current.subscriptions + (subscriptionId to saved), payments = payments)
            }
        }
    }
}

@Composable
private fun ToggleLine(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun parseReminders(text: String): List<Int> = if (text.isBlank()) emptyList() else
    text.replace('，', ',').split(',').map {
        requireNotNull(it.trim().toIntOrNull()?.takeIf { value -> value >= 0 }) { "提醒天数须为大于或等于 0 的整数" }
    }.distinct().sortedDescending()

private fun statusText(status: SubscriptionStatus): String = when (status) {
    SubscriptionStatus.ACTIVE -> "进行中"
    SubscriptionStatus.CANCELLED -> "已取消"
    SubscriptionStatus.ARCHIVED -> "已归档"
}

internal fun paymentSourceText(source: PaymentSource): String = when (source) {
    PaymentSource.AUTO -> "自动续费"
    PaymentSource.MANUAL -> "手动续费"
    PaymentSource.PROMO -> "活动价"
    PaymentSource.BUNDLE -> "联合会员"
}
