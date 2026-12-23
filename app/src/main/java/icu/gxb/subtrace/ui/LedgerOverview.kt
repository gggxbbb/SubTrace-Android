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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
internal fun AmountFigure(label: String, value: String, large: Boolean = true) {
    Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        val motion = MaterialTheme.motionScheme
        AnimatedContent(value, transitionSpec = {
            (fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())) using null
        }, label = "金额") { amount ->
            Text(amount, style = (if (large) MaterialTheme.typography.displaySmallEmphasized else MaterialTheme.typography.headlineMediumEmphasized)
                .tabularNumbers())
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LedgerOverview(overview: Overview, today: Long, openReport: () -> Unit) {
    val hasCost = overview.recent.days.last().hasCost
    val dailyLabel = if (hasCost) "今日已记录摊销" else "今日有效"
    val dailyAmount = if (hasCost) reportAmountText(overview.todayCost, overview.currency, overview.recent.days.last().unknownCost) else "${overview.activeCount} 项"
    val monthlyAmount = reportAmountText(overview.monthPaid, overview.currency, overview.month.unknownCashCount > 0)
    val date = LocalDate.ofEpochDay(today).format(DateTimeFormatter.ofPattern("M 月 d 日  EEEE", Locale.CHINA))
    Surface(onClick = openReport, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
        Column(Modifier.padding(horizontal = 22.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(date, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "打开报表")
            }
            AmountFigure(dailyLabel, dailyAmount)
            if (overview.month.payments.isNotEmpty()) SummaryValue("本月已记录实付", monthlyAmount)
            if (hasCost) SummaryValue("今日有效", "${overview.activeCount} 项")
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
internal fun SpendingOverview(overview: Overview, today: Long, open: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var trendDay by rememberSaveable { mutableStateOf<Long?>(null) }
    val recentDays = overview.recent.endExclusive - overview.recent.startDay
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = { expanded = !expanded }, shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth()) {
            Text(if (expanded) "收起概览" else "查看概览")
            DisclosureArrow(expanded)
        }
        RevealSection(expanded) {
            FormGroup {
                for (line in summaryLines(overview, today)) {
                    val target = line.subscriptionId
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
                if (overview.recent.items.isNotEmpty()) DetailLine("近 $recentDays 天日均摊销", if (overview.recent.unknownCostCount == 0 && overview.recent.coveredDays > 0) displayAmount(overview.recent.dailyAverage, overview.currency) else "—")
                if (overview.recent.trend.any { it.hasAmounts }) {
                    Section("近 $recentDays 天支出趋势")
                    ReportTrend(overview.recent.trend, overview.currency, today, trendDay) { trendDay = it }
                }
            }
        }
    }
}
