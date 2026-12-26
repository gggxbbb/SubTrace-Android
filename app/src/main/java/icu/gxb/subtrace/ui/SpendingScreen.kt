package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.data.eventlog.BudgetUsage
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.CompiledReports
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.SpendingAmount
import icu.gxb.subtrace.data.eventlog.SpendingReport
import icu.gxb.subtrace.domain.Budget
import icu.gxb.subtrace.domain.BudgetBasis
import icu.gxb.subtrace.domain.BudgetCategory
import icu.gxb.subtrace.domain.BudgetPeriod
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.changeBudget
import icu.gxb.subtrace.domain.currencyFractionDigits
import icu.gxb.subtrace.domain.editableServiceDates
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.platform.newId
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class SpendingPeriod(val period: ReportPeriod, val anchor: Long, val whole: Boolean)

internal val BudgetPeriod.label: String get() = if (this == BudgetPeriod.MONTH) "月度" else "年度"
internal val BudgetBasis.label: String get() = if (this == BudgetBasis.PAID) "实付" else "摊销"
private val BudgetPeriod.range: ReportPeriod get() = if (this == BudgetPeriod.MONTH) ReportPeriod.MONTH else ReportPeriod.YEAR

internal fun Budget.scopeName(find: (String) -> String?): String {
    val selected = category ?: return "全部订阅"
    val id = selected.id ?: return "未分类"
    return find(id)?.let { SubscriptionCategory(id, it).displayName } ?: "已移除的分类"
}

private fun SpendingAmount?.text(currency: String): String = when {
    this == null -> "无记录"
    complete -> displayAmount(known, currency)
    known.signum() == 0 -> "$unknown 项金额未知"
    else -> "已知 ${displayAmount(known, currency)}，另有 $unknown 项金额未知"
}

@Composable
internal fun SpendingScreen(state: LedgerState, ledger: CompiledLedger, today: Long, initial: SpendingPeriod,
    review: Boolean, navigate: (Screen) -> Unit) {
    var period by rememberSaveable { mutableStateOf(initial.period) }
    var anchor by rememberSaveable { mutableLongStateOf(initial.anchor) }
    var whole by rememberSaveable { mutableStateOf(initial.whole) }
    val selection = SpendingPeriod(period, anchor, whole)
    val calendar = reportRange(period, anchor, anchor, anchor)
    val range = if (whole) calendar else calendar.through(today)
    val current = today in calendar.start until calendar.endExclusive
    val unit = if (period == ReportPeriod.YEAR) "年" else "月"
    val budgets = state.budgets.values.filter { it.period.range == period }.sortedWith(
        compareBy({ it.category != null }, { it.scopeName { id -> state.categories[id]?.name } }, { it.basis }))
    val spending = key(ledger.facts.ledgerId, ledger.facts.head, range, today) {
        produceState<SpendingReport?>(null) {
            value = withContext(Dispatchers.Default) { CompiledReports(ledger, today).spending(range.start, range.endExclusive) }
        }
    }.value
    ScrollPage {
        FormGroup {
            if (!review) ConnectedChoices(listOf(ReportPeriod.MONTH, ReportPeriod.YEAR), period, {
                if (it == ReportPeriod.MONTH) "月度预算" else "年度预算"
            }) { period = it }
            PeriodArrows(range.label, "上一$unit", "下一$unit",
                { anchor = shiftPeriod(anchor, period, -1) }, { anchor = shiftPeriod(anchor, period, 1) },
                previousEnabled = range.start > editableServiceDates.first,
                nextEnabled = calendar.endExclusive <= editableServiceDates.last)
            if (!current) TextButton(onClick = { anchor = today }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(if (period == ReportPeriod.YEAR) "回到今年" else "回到本月")
            } else if (today < calendar.endExclusive - 1) {
                ConnectedChoices(listOf(false, true), whole, { if (it) "完整期间" else "截至今天" }) { whole = it }
            }
        }
        if (!review) {
            Button(onClick = { navigate(Screen(Page.EDIT_BUDGET, period = selection)) }) { Text("新建预算") }
        }
        when {
            spending == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            review -> AnnualReview(ledger, spending)
            budgets.isEmpty() -> Text("尚未设置${if (period == ReportPeriod.MONTH) "月度" else "年度"}预算",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> budgets.forEach { budget ->
                BudgetCard(budget, state, spending.usage(budget, state.fx)) {
                    navigate(Screen(Page.EDIT_BUDGET, budget.id, period = selection))
                }
            }
        }
    }
}

@Composable
private fun BudgetCard(budget: Budget, state: LedgerState, usage: BudgetUsage, edit: () -> Unit) {
    val currency = state.fx.baseCurrency
    val remaining = usage.remaining?.setScale(currencyFractionDigits(currency), RoundingMode.HALF_UP)
    val over = remaining != null && remaining.signum() < 0
    val color = if (over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Surface(onClick = edit, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(budget.scopeName { state.categories[it]?.name }, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Icon(Icons.Rounded.Edit, "编辑预算", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DetailLine("预算金额", displayAmount(usage.limit, currency))
            DetailLine(if (budget.basis == BudgetBasis.PAID) "实付净额" else "摊销成本", usage.used.text(currency))
            if (remaining != null) {
                if (usage.limit.signum() > 0) {
                    val fraction = requireNotNull(usage.used).known.divide(usage.limit, MathContext.DECIMAL64).toFloat().coerceIn(0f, 1f)
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth(), color = color)
                }
                Text("${if (over) "超出" else "剩余"} ${displayAmount(remaining.abs(), currency)}",
                    style = MaterialTheme.typography.titleMedium.tabularNumbers(), color = color)
            }
        }
    }
}

@Composable
internal fun BudgetForm(state: LedgerState, id: String, initial: ReportPeriod, actions: LedgerActions, back: () -> Unit,
    saved: (ReportPeriod) -> Unit) {
    val existing = state.budgets[id]
    if (id.isNotEmpty() && existing == null) return EmptyPage("找不到预算")
    val key = rememberSaveable(id) { existing?.id ?: newId() }
    val baseline = rememberSaveable(key) { fingerprint(Json.encodeToString(existing to state.fx.switches)) }
    fun unchanged() = baseline == fingerprint(Json.encodeToString(existing to state.fx.switches))
    var period by rememberSaveable(key) { mutableStateOf(existing?.period ?: BudgetPeriod.entries.single { it.range == initial }) }
    var basis by rememberSaveable(key) { mutableStateOf(existing?.basis ?: BudgetBasis.PAID) }
    var scope by rememberSaveable(key) { mutableStateOf(existing?.category?.let { it.id ?: UNCATEGORIZED }.orEmpty()) }
    val currency = state.fx.baseCurrency
    val original = existing?.limit?.let(state.fx::inputBase).orEmpty()
    var amount by rememberSaveable(key) { mutableStateOf(original) }
    var deleting by rememberSaveable(key) { mutableStateOf(false) }
    var submitted by rememberSaveable(key) { mutableStateOf(false) }
    val errors = rememberFormErrors(key)
    val choices = listOf("", UNCATEGORIZED) + state.categories.values.sortedBy(SubscriptionCategory::name).map { it.id }
    val category = when (scope) {
        "" -> null
        UNCATEGORIZED -> BudgetCategory(null)
        else -> BudgetCategory(scope)
    }
    fun input(): Budget {
        val limit = if (amount == original && existing != null) existing.limit else state.money(amount, currency, null)
        return Budget(key, period, basis, limit, category)
    }
    val error = if (amount.isBlank()) "请输入预算金额" else inputError { input() }
    val scopeError = when {
        scope !in choices -> "分类已移除，请重新选择"
        state.budgets.values.any { it.id != key && it.period == period && it.category == category && it.basis == basis } ->
            "该周期、范围和统计方式已有预算"
        else -> null
    }
    GuardFormBack(key, actions.busy, back, period, basis, scope, amount)
    ScrollPage {
        FormGroup("预算周期") {
            ConnectedChoices(BudgetPeriod.entries, period, BudgetPeriod::label) { period = it }
            SelectField("预算范围", scope, choices, {
                when (it) {
                    "" -> "全部订阅"
                    UNCATEGORIZED -> "未分类"
                    else -> state.categories[it]?.displayName ?: "已移除的分类"
                }
            }) { scope = it }
        }
        FormGroup("统计方式") {
            ConnectedChoices(BudgetBasis.entries, basis, BudgetBasis::label) { basis = it }
            if (scopeError != null) SubscriptionFieldError(scopeError)
            TextField("预算金额（$currency）", amount, { amount = it }, KeyboardType.Decimal,
                error = error.takeIf { submitted }, modifier = errors.field("amount"))
        }
        if (existing != null) TextButton(enabled = !actions.busy, onClick = { deleting = true }) {
            Text("删除预算", color = MaterialTheme.colorScheme.error)
        }
        BindFormSave {
            if (!unchanged()) {
                actions.tell("预算或主币种已变更，请重新打开预算")
                return@BindFormSave
            }
            submitted = true
            if (scopeError != null || error != null) {
                errors.reveal("amount")
                return@BindFormSave
            }
            val value = input()
            actions.update(if (existing == null) "新建${period.label}预算" else "编辑${period.label}预算", done = { saved(period.range) }) {
                require(it.fx.switches == state.fx.switches) { "主币种已变更，请重新打开预算" }
                it.changeBudget(existing, value)
            }
        }
    }
    if (deleting && existing != null) ConfirmDialog("删除预算？",
        "${existing.scopeName { state.categories[it]?.name }} · ${existing.period.label}${existing.basis.label} · ${displayAmount(original.toBigDecimal(), currency)}",
        "删除", { deleting = false }, destructive = true) {
        deleting = false
        if (unchanged()) actions.update("删除${existing.period.label}预算", done = back) { it.changeBudget(existing, null) }
        else actions.tell("预算或主币种已变更，请重新打开预算")
    }
}

@Composable
private fun AnnualReview(ledger: CompiledLedger, data: SpendingReport) {
    val report = data.report
    val currency = report.baseCurrency
    if (data.totalPaid == null && data.totalAmortized == null && !report.hasLifetimeCosts &&
        report.unallocated.signum() == 0 && report.unallocatedUnknownCount == 0) {
        Text("本年度暂无支出记录", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("实付净额", style = MaterialTheme.typography.titleSmall)
            Text(data.totalPaid.text(currency), style = MaterialTheme.typography.headlineMedium.tabularNumbers())
            DetailLine("摊销成本", data.totalAmortized.text(currency))
            if (report.hasLifetimeCosts) DetailLine("终身权益", reportAmountText(report.lifetime, currency, report.lifetimeUnknownCount > 0))
            if (report.unallocated.signum() != 0 || report.unallocatedUnknownCount > 0) {
                DetailLine("待分摊", reportAmountText(report.unallocated, currency, report.unallocatedUnknownCount > 0))
            }
            if (report.coverageStart != null && report.coverageEndExclusive != null) {
                Text("${dateText(report.coverageStart)} 至 ${dateText(report.coverageEndExclusive - 1)}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    val categories = (data.paid.keys + data.amortized.keys).sortedWith(
        compareByDescending<String?> { data.paid[it]?.known }.thenByDescending { data.amortized[it]?.known })
    SpendingRows("分类支出", categories.map { id ->
        val name = if (id == null) "未分类" else SubscriptionCategory(id, ledger.categories.getValue(LedgerId(id)).name).displayName
        SpendingRow(name, data.paid[id].text(currency), data.amortized[id].text(currency))
    })
    SpendingRows("月度变化", data.months.filter { it.hasAmounts }.map { month ->
        SpendingRow("${LocalDate.ofEpochDay(month.startDay).monthValue} 月",
            if (month.hasCashRecords) reportAmountText(month.paid, currency, month.unknownCash) else "无记录",
            if (month.hasCostRecords) reportAmountText(month.amortized, currency, month.unknownCost) else "无记录")
    })
}

private data class SpendingRow(val name: String, val paid: String, val cost: String)

@Composable
private fun SpendingRows(title: String, rows: List<SpendingRow>) {
    if (rows.isEmpty()) return
    FormGroup {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxWidth < 300.dp * LocalDensity.current.fontScale
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Section(title) }
                    if (!compact) for (label in listOf("实付", "摊销")) {
                        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.End)
                    }
                }
                rows.forEachIndexed { index, row ->
                    if (index > 0) HorizontalDivider()
                    val group = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
                    if (compact) Column(group, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(row.name, style = MaterialTheme.typography.titleSmall)
                        DetailLine("实付", row.paid, mergeDescendants = false)
                        DetailLine("摊销", row.cost, mergeDescendants = false)
                    } else Row(group, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(row.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        for ((label, amount) in listOf("实付" to row.paid, "摊销" to row.cost)) {
                            Text(amount, Modifier.weight(1f).clearAndSetSemantics { contentDescription = "$label $amount" },
                                style = MaterialTheme.typography.bodyMedium.tabularNumbers(), textAlign = TextAlign.End)
                        }
                    }
                }
            }
        }
    }
}
