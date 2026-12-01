package icu.gxb.subtrace.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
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
import androidx.compose.ui.text.style.TextAlign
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
import icu.gxb.subtrace.platform.SubscriptionAvatar
import java.io.IOException
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal enum class ReportPeriod(val label: String) { MONTH("按月"), YEAR("按年"), CUSTOM("自定义") }

private enum class ReportExport(val title: String) {
    ITEMS("摊销明细"), PAYMENTS("实付流水"),
}

internal data class ReportRange(val start: Long, val endExclusive: Long, val label: String)

internal data class ReportPage(val report: Report, val difference: BigDecimal?) {
    val paymentKeys: List<String> = buildList {
        val occurrences = mutableMapOf<Pair<Long, String>, Int>()
        for (payment in report.payments) {
            val group = payment.day to payment.name
            val occurrence = occurrences.getOrDefault(group, 0)
            add("payment:${payment.day}:$occurrence:${payment.name}")
            occurrences[group] = occurrence + 1
        }
    }
}

internal data class ReportRequest(val state: LedgerState, val period: ReportPeriod, val range: ReportRange) {
    fun calculate(): ReportPage {
        val report = Reports.calculate(state, range.start, range.endExclusive)
        val previous = previousRange(period, range)
        val previousTotal = Reports.calculate(state, previous.start, previous.endExclusive).totalAmortized
        val difference = if (previousTotal.signum() > 0) {
            (report.totalAmortized - previousTotal).divide(previousTotal, MathContext.DECIMAL128)
        } else null
        return ReportPage(report, difference)
    }
}

@Composable
internal fun ReportScreen(
    state: LedgerState, actions: LedgerActions, today: Long, pages: LedgerPageCache = remember { LedgerPageCache() },
    onPeriodLabel: (String) -> Unit = {}, openSubscription: (String) -> Unit,
) {
    val context = LocalContext.current
    var period by rememberSaveable { mutableStateOf(ReportPeriod.MONTH) }
    var selectedAnchor by rememberSaveable { mutableStateOf<Long?>(null) }
    var customStart by rememberSaveable { mutableLongStateOf(LocalDate.ofEpochDay(today).withDayOfMonth(1).toEpochDay()) }
    var customEnd by rememberSaveable { mutableLongStateOf(today) }
    val range = reportRange(period, selectedAnchor ?: today, customStart, customEnd)
    var trendDay by rememberSaveable(range.start, range.endExclusive) { mutableStateOf<Long?>(null) }
    val customError = when {
        period != ReportPeriod.CUSTOM -> null
        customStart > customEnd -> "结束日期必须在开始日期当天或之后"
        customEnd > today -> "结束日期不能晚于今天"
        else -> null
    }
    val request = remember(state, period, range) { ReportRequest(state, period, range) }
    LaunchedEffect(pages, request, customError) {
        if (customError == null) pages.report.refresh(request, request::calculate)
    }
    val page = pages.report.current
    var waitingForFirstPage by remember { mutableStateOf(false) }
    LaunchedEffect(page == null, customError) {
        waitingForFirstPage = false
        if (page == null && customError == null) {
            delay(150)
            waitingForFirstPage = true
        }
    }
    val title = range.label.ifEmpty { "${dateText(customStart)} 至 ${dateText(customEnd)}" }
    LaunchedEffect(title) { onPeriodLabel(title) }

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
                    val report = Reports.calculate(state, start, stop)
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

    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 840.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val listState = rememberLazyListState()
        val motion = MaterialTheme.motionScheme
        val scrollbar = listState.scrollIndicatorState?.let { Modifier.nonInteractiveScrollbar(it, Orientation.Vertical) } ?: Modifier
        val horizontal = if (wide) 28.dp else 16.dp
        LazyColumn(
            state = listState,
            modifier = Modifier.widthIn(max = if (wide) 1080.dp else 720.dp).fillMaxWidth().then(scrollbar),
            contentPadding = PaddingValues(horizontal, 12.dp, horizontal, 12.dp + LocalLedgerBottomInset.current),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item {
                ConnectedChoices(ReportPeriod.entries, period, ReportPeriod::label) { choice ->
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

            if (page == null && waitingForFirstPage && customError == null) item {
                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            }
            if (page != null && customError == null) {
                val report = page.report
                fun currency(amount: BigDecimal) = displayAmount(amount, report.baseCurrency)
                val hasTrend = report.trend.any(ReportBucket::hasAmounts)
                if (wide && hasTrend) {
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            ReportTotals(page, Modifier.weight(0.9f))
                            ReportChart(report, Modifier.weight(1.1f), today, trendDay) { trendDay = it }
                        }
                    }
                } else {
                    item { ReportTotals(page, Modifier.fillMaxWidth()) }
                    if (hasTrend) item { ReportChart(report, Modifier.fillMaxWidth(), today, trendDay) { trendDay = it } }
                }
                if (report.categories.isNotEmpty()) {
                    item { Box(Modifier.padding(top = 12.dp)) { Section("分类占比") } }
                    items(report.categories, key = { "category:${it.name}" }) { category ->
                        val share = animateFloatAsState(category.share.toFloat().coerceIn(0f, 1f), motion.defaultSpatialSpec(), label = "分类占比")
                        Column(Modifier.animateItem(motion.fastEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec())
                            .padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            DetailLine(category.name, "${currency(category.cost)} · ${percent(category.share)}")
                            LinearProgressIndicator(
                                progress = { share.value.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                item {
                    ReportTableHeader(ReportExport.ITEMS, !actions.busy && exportKind == null, export)
                    if (report.items.isEmpty()) ReportEmpty("本区间没有摊销记录")
                }
                itemsIndexed(report.items, key = { _, item -> "item:${item.id}" }) { index, item ->
                    SegmentedListItem(
                        onClick = { openSubscription(item.id) }, shapes = ListItemDefaults.segmentedShapes(index, report.items.size),
                        modifier = Modifier.animateItem(motion.fastEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec()),
                        leadingContent = state.subscriptions[item.id]?.let { { SubscriptionAvatar(it) } },
                        supportingContent = { Text("${item.category} · 日均 ${currency(item.daily)} · ${percent(item.share)}") },
                    ) { DetailLine(item.name, currency(item.cost)) }
                }
                item {
                    ReportTableHeader(ReportExport.PAYMENTS, !actions.busy && exportKind == null, export)
                    if (report.payments.isEmpty()) ReportEmpty("本区间没有实付记录")
                }
                itemsIndexed(report.payments, key = { index, _ -> page.paymentKeys[index] }) { index, payment ->
                    SegmentedListItem(
                        shapes = ListItemDefaults.segmentedShapes(index, report.payments.size),
                        modifier = Modifier.animateItem(motion.fastEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec()),
                        supportingContent = {
                            Text(
                                text = if (payment.amount != null && payment.currency != report.baseCurrency) {
                                    "${dateText(payment.day)} · ${displayAmount(payment.amount, payment.currency)}"
                                } else {
                                    dateText(payment.day)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    ) { DetailLine(payment.name, if (payment.amount == null) "金额待补录" else currency(payment.amountBase)) }
                }
            }
        }
    }
}

@Composable
private fun ReportTotals(page: ReportPage, modifier: Modifier) {
    val report = page.report
    fun currency(amount: BigDecimal) = displayAmount(amount, report.baseCurrency)
    Surface(modifier, shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AmountFigure("摊销成本", currency(report.totalAmortized))
            page.difference?.let { difference ->
                DetailLine("较上期", (if (difference.signum() > 0) "+" else "") + percent(difference))
            }
            DetailLine("实付净额", currency(report.totalPaid))
            if (report.unallocated.signum() > 0) DetailLine("其中待分摊", currency(report.unallocated))
            DetailLine("日均摊销", currency(report.dailyAverage))
        }
    }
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
    fun select(index: Int) = onSelect(trend[index].startDay)
    val handleSelect by rememberUpdatedState(onSelect)
    val currentSelected by rememberUpdatedState(selected)
    val haptics = LocalHapticFeedback.current
    val motion = MaterialTheme.motionScheme
    val highlight = animateFloatAsState((selected + 0.5f) / trend.size, motion.fastSpatialSpec(), label = "趋势时段")
    val costs = MaterialTheme.colorScheme.primary
    val paid = MaterialTheme.colorScheme.tertiary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val selectedBackground = MaterialTheme.colorScheme.surfaceContainerHighest
    val chart = remember(trend) {
        val minimum = trend.minOf { minOf(it.amortized, it.paid) }.min(BigDecimal.ZERO)
        val maximum = trend.maxOf { maxOf(it.amortized, it.paid) }.max(BigDecimal.ZERO)
        val extent = (maximum - minimum).takeIf { it.signum() > 0 } ?: BigDecimal.ONE
        fun fraction(value: BigDecimal): Float = (maximum - value).divide(extent, MathContext.DECIMAL128).toFloat()
        ChartValues(maximum, fraction(BigDecimal.ZERO), trend.map { fraction(it.amortized) to fraction(it.paid) })
    }
    val zeroPosition = animateFloatAsState(chart.zero, motion.defaultSpatialSpec(), label = "零线")
    val bars = chart.values.map { (cost, actual) ->
        animateFloatAsState(cost, motion.defaultSpatialSpec(), label = "摊销") to
            animateFloatAsState(actual, motion.defaultSpatialSpec(), label = "实付")
    }
    val bucket = trend[selected]
    Text(currency(chart.maximum), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Canvas(
        Modifier.fillMaxWidth().height(124.dp)
            .semantics {
                contentDescription = "摊销成本和实付净额趋势"
                stateDescription = "${bucket.label}，摊销 ${currency(bucket.amortized)}，实付 ${currency(bucket.paid)}"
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
                    Key.DirectionLeft -> -1
                    Key.DirectionRight -> 1
                    else -> return@onKeyEvent false
                }
                select((selected + step).coerceIn(trend.indices))
                true
            }.focusable()
            .pointerInput(trend) {
                detectTapGestures { tap ->
                    val index = (tap.x / size.width * trend.size).toInt().coerceIn(trend.indices)
                    if (index != currentSelected) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        handleSelect(trend[index].startDay)
                    }
                }
            }.pointerInput(trend, haptics) {
                var lastIndex = currentSelected
                fun inspect(x: Float) {
                    val index = (x / size.width * trend.size).toInt().coerceIn(trend.indices)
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
            },
    ) {
        val step = size.width / trend.size
        val gap = minOf(step * 0.12f, 3.dp.toPx())
        val barWidth = minOf((step - gap * 2) / 2, 16.dp.toPx())
        val inset = 4.dp.toPx()
        val plotHeight = size.height - inset * 2
        val zero = inset + zeroPosition.value.coerceIn(0f, 1f) * plotHeight
        val highlightX = (highlight.value * size.width - step / 2).coerceIn(0f, size.width - step)
        drawRoundRect(selectedBackground, Offset(highlightX, 0f), Size(step, size.height), CornerRadius(minOf(step / 2, 8.dp.toPx())))
        drawLine(grid.copy(alpha = 0.55f), Offset(0f, inset), Offset(size.width, inset), 1.dp.toPx())
        drawLine(grid, Offset(0f, zero), Offset(size.width, zero), 1.dp.toPx())
        bars.forEachIndexed { index, (amortized, actual) ->
            val center = index * step + step / 2
            val amortizedY = inset + amortized.value.coerceIn(0f, 1f) * plotHeight
            val paidY = inset + actual.value.coerceIn(0f, 1f) * plotHeight
            drawRoundRect(costs, Offset(center - barWidth, minOf(zero, amortizedY)), Size(barWidth, kotlin.math.abs(zero - amortizedY)),
                CornerRadius(barWidth * 0.25f))
            if (paidY != zero) {
                val x = center + barWidth / 2
                drawLine(paid, Offset(x, zero), Offset(x, paidY), minOf(barWidth / 2, 2.dp.toPx()))
                drawCircle(paid, minOf(barWidth / 2, 4.dp.toPx()), Offset(x, paidY))
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(trend.first().label, style = MaterialTheme.typography.labelSmall)
        if (trend.size > 1) Text(trend.last().label, style = MaterialTheme.typography.labelSmall)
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
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(width = 8.dp, height = 14.dp).background(costs, RoundedCornerShape(2.dp)))
            Text("摊销 ${currency(bucket.amortized)}", style = MaterialTheme.typography.bodyMedium)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(10.dp).background(paid, CircleShape))
            Text("实付 ${currency(bucket.paid)}", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private data class ChartValues(val maximum: BigDecimal, val zero: Float, val values: List<Pair<Float, Float>>)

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
