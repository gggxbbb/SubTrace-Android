package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.data.eventlog.BillingPeriod
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.CurrencyCode
import icu.gxb.subtrace.data.eventlog.DecimalValue
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.data.eventlog.eventUnit
import icu.gxb.subtrace.data.eventlog.screenUnit
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.enteredDecimal
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.domain.originalCurrencyCode
import icu.gxb.subtrace.domain.requireCurrencyPrecision

@Composable
internal fun PlanPriceSettings(compiled: CompiledLedger, state: LedgerState, subscription: Subscription, today: Long, actions: LedgerActions) {
    val id = LedgerId(subscription.id)
    val plans = remember(compiled, id) { compiled.plans.values.filter { it.subscription == id }.sortedBy { it.name } }
    if (plans.isEmpty()) return
    val queries = remember(compiled) { LedgerQueries(compiled) }
    val history = remember(queries, id) { queries.priceHistory(id).asReversed() }
    val increase = remember(queries, id, today) { queries.priceIncreases().firstOrNull { it.day >= today && compiled.plans[it.plan]?.subscription == id } }
    var showHistory by rememberSaveable(subscription.id) { mutableStateOf(false) }
    var showEditor by rememberSaveable(subscription.id) { mutableStateOf(false) }
    PreferenceSection("标准价管理") {
        increase?.let { price ->
            DetailLine("涨价生效日", dateText(price.day))
            DetailLine(compiled.plans.getValue(price.plan).name, "${priceText(price.previous)} → ${priceText(price.current)}")
        }
        SettingsAction("标准价历史", 0, 2, value = "${history.size} 条") { showHistory = true }
        SettingsAction("登记标准价", 1, 2, enabled = !actions.busy) { showEditor = true }
    }
    if (showHistory) LedgerSheet(onDismiss = { showHistory = false }) { close ->
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("标准价历史", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { close { showHistory = false } }) { Text("关闭") }
                }
            }
            if (history.isEmpty()) item { Text("尚未登记标准价") }
            items(history, key = { it.fact.id.value }) { row ->
                ListItem(supportingContent = { Text("${compiled.plans.getValue(row.price.plan).name} · ${cycleFrequency(row.price.term.unit.screenUnit(), row.price.term.count)}") },
                    trailingContent = { Text(dateText(row.price.from.day.toEpochDay())) }) { Text(priceText(row.price.amount)) }
            }
        }
    }
    if (showEditor) {
        val defaultPlan = compiled.entitlements.values.filter { it.subscription == id && it.activeOn(today) }
            .maxByOrNull { it.definition.start }?.definition?.plan ?: plans.firstOrNull { it.implicit }?.id ?: plans.first().id
        var plan by rememberSaveable(subscription.id) { mutableStateOf(defaultPlan.value) }
        var unit by rememberSaveable(subscription.id) { mutableStateOf(subscription.cycleUnit) }
        var count by rememberSaveable(subscription.id) { mutableStateOf(subscription.cycleCount.toString()) }
        var effectiveDay by rememberSaveable(subscription.id) { mutableStateOf(today) }
        var amount by rememberSaveable(subscription.id) { mutableStateOf("") }
        var currency by rememberSaveable(subscription.id) { mutableStateOf(state.fx.baseCurrency) }
        var conversion by rememberSaveable(subscription.id) { mutableStateOf("") }
        val cycles = count.toIntOrNull()?.takeIf { it > 0 }
        fun priceInput(): Pair<RecordedAmount, Money?> {
            if (amount.isBlank()) return RecordedAmount.UserUnknown to null
            val code = originalCurrencyCode(currency.ifBlank { state.fx.baseCurrency })
            val number = enteredDecimal(amount, "标准价")
            requireCurrencyPrecision(number, code)
            val original = RecordedAmount.Known(DecimalValue(number.toPlainString()), CurrencyCode(code))
            val booked = if (code == state.fx.baseCurrency || code in state.rates || conversion.isNotBlank()) state.money(amount, code, conversion) else null
            return original to booked
        }
        val error = inputError { priceInput() }
        AlertDialog(onDismissRequest = { if (!actions.busy) showEditor = false }, title = { Text("登记标准价") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SelectField("套餐", plan, plans.map { it.id.value }, { value -> plans.firstOrNull { it.id.value == value }?.name.orEmpty() }) { plan = it }
                SelectField("计费单位", unit, CycleUnit.entries, { if (it == CycleUnit.FIXED_DAYS) "固定天数" else cycleFrequency(it, 1) }) { unit = it }
                TextField("计费周期数", count, { count = it }, KeyboardType.Number, error = if (cycles == null) "请输入正整数" else null)
                DateField("标准价生效日", effectiveDay) { effectiveDay = it }
                MoneyFields("标准价（可留空）", amount, { amount = it; conversion = "" }, currency, { currency = it; conversion = "" },
                    conversion, { conversion = it }, error = error, compactCurrency = true, baseHint = "可稍后补充汇率")
            }
        }, confirmButton = {
            TextButton(enabled = !actions.busy && cycles != null && error == null && plans.any { it.id.value == plan }, onClick = {
                val (original, booked) = priceInput()
                val term = BillingPeriod(unit.eventUnit(), requireNotNull(cycles))
                actions.run {
                    val prepared = actions.store.preparePlanPrice(LedgerId(plan), term, effectiveDay, original, booked)
                    if (prepared == null) { showEditor = false; actions.tell("该标准价已登记") }
                    else actions.savePreparedWithUndo(prepared, "已登记标准价", done = { showEditor = false })
                }
            }) { Text("保存") }
        }, dismissButton = { TextButton(enabled = !actions.busy, onClick = { showEditor = false }) { Text("取消") } })
    }
}

private fun priceText(amount: RecordedAmount): String = when (amount) {
    is RecordedAmount.Known -> displayAmount(amount.value.number, amount.currency.value)
    RecordedAmount.UserUnknown -> "未知"
    RecordedAmount.Pending -> "待确认"
}
