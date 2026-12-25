package icu.gxb.subtrace.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.domain.Overview
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class SummaryLine(val text: String, val subscriptionId: String? = null)

internal fun summaryLines(overview: Overview, today: Long): List<SummaryLine> = buildList {
    val imminent = overview.upcoming.firstOrNull { it.day <= today + 7 }
    if (imminent != null) {
        val subscription = imminent.subscription
        val whenDue = when (val days = imminent.day - today) {
            1L -> "明天"
            else -> " $days 天后"
        }
        val event = if (imminent.estimated) "预计续费" else "到期，续费后请登记"
        add(SummaryLine("${subscription.name}${whenDue}$event", subscription.id))
    }
    overview.overdue?.let {
        val event = when {
            it.estimated -> "预计续费日为 ${dateText(it.day)}，请核对续费情况"
            it.day == today -> "今天已到期，续费后请登记"
            else -> "已于 ${dateText(it.day)} 到期，续费后请登记"
        }
        add(SummaryLine("${it.subscription.name}$event", it.subscription.id))
    }
    if (isEmpty()) {
        if (overview.changeKnown) {
            val change = overview.changeFromLastMonth
            when (change.signum()) {
                1 -> add(SummaryLine("较上月同期多 ${displayAmount(change, overview.currency)}"))
                -1 -> add(SummaryLine("较上月同期少 ${displayAmount(change.abs(), overview.currency)}"))
            }
        }
        overview.upcoming.firstOrNull()?.let {
            val event = if (it.estimated) "预计续费" else "到期"
            add(SummaryLine("${it.subscription.name}将于 ${dateText(it.day)} $event", it.subscription.id))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AmountFigure(label: String, value: String, large: Boolean = true, annotation: String? = null,
                          showAsStatus: Boolean = false) {
    Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        val motion = MaterialTheme.motionScheme
        AnimatedContent(value, transitionSpec = {
            (fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())) using null
        }, label = "金额") { amount ->
            val style = when {
                showAsStatus -> MaterialTheme.typography.bodyLarge
                !large || amount.length > 12 -> MaterialTheme.typography.headlineMediumEmphasized
                else -> MaterialTheme.typography.displaySmallEmphasized
            }
            Text(amount, style = style.tabularNumbers())
        }
        if (annotation != null) Text(annotation, style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LedgerOverview(overview: Overview, today: Long, compact: Boolean, short: Boolean,
    pendingIds: Set<String>, openReport: () -> Unit, open: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var reveal by remember { mutableStateOf(false) }
    val firstLine = remember { BringIntoViewRequester() }
    val daily = overview.recent.days.last()
    val partial = daily.unknownCost && overview.todayCost.signum() != 0
    val dailyAmount = if (daily.hasCost) reportAmountText(overview.todayCost, overview.currency, daily.unknownCost && !partial)
        else "无记录"
    val partialCash = overview.month.unknownCashCount > 0 && overview.monthPaid.signum() != 0
    val monthlyAmount = if (overview.month.payments.isEmpty()) "无记录"
        else reportAmountText(overview.monthPaid, overview.currency, overview.month.unknownCashCount > 0 && !partialCash)
    val date = LocalDate.ofEpochDay(today).format(DateTimeFormatter.ofPattern("M 月 d 日  EEEE", Locale.CHINA))
    val details: @Composable () -> Unit = {
        SummaryValue(if (partialCash) "本月已知实付" else "本月已记录实付", monthlyAmount)
        if (partialCash) Text("另有 ${overview.month.unknownCashCount} 笔金额未知", style = MaterialTheme.typography.bodyMedium)
        SummaryValue("今日有效", "${overview.activeCount} 项")
    }
    Surface(modifier = Modifier.fillMaxWidth().testTag("overview"), shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
        Column(Modifier.padding(horizontal = if (compact) 14.dp else 20.dp, vertical = if (short) 4.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)) {
            val toggle: @Composable () -> Unit = {
                FilledTonalButton(onClick = {
                    expanded = !expanded
                    reveal = expanded
                }, shapes = ButtonDefaults.shapes()) {
                    Text(if (expanded) "收起概览" else "查看概览")
                    DisclosureArrow(expanded)
                }
            }
            val report: @Composable () -> Unit = {
                TextButton(onClick = openReport) {
                    Text("查看本月报表")
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(18.dp))
                }
            }
            if (short) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(if (partial) "今日已知摊销 $dailyAmount" else "今日摊销 $dailyAmount",
                        style = MaterialTheme.typography.titleMedium.tabularNumbers())
                    toggle()
                    report()
                }
            } else {
                if (!compact) Text(date, style = MaterialTheme.typography.titleMedium)
                AmountFigure("今日已记录摊销", dailyAmount, large = !compact,
                    annotation = if (partial) "另有未知金额" else null,
                    showAsStatus = !daily.hasCost || daily.unknownCost && !partial)
                if (!compact) details()
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    toggle()
                    report()
                }
            }
            if (expanded) {
                val recent = overview.recent
                val average = when {
                    recent.items.isEmpty() -> "无记录"
                    recent.unknownCostCount > 0 || recent.coveredDays == 0L -> "日均未知"
                    else -> displayAmount(recent.dailyAverage, overview.currency)
                }
                Box(Modifier.bringIntoViewRequester(firstLine).testTag("overview-average")) {
                    SummaryValue("近 ${recent.endExclusive - recent.startDay} 天日均摊销", average)
                }
                LaunchedEffect(reveal) {
                    if (reveal) {
                        withFrameNanos { }
                        firstLine.bringIntoView()
                        reveal = false
                    }
                }
                if (compact) details()
                SpendingOverview(overview, today, pendingIds, open)
            }
        }
    }
}

@Composable
internal fun SummaryValue(label: String, value: String) {
    FlowRow(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyLarge.tabularNumbers())
    }
}

@Composable
private fun SpendingOverview(overview: Overview, today: Long, pendingIds: Set<String>, open: (String) -> Unit) {
    var trendDay by rememberSaveable { mutableStateOf<Long?>(null) }
    val recentDays = overview.recent.endExclusive - overview.recent.startDay
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (line in summaryLines(overview, today)) {
            val target = line.subscriptionId
            if (target in pendingIds) continue
            if (target == null) {
                Text(line.text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
            } else {
                Surface(onClick = { open(target) }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Notifications, null, Modifier.size(18.dp))
                        Text(line.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(20.dp))
                    }
                }
            }
        }
        if (overview.recent.trend.any { it.hasAmounts }) {
            if (recentDays > 1) Text("近 $recentDays 天支出趋势", style = MaterialTheme.typography.titleMedium)
            ReportTrend(overview.recent.trend, overview.currency, today, trendDay) { trendDay = it }
        }
    }
}
