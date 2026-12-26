package icu.gxb.subtrace.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Surface
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.nonInteractiveScrollbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Report
import icu.gxb.subtrace.domain.ReportBucket
import icu.gxb.subtrace.domain.ReportExpenseKind
import icu.gxb.subtrace.domain.ReportPreferences
import icu.gxb.subtrace.domain.Reports
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.CompiledReports
import icu.gxb.subtrace.domain.currencyFractionDigits
import icu.gxb.subtrace.platform.SubscriptionAvatar
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@kotlinx.serialization.Serializable
internal enum class ReportPeriod(val label: String) { MONTH("按月"), YEAR("按年"), CUSTOM("自定义") }

private enum class ReportExport(val title: String) {
    ITEMS("费用明细"), PAYMENTS("现金流水"),
}

private enum class ReportView(val label: String) {
    AMORTIZED("摊销"), PAID("实付"), TREND("趋势"),
}

internal data class ReportRange(val start: Long, val endExclusive: Long, val label: String)

internal fun reportAmountText(amount: BigDecimal, currency: String, incomplete: Boolean): String = when {
    !incomplete -> displayAmount(amount, currency)
    amount.signum() == 0 -> "金额未知"
    else -> "${displayAmount(amount, currency)}（另有未知金额）"
}

internal fun ReportRange.through(today: Long): ReportRange =
    if (today in start until endExclusive) copy(endExclusive = today + 1) else this

internal data class ReportPage(val report: Report, val difference: BigDecimal?, val paidDifference: BigDecimal?,
    val ledgerId: String, val revisionId: String?) {
    val paymentKeys: List<String> = buildList {
        val occurrences = mutableMapOf<Pair<Long, String>, Int>()
        for (payment in report.payments) {
            if (payment.factId != null) {
                add("cash-fact:${payment.factId}")
                continue
            }
            if (payment.refundOfPaymentId != null) {
                add("refund:${payment.refundOfPaymentId}")
                continue
            }
            if (payment.paymentId != null) {
                add("payment:${payment.paymentId}")
                continue
            }
            if (payment.bundleId != null) {
                add("purchase:${payment.bundleId}")
                continue
            }
            val group = payment.day to payment.name
            val occurrence = occurrences.getOrDefault(group, 0)
            add("legacy-payment:${payment.day}:$occurrence:${payment.name}")
            occurrences[group] = occurrence + 1
        }
    }
}

internal data class ReportRequest(val ledger: CompiledLedger, val period: ReportPeriod, val range: ReportRange, val today: Long = range.endExclusive - 1) {
    fun calculate(): ReportPage {
        val reports = CompiledReports(ledger, today)
        val report = reports.calculate(range.start, range.endExclusive)
        val previous = previousRange(period, range)
        val previousReport = reports.calculate(previous.start, previous.endExclusive)
        val covered = report.coveredDays == range.endExclusive - range.start &&
            previousReport.coveredDays == previous.endExclusive - previous.start
        fun change(current: BigDecimal, prior: BigDecimal, comparable: Boolean): BigDecimal? =
            if (covered && comparable && prior.signum() > 0) (current - prior).divide(prior, MathContext.DECIMAL128) else null
        val difference = change(report.totalAmortized, previousReport.totalAmortized,
            report.items.isNotEmpty() && previousReport.unknownCostCount == 0 && report.unknownCostCount == 0)
        val paidDifference = change(report.totalPaid, previousReport.totalPaid,
            report.payments.isNotEmpty() && previousReport.unknownCashCount == 0 && report.unknownCashCount == 0)
        return ReportPage(report, difference, paidDifference, ledger.facts.ledgerId.value, ledger.facts.head?.value)
    }
}

@Composable
internal fun ReportScreen(
    state: LedgerState, compiled: CompiledLedger, actions: LedgerActions, today: Long, pages: LedgerPageCache = remember { LedgerPageCache() },
    currentMonth: Boolean = false,
    onPreferencesChanged: (ReportPreferences) -> Unit = {},
    openPayment: (String) -> Unit = {},
    openBundle: (String) -> Unit = {},
    openCashFact: (String) -> Unit = {},
    openPlanning: ((Screen) -> Unit)? = null,
    openSubscription: (String) -> Unit,
) {
    val context = LocalContext.current
    val persisted = if (currentMonth) ReportPreferences() else state.presentation.reports
    var period by rememberSaveable { mutableStateOf(ReportPeriod.valueOf(persisted.period)) }
    var selectedAnchor by rememberSaveable { mutableStateOf<Long?>(null) }
    var customStart by rememberSaveable { mutableLongStateOf(persisted.customStartDay ?: LocalDate.ofEpochDay(today).withDayOfMonth(1).toEpochDay()) }
    var customEnd by rememberSaveable { mutableLongStateOf(persisted.customEndDay ?: today) }
    var wholePeriod by rememberSaveable { mutableStateOf(persisted.wholePeriod) }
    var view by rememberSaveable { mutableStateOf(ReportView.AMORTIZED) }
    fun preferencesChanged() {
        if (currentMonth || period == ReportPeriod.CUSTOM && customStart > customEnd) return
        val valid = persisted.takeIf { it.validInterval }
        onPreferencesChanged(ReportPreferences(period.name, wholePeriod,
            if (period == ReportPeriod.CUSTOM) customStart else valid?.customStartDay,
            if (period == ReportPeriod.CUSTOM) customEnd else valid?.customEndDay))
    }
    val calendarRange = reportRange(period, selectedAnchor ?: today, customStart, customEnd)
    val range = if (period == ReportPeriod.CUSTOM || wholePeriod) calendarRange else calendarRange.through(today)
    val currentRange = reportRange(period, today, customStart, customEnd)
    var trendDay by rememberSaveable(range.start, range.endExclusive) { mutableStateOf<Long?>(null) }
    val customError = when {
        period != ReportPeriod.CUSTOM -> null
        customStart > customEnd -> "结束日期必须在开始日期当天或之后"
        else -> null
    }
    val request = remember(compiled, period, range, today) { ReportRequest(compiled, period, range, today) }
    LaunchedEffect(pages, request, customError) {
        if (customError == null) pages.report.refresh(request, request::calculate)
    }
    val page = pages.report.current?.takeIf { it.ledgerId == compiled.facts.ledgerId.value &&
        it.report.startDay == range.start && it.report.endExclusive == range.endExclusive }
    var waitingForFirstPage by remember { mutableStateOf(false) }
    LaunchedEffect(page == null, customError) {
        waitingForFirstPage = false
        if (page == null && customError == null) {
            delay(150)
            waitingForFirstPage = true
        }
    }

    var exportKind by rememberSaveable { mutableStateOf<ReportExport?>(null) }
    var exportStart by rememberSaveable { mutableLongStateOf(0L) }
    var exportEnd by rememberSaveable { mutableLongStateOf(0L) }
    var exportToday by rememberSaveable { mutableLongStateOf(today) }
    var exportLedgerId by rememberSaveable { mutableStateOf("") }
    var exportRevisionId by rememberSaveable { mutableStateOf<String?>(null) }
    val createFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val kind = exportKind
        exportKind = null
        if (uri != null && kind != null) {
            val start = exportStart
            val stop = exportEnd
            actions.run {
                val content = withContext(Dispatchers.Default) {
                    val revision = requireNotNull(exportRevisionId) { "报表版本不存在" }
                    val source = if (compiled.facts.head?.value == revision) compiled else actions.store.compiledAt(revision)
                    require(source.facts.ledgerId.value == exportLedgerId) { "账本已更新，请重新导出报表" }
                    val report = CompiledReports(source, exportToday).calculate(start, stop)
                    when (kind) {
                        ReportExport.ITEMS -> Reports.itemsCsv(report)
                        ReportExport.PAYMENTS -> Reports.paymentsCsv(report)
                    }
                }
                writeDocument(context.contentResolver, uri, content)
                actions.tell("已导出${kind.title}")
            }
        }
    }
    val export: (ReportExport) -> Unit = export@{ kind ->
        val rendered = page ?: return@export
        exportKind = kind
        exportStart = range.start
        exportEnd = range.endExclusive
        exportToday = today
        exportLedgerId = rendered.ledgerId
        exportRevisionId = rendered.revisionId
        createFile.launch("SubTrace-${kind.title}-${dateText(range.start)}_${dateText(range.endExclusive - 1)}.csv")
    }

    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val wide = maxWidth >= 840.dp * scale
        val short = maxHeight < 320.dp * scale
        val listState = rememberLazyListState()
        val scrollbar = listState.scrollIndicatorState?.let { Modifier.nonInteractiveScrollbar(it, Orientation.Vertical) } ?: Modifier
        val horizontal = if (wide) 28.dp else 16.dp
        LazyColumn(
            state = listState,
            modifier = Modifier.widthIn(max = if (wide) 1080.dp else 720.dp).fillMaxWidth().then(scrollbar),
            contentPadding = PaddingValues(horizontal, 12.dp, horizontal, 12.dp + LocalLedgerBottomInset.current),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item {
                Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ConnectedChoices(ReportPeriod.entries, period, ReportPeriod::label, minChoiceWidth = 52.dp) { choice ->
                            when (choice) {
                                ReportPeriod.MONTH -> selectedAnchor = null
                                ReportPeriod.YEAR -> if (period == ReportPeriod.CUSTOM) selectedAnchor = range.start
                                ReportPeriod.CUSTOM -> if (persisted.customStartDay == null || persisted.customEndDay == null) {
                                    customStart = range.start
                                    customEnd = range.endExclusive - 1
                                }
                            }
                            period = choice
                            preferencesChanged()
                        }
                        if (period == ReportPeriod.CUSTOM) {
                            ReportDateFields(wide, customStart, customEnd, customError,
                                onStart = { customStart = it; preferencesChanged() },
                                onEnd = { customEnd = it; preferencesChanged() })
                            if (customError != null) TextButton(onClick = {
                                selectedAnchor = null
                                period = ReportPeriod.MONTH
                                wholePeriod = false
                                customStart = LocalDate.ofEpochDay(today).withDayOfMonth(1).toEpochDay()
                                customEnd = today
                                preferencesChanged()
                            }) { Text("回到本月") }
                        } else {
                            val noun = if (period == ReportPeriod.MONTH) "月" else "年"
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                PeriodArrows(
                                    label = range.label,
                                    previousLabel = "上一${noun}",
                                    nextLabel = "下一${noun}",
                                    onPrevious = { selectedAnchor = shiftPeriod(range.start, period, -1) },
                                    onNext = { selectedAnchor = shiftPeriod(range.start, period, 1) },
                                )
                                if (range.start != currentRange.start) {
                                    TextButton(onClick = { selectedAnchor = null }) {
                                        Text(if (period == ReportPeriod.MONTH) "回到本月" else "回到今年")
                                    }
                                }
                                if (today in calendarRange.start until calendarRange.endExclusive - 1) {
                                    ConnectedChoices(listOf(false, true), wholePeriod, { whole ->
                                        if (whole) "完整期间" else "截至今天"
                                    }, minChoiceWidth = 76.dp) { wholePeriod = it; preferencesChanged() }
                                }
                            }
                        }
                    }
                }
            }
            item {
                PrimaryTabRow(selectedTabIndex = view.ordinal, modifier = Modifier.padding(vertical = 8.dp)) {
                    ReportView.entries.forEach { item ->
                        Tab(selected = view == item, onClick = {
                            view = item
                            if (short && customError == null) listState.requestScrollToItem(1)
                        }, text = { Text(item.label) })
                    }
                }
            }

            if (page == null && waitingForFirstPage && customError == null) item {
                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            }
            if (page != null && customError == null) {
                val report = page.report
                item { ReportTotals(page, Modifier.fillMaxWidth(), today, view) }
                if (openPlanning != null) item {
                    val anchor = if (today in range.start until range.endExclusive) today else range.start
                    val selection = SpendingPeriod(if (period == ReportPeriod.YEAR) period else ReportPeriod.MONTH, anchor, wholePeriod)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        TextButton(onClick = { openPlanning(Screen(Page.BUDGETS, period = selection)) }) { Text("预算") }
                        TextButton(onClick = { openPlanning(Screen(Page.YEAR_REVIEW, period = selection.copy(period = ReportPeriod.YEAR))) }) {
                            Text("年度回顾")
                        }
                    }
                }
                if (view == ReportView.TREND) {
                    item {
                        if (report.trend.any(ReportBucket::hasAmounts)) {
                            ReportChart(report, Modifier.fillMaxWidth(), today, trendDay) { trendDay = it }
                        } else {
                            ReportEmpty("本区间没有支出趋势")
                        }
                    }
                }
                if (view == ReportView.AMORTIZED) {
                    amortizedDetails(report, state, !actions.busy && exportKind == null, export, openSubscription)
                }
                if (view == ReportView.PAID) {
                    paidDetails(page, !actions.busy && exportKind == null, export, openPayment, openBundle, openCashFact, openSubscription)
                }
            }
        }
    }
}

private fun LazyListScope.amortizedDetails(
    report: Report,
    state: LedgerState,
    exportEnabled: Boolean,
    export: (ReportExport) -> Unit,
    openSubscription: (String) -> Unit,
) {
    fun currency(amount: BigDecimal, unknown: Int = 0) = reportAmountText(amount, report.baseCurrency, unknown > 0)
    if (report.services.isNotEmpty()) {
        item { ReportSectionTitle("服务日期") }
        itemsIndexed(report.services) { index, service ->
            SegmentedListItem(onClick = { openSubscription(service.subscriptionId) },
                shapes = ListItemDefaults.segmentedShapes(index, report.services.size),
                supportingContent = { Text(service.intervalText()) }) { Text(service.name) }
        }
    }
    if (report.categories.isNotEmpty()) {
        item {
            ReportSectionTitle(when {
                report.categories.first().share == null -> "分类净摊销（占比不适用）"
                report.unknownCostCount > 0 -> "分类占比（已知部分）"
                else -> "分类占比"
            })
        }
        items(report.categories, key = { "category:${it.id ?: "@uncategorized"}" }) { category ->
            val motion = MaterialTheme.motionScheme
            Surface(
                modifier = Modifier.animateItem(motion.fastEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec()),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val share = category.share
                    if (share == null) {
                        DetailLine(category.name, currency(category.cost, category.unknownCount))
                    } else {
                        DetailLine(category.name, "${currency(category.cost, category.unknownCount)} · ${percent(share)}")
                        val progress = animateFloatAsState(share.toFloat(), motion.defaultSpatialSpec(), label = "分类占比")
                        LinearProgressIndicator(progress = { progress.value.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
    item {
        if (report.items.isNotEmpty()) ReportTableHeader(ReportExport.ITEMS, exportEnabled, export)
    }
    itemsIndexed(report.items, key = { _, item -> "item:${item.id.length}:${item.id}:${item.kind}:${item.planId ?: item.planName.orEmpty()}" }) { index, item ->
        val motion = MaterialTheme.motionScheme
        SegmentedListItem(
            onClick = { if (item.id.isNotEmpty()) openSubscription(item.id) },
            shapes = ListItemDefaults.segmentedShapes(index, report.items.size),
            modifier = Modifier.animateItem(motion.fastEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec()),
            leadingContent = state.subscriptions[item.id]?.let { { SubscriptionAvatar(it) } },
            supportingContent = {
                Text(item.supportingText(report), style = MaterialTheme.typography.bodyMedium.tabularNumbers())
            },
        ) { DetailLine(item.name, currency(item.cost, item.unknownCount), mergeDescendants = false) }
    }
    val combined = report.serviceDaily.filter { total -> report.items.count { it.id == total.subscriptionId && it.kind == ReportExpenseKind.SERVICE } > 1 }
    if (combined.isNotEmpty()) {
        item { ReportSectionTitle("订阅服务日均") }
        items(combined, key = { "service-daily:${it.subscriptionId}" }) { row ->
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Box(Modifier.fillMaxWidth().padding(12.dp)) {
                    DetailLine("${row.name} · ${row.days?.let { "$it 天" } ?: "服务日数未知"}", row.daily?.let { currency(it) } ?: "—")
                }
            }
        }
    }
}

private fun LazyListScope.paidDetails(
    page: ReportPage,
    exportEnabled: Boolean,
    export: (ReportExport) -> Unit,
    openPayment: (String) -> Unit,
    openBundle: (String) -> Unit,
    openCashFact: (String) -> Unit,
    openSubscription: (String) -> Unit,
) {
    val report = page.report
    fun currency(amount: BigDecimal, unknown: Int = 0) = reportAmountText(amount, report.baseCurrency, unknown > 0)
    item {
        if (report.payments.isNotEmpty()) ReportTableHeader(ReportExport.PAYMENTS, exportEnabled, export)
    }
    itemsIndexed(report.payments, key = { index, _ -> page.paymentKeys[index] }) { index, payment ->
        val motion = MaterialTheme.motionScheme
        SegmentedListItem(
            onClick = {
                payment.paymentId?.let(openPayment) ?: payment.bundleId?.let(openBundle) ?: payment.factId?.let(openCashFact)
            },
            shapes = ListItemDefaults.segmentedShapes(index, report.payments.size),
            modifier = Modifier.animateItem(motion.fastEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec()),
            trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) },
            supportingContent = {
                Text(
                    text = payment.supportingText(report),
                    style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        ) {
            DetailLine(payment.name, currency(payment.amountBase, payment.unknownCount), mergeDescendants = false)
        }
    }
    if (report.lifetimeItems.isNotEmpty()) {
        item { ReportTableHeader(ReportExport.ITEMS, exportEnabled, export, "终身费用") }
        itemsIndexed(report.lifetimeItems, key = { _, row -> "lifetime:${row.id}:${row.planId ?: row.planName.orEmpty()}" }) { index, row ->
            SegmentedListItem(onClick = { if (row.id.isNotEmpty()) openSubscription(row.id) },
                shapes = ListItemDefaults.segmentedShapes(index, report.lifetimeItems.size)) {
                DetailLine(row.name, currency(row.cost, row.unknownCount))
            }
        }
    }
}

@Composable
private fun ReportTotals(page: ReportPage, modifier: Modifier, today: Long, view: ReportView) {
    val report = page.report
    fun currency(amount: BigDecimal, unknown: Int = 0) = reportAmountText(amount, report.baseCurrency, unknown > 0)
    val color = MaterialTheme.colorScheme
    val costLabel = if (report.endExclusive > today + 1) "完整期间已记录摊销" else "已记录摊销"
    val hasCost = report.items.isNotEmpty() || report.unknownCostCount > 0
    val hasPaid = report.payments.isNotEmpty()
    val costAmount = currency(report.totalAmortized, report.unknownCostCount)
    val paidAmount = currency(report.totalPaid, report.unknownCashCount)
    @Composable
    fun primaryAmount(label: String, value: BigDecimal, unknown: Int) {
        val onlyUnknown = unknown > 0 && value.signum() == 0
        AmountFigure(label, if (onlyUnknown) "金额未知" else currency(value),
            annotation = if (unknown > 0 && !onlyUnknown) "另有未知金额" else null, showAsStatus = onlyUnknown)
    }
    Surface(modifier, shape = MaterialTheme.shapes.extraLarge,
        color = if (view == ReportView.PAID) color.tertiaryContainer else color.primaryContainer,
        contentColor = if (view == ReportView.PAID) color.onTertiaryContainer else color.onPrimaryContainer) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${dateText(report.startDay)} 至 ${dateText(report.endExclusive - 1)}",
                style = MaterialTheme.typography.labelLarge)
            val paidFirst = view == ReportView.PAID || view == ReportView.TREND && !hasCost
            if (paidFirst) {
                if (hasPaid) primaryAmount("已记录实付", report.totalPaid, report.unknownCashCount)
                else Text("本区间没有实付记录", style = MaterialTheme.typography.bodyLarge)
            } else {
                if (hasCost) primaryAmount(costLabel, report.totalAmortized, report.unknownCostCount)
                else Text("本区间没有摊销记录", style = MaterialTheme.typography.bodyLarge)
            }
            (if (paidFirst) page.paidDifference else page.difference)?.let { change ->
                SummaryValue("较上期同期", (if (change.signum() > 0) "+" else "") + percent(change))
            }
            if (paidFirst && hasCost) SummaryValue(costLabel, costAmount)
            if (!paidFirst && hasPaid) SummaryValue("已记录实付", paidAmount)
            if (report.coveredDays < report.endExclusive - report.startDay) {
                DetailLine("账本覆盖", when (report.coveredDays) {
                    0L -> "期间无账本记录"
                    1L -> "${dateText(requireNotNull(report.coverageStart))} · 1 天"
                    else -> "${dateText(requireNotNull(report.coverageStart))} 至 ${dateText(requireNotNull(report.coverageEndExclusive) - 1)} · ${report.coveredDays} 天"
                })
            }
            if (hasCost) {
                SummaryValue("日均摊销", if (report.unknownCostCount == 0 && report.coveredDays > 0) currency(report.dailyAverage) else "日均未知")
            }
            if (report.hasLifetimeCosts) SummaryValue("终身费用", currency(report.lifetime, report.lifetimeUnknownCount))
            if (report.unallocated.signum() > 0 || report.unallocatedUnknownCount > 0) SummaryValue("其中待分摊", currency(report.unallocated, report.unallocatedUnknownCount))
            if (report.unknownCashCount > 0) SummaryValue("未知现金流水", "${report.unknownCashCount} 笔")
            if (report.unknownCostCount > 0) SummaryValue("未知权益或费用", "${report.unknownCostCount} 项")
            if (report.unknownExchangeCount > 0) SummaryValue("缺少汇率依据", "${report.unknownExchangeCount} 项")
            if (report.unknownAllocationCount > 0) SummaryValue("分摊归属未确定", "${report.unknownAllocationCount} 项")
        }
    }
}

@Composable
private fun ReportDateFields(wide: Boolean, start: Long, end: Long, error: String?, onStart: (Long) -> Unit, onEnd: (Long) -> Unit) {
    if (wide) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DateField("开始日期", start, modifier = Modifier.weight(1f), change = onStart)
            DateField("结束日期（含当天）", end, error = error, modifier = Modifier.weight(1f), change = onEnd)
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DateField("开始日期", start, change = onStart)
            DateField("结束日期（含当天）", end, error = error, change = onEnd)
        }
    }
}

@Composable
private fun ReportSectionTitle(title: String) {
    Box(Modifier.padding(start = 4.dp, top = 12.dp, bottom = 4.dp)) { Section(title) }
}

@Composable
private fun ReportChart(report: Report, modifier: Modifier, today: Long, selectedDay: Long?, onSelect: (Long) -> Unit) {
    Surface(modifier, shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Section("支出趋势")
            ReportTrend(report.trend, report.baseCurrency, today, selectedDay, onSelect)
        }
    }
}

@Composable
private fun ReportTableHeader(kind: ReportExport, enabled: Boolean, export: (ReportExport) -> Unit, title: String = kind.title) {
    FlowRow(Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp),
        itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Section(title)
        TextButton(onClick = { export(kind) }, enabled = enabled, modifier = Modifier.semantics {
            contentDescription = "导出${kind.title} CSV"
        }) { Text("导出${kind.title}") }
    }
}

@Composable
private fun ReportEmpty(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun PeriodArrows(
    label: String,
    previousLabel: String,
    nextLabel: String,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    previousEnabled: Boolean = true,
    nextEnabled: Boolean = true,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        IconButton(onClick = onPrevious, enabled = previousEnabled) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, previousLabel) }
        Text(label, Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        IconButton(onClick = onNext, enabled = nextEnabled) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, nextLabel) }
    }
}

internal fun trendIndex(trend: List<ReportBucket>, today: Long, selectedDay: Long?): Int {
    val range = trend.first().startDay until trend.last().endExclusive
    val day = selectedDay?.takeIf { it in range } ?: today
    if (day in range) return trend.indexOfFirst { day < it.endExclusive }
    if (day < range.first) return trend.indexOfFirst(ReportBucket::hasAmounts).coerceAtLeast(0)
    return trend.indexOfLast(ReportBucket::hasAmounts).takeIf { it >= 0 } ?: trend.lastIndex
}

@Composable
internal fun ReportTrend(trend: List<ReportBucket>, currencyCode: String, today: Long, selectedDay: Long?, onSelect: (Long) -> Unit) {
    if (trend.isEmpty()) return
    fun currency(amount: BigDecimal) = displayAmount(amount, currencyCode)
    val selected = trendIndex(trend, today, selectedDay)
    val bucket = trend[selected]
    val paidText = if (bucket.hasCashRecords) reportAmountText(bucket.paid, currencyCode, bucket.unknownCash) else "无记录"
    val costText = if (bucket.hasCostRecords) reportAmountText(bucket.amortized, currencyCode, bucket.unknownCost) else "无记录"
    if (trend.size == 1 && bucket.amortized.signum() == 0 && bucket.paid.signum() == 0) {
        SummaryValue("实付", paidText)
        SummaryValue("摊销", costText)
        return
    }
    fun select(index: Int) = onSelect(trend[index].startDay)
    val handleSelect by rememberUpdatedState(onSelect)
    val currentSelected by rememberUpdatedState(selected)
    val haptics = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val highlight = animateFloatAsState((selected + 0.5f) / trend.size, MaterialTheme.motionScheme.fastSpatialSpec(), label = "趋势时段")
    var focused by remember { mutableStateOf(false) }
    val paid = remember(trend, currencyCode) { TrendScale(trend.map(ReportBucket::paid), currencyCode) }
    val amortized = remember(trend, currencyCode) { TrendScale(trend.map(ReportBucket::amortized), currencyCode) }
    val axisStyle = MaterialTheme.typography.labelSmall
    val measurer = rememberTextMeasurer()
    val axisSizes = listOf(paid.topLabel, paid.bottomLabel, amortized.topLabel, amortized.bottomLabel, currency(BigDecimal.ZERO))
        .map { measurer.measure(it, style = axisStyle, maxLines = 1).size }
    val (labelWidth, labelHeight) = with(LocalDensity.current) {
        axisSizes.maxOf { it.width }.toDp() to axisSizes.maxOf { it.height }.toDp()
    }
    fun indexAt(x: Float, width: Int): Int {
        val fraction = if (rtl) 1f - x / width else x / width
        return (fraction * trend.size).toInt().coerceIn(trend.indices)
    }
    val plotInput = Modifier.pointerInput(trend, rtl, haptics) {
        detectTapGestures { tap ->
            val index = indexAt(tap.x, size.width)
            if (index != currentSelected) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                handleSelect(trend[index].startDay)
            }
        }
    }.pointerInput(trend, rtl, haptics) {
        var lastIndex = currentSelected
        fun inspect(x: Float) {
            val index = indexAt(x, size.width)
            if (index != lastIndex) {
                lastIndex = index
                handleSelect(trend[index].startDay)
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
        detectHorizontalDragGestures(
            onDragStart = { lastIndex = currentSelected; inspect(it.x) },
            onHorizontalDrag = { change, _ -> change.consume(); inspect(change.position.x) },
        )
    }
    BoxWithConstraints(
        Modifier.fillMaxWidth()
            .semantics {
                contentDescription = "摊销成本和实付净额趋势"
                stateDescription = "${bucket.label}，摊销 $costText，实付 $paidText"
                if (trend.size > 1) {
                    progressBarRangeInfo = ProgressBarRangeInfo(selected.toFloat(), 0f..trend.lastIndex.toFloat(), trend.size - 2)
                    setProgress { target ->
                        select(target.roundToInt().coerceIn(trend.indices))
                        true
                    }
                }
            }.onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val step = when (event.key) {
                    Key.DirectionLeft -> if (rtl) 1 else -1
                    Key.DirectionRight -> if (rtl) -1 else 1
                    else -> return@onKeyEvent false
                }
                select((selected + step).coerceIn(trend.indices))
                true
            }.onFocusChanged { focused = it.isFocused }.focusable(),
    ) {
        val axisWidth = minOf(labelWidth + 8.dp, maxWidth * 0.4f)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TrendPanel("实付净额", paidText, paid, MaterialTheme.colorScheme.tertiary, axisWidth,
                labelHeight, selected, highlight, focused, plotInput.testTag("trend-paid"))
            TrendPanel("摊销成本", costText, amortized, MaterialTheme.colorScheme.primary, axisWidth,
                labelHeight, selected, highlight, focused, plotInput.testTag("trend-amortized"))
            val days = bucket.coveredDays
            if (bucket.endExclusive - bucket.startDay > 1) {
                val dailyCost = if (bucket.unknownCost || days == 0L || !bucket.hasCostRecords) "—" else currency(bucket.amortized.divide(days.toBigDecimal(), MathContext.DECIMAL128))
                val dailyCash = if (bucket.unknownCash || days == 0L || !bucket.hasCashRecords) "—" else currency(bucket.paid.divide(days.toBigDecimal(), MathContext.DECIMAL128))
                Text("有效 $days 天 · 日均摊销 $dailyCost · 日均实付 $dailyCash", style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth().padding(start = axisWidth), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(trend.first().label, Modifier.weight(1f), style = axisStyle)
                if (trend.size > 1) {
                    Text(trend.last().label, Modifier.weight(1f), style = axisStyle, textAlign = TextAlign.End)
                }
            }
        }
    }
    PeriodArrows(
        label = bucket.label,
        previousLabel = "上一个趋势时段",
        nextLabel = "下一个趋势时段",
        onPrevious = { select(selected - 1) },
        onNext = { select(selected + 1) },
        previousEnabled = selected > 0,
        nextEnabled = selected < trend.lastIndex,
    )
}

@Composable
private fun TrendPanel(
    title: String,
    selectedAmount: String,
    scale: TrendScale,
    color: Color,
    axisWidth: Dp,
    labelHeight: Dp,
    selected: Int,
    highlight: State<Float>,
    focused: Boolean,
    plotInput: Modifier,
) {
    val motion = MaterialTheme.motionScheme
    val bars = scale.positions.map { animateFloatAsState(it, motion.defaultSpatialSpec(), label = title) }
    val grid = MaterialTheme.colorScheme.outlineVariant
    val focusOutline = MaterialTheme.colorScheme.outline
    val selectedBackground = MaterialTheme.colorScheme.surfaceContainerHighest
    val height = maxOf(76.dp, labelHeight * 3)
    val tickSpacing = labelHeight / (height - labelHeight)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column(Modifier.fillMaxWidth()) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(selectedAmount, style = MaterialTheme.typography.titleSmall.tabularNumbers(), color = color)
        }
        Row(Modifier.fillMaxWidth()) {
            Box(Modifier.width(axisWidth).height(height).padding(end = 8.dp)) {
                if (scale.topLabel != scale.bottomLabel) {
                    TrendTick(scale.topLabel, Modifier.align(Alignment.TopEnd))
                }
                if (scale.zero > tickSpacing && scale.zero < 1f - tickSpacing) {
                    TrendTick(scale.zeroLabel, Modifier.align(BiasAlignment(1f, scale.zero * 2f - 1f)))
                }
                TrendTick(scale.bottomLabel, Modifier.align(Alignment.BottomEnd))
            }
            Canvas(Modifier.weight(1f).height(height).then(plotInput)) {
                fun x(fraction: Float) = (if (rtl) 1f - fraction else fraction) * size.width
                val step = size.width / bars.size
                val barWidth = minOf(step * 0.65f, 16.dp.toPx())
                val inset = labelHeight.toPx() / 2
                val plotHeight = size.height - inset * 2
                val zero = inset + scale.zero * plotHeight
                val selectedX = (x(highlight.value) - step / 2).coerceIn(0f, size.width - step)
                val selectionSize = Size(step, size.height)
                val corner = CornerRadius(minOf(step / 2, 8.dp.toPx()))
                drawRoundRect(selectedBackground, Offset(selectedX, 0f), selectionSize, corner)
                if (focused) {
                    drawRoundRect(focusOutline, Offset(selectedX, 0f), selectionSize, corner, style = Stroke(1.dp.toPx()))
                }
                if (scale.zero != 0f && scale.topLabel != scale.bottomLabel) {
                    drawLine(grid.copy(alpha = 0.55f), Offset(0f, inset), Offset(size.width, inset), 1.dp.toPx())
                }
                if (scale.zero != 1f) {
                    val bottom = size.height - inset
                    drawLine(grid.copy(alpha = 0.55f), Offset(0f, bottom), Offset(size.width, bottom), 1.dp.toPx())
                }
                drawLine(grid, Offset(0f, zero), Offset(size.width, zero), 1.dp.toPx())
                bars.forEachIndexed { index, position ->
                    val center = x((index + 0.5f) / bars.size)
                    val y = inset + position.value.coerceIn(0f, 1f) * plotHeight
                    val barColor = if (index == selected) color else color.copy(alpha = 0.42f)
                    drawRoundRect(barColor, Offset(center - barWidth / 2, minOf(zero, y)), Size(barWidth, abs(zero - y)),
                        CornerRadius(barWidth * 0.25f))
                }
            }
        }
    }
}

@Composable
private fun TrendTick(label: String, modifier: Modifier) {
    Text(label, modifier, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

private class TrendScale(amounts: List<BigDecimal>, currencyCode: String) {
    private val digits = currencyFractionDigits(currencyCode)
    private val minimum = amounts.min().min(BigDecimal.ZERO).setScale(digits, RoundingMode.FLOOR)
    private val maximum = amounts.max().max(BigDecimal.ZERO).setScale(digits, RoundingMode.CEILING)
    private val extent = maximum - minimum
    val topLabel = displayAmount(maximum, currencyCode)
    val bottomLabel = displayAmount(minimum, currencyCode)
    val zeroLabel = displayAmount(BigDecimal.ZERO, currencyCode)
    val zero = position(BigDecimal.ZERO)
    val positions = amounts.map(::position)

    private fun position(amount: BigDecimal): Float = if (extent.signum() == 0) 1f
        else (maximum - amount).divide(extent, MathContext.DECIMAL128).toFloat()
}

internal fun reportRange(period: ReportPeriod, anchor: Long, customStart: Long, customEnd: Long): ReportRange {
    val date = LocalDate.ofEpochDay(anchor)
    return when (period) {
        ReportPeriod.MONTH -> {
            val month = YearMonth.from(date)
            ReportRange(month.atDay(1).toEpochDay(), month.plusMonths(1).atDay(1).toEpochDay(), "${month.year} 年 ${month.monthValue} 月")
        }
        ReportPeriod.YEAR -> {
            val start = date.withDayOfYear(1)
            ReportRange(start.toEpochDay(), start.plusYears(1).toEpochDay(), "${start.year} 年")
        }
        ReportPeriod.CUSTOM -> ReportRange(customStart, customEnd + 1, "")
    }
}

internal fun previousRange(period: ReportPeriod, current: ReportRange): ReportRange = when (period) {
    ReportPeriod.CUSTOM -> ReportRange(current.start - (current.endExclusive - current.start), current.start, "")
    else -> {
        val previous = reportRange(period, shiftPeriod(current.start, period, -1), current.start, current.endExclusive - 1)
        val full = reportRange(period, current.start, current.start, current.endExclusive - 1)
        if (current.endExclusive == full.endExclusive) previous else
            previous.copy(endExclusive = shiftPeriod(current.endExclusive - 1, period, -1) + 1)
    }
}

internal fun shiftPeriod(anchor: Long, period: ReportPeriod, amount: Long): Long {
    val date = LocalDate.ofEpochDay(anchor)
    return when (period) {
        ReportPeriod.MONTH -> date.plusMonths(amount).toEpochDay()
        ReportPeriod.YEAR -> date.plusYears(amount).toEpochDay()
        ReportPeriod.CUSTOM -> anchor
    }
}

private fun percent(value: BigDecimal): String = "${decimalText(value.movePointRight(2))}%"
