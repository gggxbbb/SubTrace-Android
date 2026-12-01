package icu.gxb.subtrace.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Report
import icu.gxb.subtrace.domain.ReportBucket
import icu.gxb.subtrace.domain.Reports
import java.io.IOException
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class ReportPeriod(val label: String) { MONTH("按月"), YEAR("按年"), CUSTOM("自定义") }

private enum class ReportExport(val title: String) {
    ITEMS("摊销明细"), PAYMENTS("实付流水"),
}

private data class ReportRange(val start: Long, val endExclusive: Long, val label: String)

private data class ReportPage(val report: Report, val difference: BigDecimal?)

@Composable
internal fun ReportScreen(state: LedgerState, actions: LedgerActions, today: Long, openSubscription: (String) -> Unit) {
    val context = LocalContext.current
    fun currency(amount: BigDecimal) = displayAmount(amount, state.fx.baseCurrency)
    var period by rememberSaveable { mutableStateOf(ReportPeriod.MONTH) }
    var selectedAnchor by rememberSaveable { mutableStateOf<Long?>(null) }
    var customStart by rememberSaveable { mutableLongStateOf(LocalDate.ofEpochDay(today).withDayOfMonth(1).toEpochDay()) }
    var customEnd by rememberSaveable { mutableLongStateOf(today) }
    val range = reportRange(period, selectedAnchor ?: today, customStart, customEnd)
    val customError = when {
        period != ReportPeriod.CUSTOM -> null
        customStart > customEnd -> "结束日期必须在开始日期当天或之后"
        customEnd > today -> "结束日期不能晚于今天"
        else -> null
    }
    val current by produceState<ReportPage?>(null, state, range, today, customError) {
        value = null
        if (customError == null) {
            value = withContext(Dispatchers.Default) {
                val report = Reports.calculate(state, range.start, range.endExclusive, today)
                val previous = previousRange(period, range)
                val previousTotal = Reports.calculate(state, previous.start, previous.endExclusive, today).totalAmortized
                val difference = if (previousTotal.signum() > 0) {
                    (report.totalAmortized - previousTotal).divide(previousTotal, MathContext.DECIMAL128)
                } else {
                    null
                }
                ReportPage(report, difference)
            }
        }
    }
    val page = current?.takeIf { it.report.startDay == range.start && it.report.endExclusive == range.endExclusive }

    var exportKind by rememberSaveable { mutableStateOf<ReportExport?>(null) }
    var exportStart by rememberSaveable { mutableLongStateOf(0L) }
    var exportEnd by rememberSaveable { mutableLongStateOf(0L) }
    val createFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val kind = exportKind
        exportKind = null
        if (uri != null && kind != null) {
            val start = exportStart
            val stop = exportEnd
            actions.run {
                val content = withContext(Dispatchers.Default) {
                    val report = page?.report?.takeIf { it.startDay == start && it.endExclusive == stop }
                        ?: Reports.calculate(state, start, stop, today)
                    when (kind) {
                        ReportExport.ITEMS -> Reports.itemsCsv(report)
                        ReportExport.PAYMENTS -> Reports.paymentsCsv(report)
                    }
                }
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(uri, "wt")
                        ?: throw IOException("无法打开导出文件")
                    output.bufferedWriter(Charsets.UTF_8).use { it.write(content) }
                }
                actions.tell("已导出${kind.title}")
            }
        }
    }
    val export: (ReportExport) -> Unit = { kind ->
        exportKind = kind
        exportStart = range.start
        exportEnd = range.endExclusive
        createFile.launch("SubTrace-${kind.title}-${dateText(range.start)}_${dateText(range.endExclusive - 1)}.csv")
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ReportPeriod.entries.forEachIndexed { index, choice ->
                        SegmentedButton(
                            selected = period == choice,
                            onClick = {
                                if (period != choice) {
                                    when (choice) {
                                        ReportPeriod.MONTH -> selectedAnchor = null
                                        ReportPeriod.YEAR -> if (period == ReportPeriod.CUSTOM) selectedAnchor = range.start
                                        ReportPeriod.CUSTOM -> {
                                            customStart = minOf(range.start, today)
                                            customEnd = minOf(range.endExclusive - 1, today)
                                        }
                                    }
                                    period = choice
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(index, ReportPeriod.entries.size),
                        ) { Text(choice.label) }
                    }
                }
            }
            item {
                if (period == ReportPeriod.CUSTOM) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        DateField("开始日期", customStart) { customStart = it }
                        DateField("结束日期（含当天）", customEnd) { customEnd = it }
                        if (customError != null) Text(customError, color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    val noun = if (period == ReportPeriod.MONTH) "月" else "年"
                    PeriodArrows(
                        label = range.label,
                        previousLabel = "上一${noun}",
                        nextLabel = "下一${noun}",
                        onPrevious = { selectedAnchor = shiftPeriod(range.start, period, -1) },
                        onNext = { selectedAnchor = shiftPeriod(range.start, period, 1) },
                    )
                }
            }

            if (page == null && customError == null) item {
                Box(Modifier.fillMaxWidth().height(96.dp)) { LoadingLedger() }
            }
            if (page != null && customError == null) {
                val report = page.report
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            DetailLine("摊销成本", currency(report.totalAmortized))
                            DetailLine("实付净额", currency(report.totalPaid))
                            if (report.unallocated.signum() > 0) DetailLine("其中待分摊", currency(report.unallocated))
                            DetailLine("日均摊销", currency(report.dailyAverage))
                            page.difference?.let { difference ->
                                val sign = if (difference.signum() > 0) "+" else ""
                                DetailLine("较上期", "$sign${percent(difference)}")
                            }
                        }
                    }
                }
                if (report.trend.any { it.amortized.signum() != 0 || it.paid.signum() != 0 }) item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Section("支出趋势")
                        ReportTrend(report.trend, report.baseCurrency)
                    }
                }
                if (report.categories.isNotEmpty()) {
                    item { Section("分类占比") }
                    items(report.categories, key = { "category:${it.name}" }) { category ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            DetailLine(category.name, "${currency(category.cost)} · ${percent(category.share)}")
                            LinearProgressIndicator(
                                progress = { category.share.toFloat().coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                item {
                    ReportTableHeader(ReportExport.ITEMS, !actions.busy && exportKind == null, export)
                    if (report.items.isEmpty()) ReportEmpty("本区间没有摊销记录")
                }
                items(report.items, key = { "item:${it.id}" }) { item ->
                    Column(modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "查看订阅详情") {
                        openSubscription(item.id)
                    }.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        DetailLine(item.name, currency(item.cost))
                        DetailLine(item.category, "日均 ${currency(item.daily)} · ${percent(item.share)}")
                        HorizontalDivider()
                    }
                }
                item {
                    ReportTableHeader(ReportExport.PAYMENTS, !actions.busy && exportKind == null, export)
                    if (report.payments.isEmpty()) ReportEmpty("本区间没有实付记录")
                }
                items(report.payments) { payment ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        DetailLine(payment.name, if (payment.amount == null) "金额待补录" else currency(payment.amountBase))
                        Text(
                            text = if (payment.amount != null && payment.currency != report.baseCurrency) {
                                "${dateText(payment.day)} · ${displayAmount(payment.amount, payment.currency)}"
                            } else {
                                dateText(payment.day)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportTableHeader(kind: ReportExport, enabled: Boolean, export: (ReportExport) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Section(kind.title)
        TextButton(onClick = { export(kind) }, enabled = enabled, modifier = Modifier.semantics {
            contentDescription = "导出${kind.title} CSV"
        }) { Text("导出 CSV") }
    }
}

@Composable
private fun ReportEmpty(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun PeriodArrows(
    label: String,
    previousLabel: String,
    nextLabel: String,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    previousEnabled: Boolean = true,
    nextEnabled: Boolean = true,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        IconButton(onClick = onPrevious, enabled = previousEnabled) { Icon(Icons.AutoMirrored.Filled.ArrowBack, previousLabel) }
        Text(label, style = MaterialTheme.typography.titleMedium)
        IconButton(onClick = onNext, enabled = nextEnabled) { Icon(Icons.AutoMirrored.Filled.ArrowForward, nextLabel) }
    }
}

@Composable
internal fun ReportTrend(trend: List<ReportBucket>, currencyCode: String) {
    if (trend.isEmpty()) return
    fun currency(amount: BigDecimal) = displayAmount(amount, currencyCode)
    var selected by remember(trend) { mutableStateOf(trend.indexOfLast { it.amortized.signum() != 0 || it.paid.signum() != 0 }.coerceAtLeast(0)) }
    val costs = MaterialTheme.colorScheme.primary
    val paid = MaterialTheme.colorScheme.tertiary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val selectedBackground = MaterialTheme.colorScheme.surfaceContainerHighest
    val chart = remember(trend) {
        val minimum = trend.minOf { minOf(it.amortized, it.paid) }.min(BigDecimal.ZERO)
        val maximum = trend.maxOf { maxOf(it.amortized, it.paid) }.max(BigDecimal.ZERO)
        val extent = (maximum - minimum).takeIf { it.signum() > 0 } ?: BigDecimal.ONE
        fun fraction(value: BigDecimal): Float = (maximum - value).divide(extent, MathContext.DECIMAL128).toFloat()
        ChartValues(fraction(BigDecimal.ZERO), trend.map { fraction(it.amortized) to fraction(it.paid) })
    }
    val bucket = trend[selected]
    Canvas(
        Modifier.fillMaxWidth().height(124.dp)
            .semantics {
                contentDescription = "摊销成本和实付净额趋势"
                stateDescription = "${bucket.label}，摊销 ${currency(bucket.amortized)}，实付 ${currency(bucket.paid)}"
                if (trend.size > 1) {
                    progressBarRangeInfo = ProgressBarRangeInfo(selected.toFloat(), 0f..trend.lastIndex.toFloat(), trend.size - 2)
                    setProgress { target ->
                        selected = target.roundToInt().coerceIn(trend.indices)
                        true
                    }
                }
            }.onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val step = when (event.key) {
                    Key.DirectionLeft -> -1
                    Key.DirectionRight -> 1
                    else -> return@onKeyEvent false
                }
                selected = (selected + step).coerceIn(trend.indices)
                true
            }.focusable()
            .pointerInput(trend) {
                detectTapGestures { tap ->
                    selected = (tap.x / size.width * trend.size).toInt().coerceIn(trend.indices)
                }
            },
    ) {
        val step = size.width / trend.size
        val gap = minOf(step * 0.12f, 3.dp.toPx())
        val barWidth = minOf((step - gap * 2) / 2, 16.dp.toPx())
        val zero = chart.zero * size.height
        drawRect(selectedBackground, Offset(selected * step, 0f), Size(step, size.height))
        drawLine(grid, Offset(0f, zero), Offset(size.width, zero), 1.dp.toPx())
        chart.values.forEachIndexed { index, (amortized, actual) ->
            val center = index * step + step / 2
            val amortizedY = amortized * size.height
            val paidY = actual * size.height
            drawRect(costs, Offset(center - barWidth, minOf(zero, amortizedY)), Size(barWidth, kotlin.math.abs(zero - amortizedY)))
            drawRect(paid, Offset(center, minOf(zero, paidY)), Size(barWidth, kotlin.math.abs(zero - paidY)))
        }
    }
    PeriodArrows(
        label = bucket.label,
        previousLabel = "上一个趋势时段",
        nextLabel = "下一个趋势时段",
        onPrevious = { selected-- },
        onNext = { selected++ },
        previousEnabled = selected > 0,
        nextEnabled = selected < trend.lastIndex,
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("摊销 ${currency(bucket.amortized)}", color = costs, style = MaterialTheme.typography.bodyMedium)
        Text("实付 ${currency(bucket.paid)}", color = paid, style = MaterialTheme.typography.bodyMedium)
    }
}

private data class ChartValues(val zero: Float, val values: List<Pair<Float, Float>>)

private fun reportRange(period: ReportPeriod, anchor: Long, customStart: Long, customEnd: Long): ReportRange {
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

private fun previousRange(period: ReportPeriod, current: ReportRange): ReportRange = when (period) {
    ReportPeriod.CUSTOM -> ReportRange(current.start - (current.endExclusive - current.start), current.start, "")
    else -> reportRange(period, shiftPeriod(current.start, period, -1), current.start, current.endExclusive - 1)
}

private fun shiftPeriod(anchor: Long, period: ReportPeriod, amount: Long): Long {
    val date = LocalDate.ofEpochDay(anchor)
    return when (period) {
        ReportPeriod.MONTH -> date.plusMonths(amount).toEpochDay()
        ReportPeriod.YEAR -> date.plusYears(amount).toEpochDay()
        ReportPeriod.CUSTOM -> anchor
    }
}

private fun percent(value: BigDecimal): String = "${decimalText(value.movePointRight(2))}%"
