package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.serviceDefaults
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.ServiceTemplate
import icu.gxb.subtrace.domain.ServiceTerm
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.changeServiceTemplate
import icu.gxb.subtrace.domain.enteredDecimal
import icu.gxb.subtrace.domain.originalCurrencyCode
import icu.gxb.subtrace.domain.plain
import icu.gxb.subtrace.domain.requireCurrencyPrecision
import icu.gxb.subtrace.domain.validateTemplateTerm
import icu.gxb.subtrace.platform.newId
import kotlinx.serialization.json.Json

internal val ServiceTemplate.periodLabel: String get() = when {
    lifetime -> "终身权益"
    term != null -> cycleFrequency(term.unit, term.count)
    else -> "未指定"
}

internal val ServiceTemplate.priceLabel: String get() =
    if (amount == null || currency == null) "未指定" else displayAmount(amount.toBigDecimal(), currency)

@Composable
internal fun ServiceTemplateList(state: LedgerState, navigate: (Screen) -> Unit) {
    val templates = remember(state.serviceTemplates) { state.serviceTemplates.values.sortedBy(ServiceTemplate::name) }
    var picking by rememberSaveable { mutableStateOf(false) }
    ScrollPage {
        if (state.subscriptions.isEmpty()) {
            Text("登记订阅后即可从订阅创建模板。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { navigate(Screen(Page.EDIT_SUBSCRIPTION)) }) { Text("新建订阅") }
        } else Button(onClick = { picking = true }) { Text("从已有订阅创建") }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            templates.forEachIndexed { index, template ->
                val summary = listOfNotNull(template.plan.takeIf(String::isNotBlank),
                    template.periodLabel.takeIf { template.lifetime || template.term != null },
                    template.priceLabel.takeIf { template.amount != null }).joinToString(" · ")
                SettingsAction(template.name, index, templates.size, summary = summary) {
                    navigate(Screen(Page.EDIT_SERVICE_TEMPLATE, template.id))
                }
            }
        }
    }
    if (picking) SubscriptionPicker("从已有订阅创建", state.subscriptions.values.sortedBy(Subscription::name), { picking = false }) {
        picking = false
        navigate(Screen(Page.EDIT_SERVICE_TEMPLATE, related = it.id))
    }
}

internal fun templateTerm(unit: CycleUnit?, count: String): ServiceTerm? {
    if (unit == null) return null
    val number = requireNotNull(count.toIntOrNull()?.takeIf { it > 0 }) { "请输入正整数" }
    return ServiceTerm(unit, number).also(::validateTemplateTerm)
}

@Composable
internal fun TemplateTermFields(unit: CycleUnit?, count: String, error: String?, modifier: Modifier,
    select: (CycleUnit?) -> Unit, changeCount: (String) -> Unit) {
    SelectField("计费单位", unit, listOf(null) + CycleUnit.entries, { it?.let(::cycleText) ?: "未指定" }, select)
    if (unit != null) TextField("计费周期数", count, changeCount, KeyboardType.Number, error = error, modifier = modifier)
}

@Composable
internal fun ServiceTemplateForm(state: LedgerState, compiled: CompiledLedger, today: Long, id: String, sourceId: String,
    actions: LedgerActions, back: () -> Unit) {
    val existing = state.serviceTemplates[id]
    val source = state.subscriptions[sourceId]
    if (existing == null && (id.isNotEmpty() || source == null)) return EmptyPage("找不到服务模板或来源订阅")
    val key = rememberSaveable(id, sourceId) { existing?.id ?: newId() }
    val baseline = rememberSaveable(key) { fingerprint(Json.encodeToString(existing)) }
    fun unchanged() = baseline == fingerprint(Json.encodeToString(existing))
    val defaults = remember(key) { source?.let { compiled.serviceDefaults(it, today) } }
    var name by rememberLedgerText(key) { existing?.name ?: source?.name.orEmpty() }
    var plan by rememberLedgerText(key) { existing?.plan ?: defaults?.plan.orEmpty() }
    var lifetime by rememberSaveable(key) { mutableStateOf(existing?.lifetime ?: (defaults?.lifetime == true)) }
    var unit by rememberSaveable(key) { mutableStateOf((existing?.term ?: defaults?.term)?.unit) }
    var count by rememberSaveable(key) { mutableStateOf(((existing?.term ?: defaults?.term)?.count ?: 1).toString()) }
    var amount by rememberSaveable(key) { mutableStateOf(existing?.amount ?: defaults?.price?.value?.value.orEmpty()) }
    var currency by rememberSaveable(key) { mutableStateOf(existing?.currency ?: defaults?.price?.currency?.value ?: state.fx.baseCurrency) }
    var submitted by rememberSaveable(key) { mutableStateOf(false) }
    var deleting by rememberSaveable(key) { mutableStateOf(false) }
    val errors = rememberFormErrors(key)
    val nameError = when {
        name.isBlank() -> "请输入模板名称"
        state.serviceTemplates.values.any { it.id != key && it.name == name.trim() } -> "已有同名服务模板"
        else -> null
    }
    val planError = "请填写套餐、周期或标准价".takeIf { plan.isBlank() && unit == null && !lifetime && amount.isBlank() }
    val periodError = if (lifetime) null else inputError { templateTerm(unit, count) }
    val priceError = if (amount.isBlank()) null else inputError {
        requireCurrencyPrecision(enteredDecimal(amount, "标准价"), originalCurrencyCode(currency))
    }
    GuardFormBack(key, actions.busy, back, name, plan, lifetime, unit, count, amount, currency)
    ScrollPage {
        FormGroup {
            TextField("模板名称", name, { name = it }, error = nameError.takeIf { submitted }, modifier = errors.field("name"))
            TextField("套餐名称（可留空）", plan, { plan = it }, error = planError.takeIf { submitted }, modifier = errors.field("plan"))
        }
        FormGroup("计费周期") {
            FilterChip(lifetime, { lifetime = !lifetime }, label = { Text("终身权益") })
            if (!lifetime) TemplateTermFields(unit, count, periodError.takeIf { submitted }, errors.field("term"),
                { unit = it }, { count = it })
        }
        FormGroup {
            MoneyFields("标准价（可留空）", amount, { amount = it }, currency, { currency = it }, "", {},
                error = priceError.takeIf { submitted }, modifier = errors.field("price"), showConversion = false)
        }
        if (existing != null) TextButton(onClick = { deleting = true }, enabled = !actions.busy) {
            Text("删除模板", color = MaterialTheme.colorScheme.error)
        }
        BindFormSave {
            if (!unchanged()) {
                actions.tell("服务模板已变更，请重新打开")
                return@BindFormSave
            }
            submitted = true
            val first = when {
                nameError != null -> "name"
                planError != null -> "plan"
                periodError != null -> "term"
                priceError != null -> "price"
                else -> null
            }
            if (first != null) {
                errors.reveal(first)
                return@BindFormSave
            }
            val price = amount.takeIf(String::isNotBlank)?.let { enteredDecimal(it, "标准价").plain() }
            val value = ServiceTemplate(key, name.trim(), plan.trim(), if (lifetime) null else templateTerm(unit, count),
                lifetime, price, price?.let { originalCurrencyCode(currency) })
            actions.update(if (existing == null) "新建服务模板 ${value.name}" else "编辑服务模板 ${value.name}", done = back) {
                it.changeServiceTemplate(existing, value)
            }
        }
    }
    if (deleting && existing != null) ConfirmDialog("删除服务模板？", "删除「${existing.name}」后，已有订阅保持原样。",
        "删除", { deleting = false }, destructive = true) {
        deleting = false
        if (unchanged()) actions.update("删除服务模板 ${existing.name}", done = back) { it.changeServiceTemplate(existing, null) }
        else actions.tell("服务模板已变更，请重新打开")
    }
}
