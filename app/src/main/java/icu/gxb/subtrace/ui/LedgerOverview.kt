package icu.gxb.subtrace.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.domain.Overview
import icu.gxb.subtrace.platform.SubscriptionAvatar
import java.time.LocalDate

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
internal fun LedgerOverview(overview: Overview, today: Long, compact: Boolean, open: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var trendDay by rememberSaveable { mutableStateOf<Long?>(null) }
    val hasCost = overview.recent.days.last().hasCost
    val dailyLabel = if (hasCost) "今日已记录摊销" else "今日有效"
    val dailyAmount = if (hasCost) reportAmountText(overview.todayCost, overview.currency, overview.recent.days.last().unknownCost) else "${overview.activeCount} 项"
    val monthlyAmount = reportAmountText(overview.monthPaid, overview.currency, overview.month.unknownCashCount > 0)
    val recentDays = overview.recent.endExclusive - overview.recent.startDay
    Column(Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (compact && !expanded) Surface(
            onClick = { expanded = true },
            modifier = Modifier.fillMaxWidth().semantics { stateDescription = "概览已收起，点击展开" },
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("$dailyLabel $dailyAmount", style = MaterialTheme.typography.titleMedium.tabularNumbers())
                    if (overview.month.payments.isNotEmpty()) Text("本月已记录实付 $monthlyAmount", style = MaterialTheme.typography.bodySmall.tabularNumbers())
                }
                DisclosureArrow(false)
            }
        } else Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
                    val day = LocalDate.ofEpochDay(today)
                    if (maxWidth >= 252.dp * scale) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.weight(1f)) { AmountFigure(dailyLabel, dailyAmount) }
                            Surface(Modifier.size((72.dp * scale).coerceAtMost(88.dp)).clearAndSetSemantics { contentDescription = "今天 ${dateText(today)}" },
                                shape = MaterialShapes.Cookie9Sided.toShape(), color = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary) {
                                Column(verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("${day.monthValue} 月", style = MaterialTheme.typography.labelSmall)
                                    Text(day.dayOfMonth.toString(), style = MaterialTheme.typography.headlineSmall)
                                }
                            }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(dateText(today), style = MaterialTheme.typography.labelMedium)
                            AmountFigure(dailyLabel, dailyAmount)
                        }
                    }
                }
                if (overview.month.payments.isNotEmpty()) Column(Modifier.padding(top = 8.dp)) {
                    DetailLine("本月已记录实付", monthlyAmount)
                }
                for (line in summaryLines(overview, today)) {
                    val target = line.subscriptionId
                    if (target == null) {
                        Text(line.text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    } else {
                        Surface(onClick = { open(target) }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.07f),
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Notifications, null, Modifier.size(18.dp))
                                Text(line.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(20.dp))
                            }
                        }
                    }
                }
                FilledTonalButton(onClick = { expanded = !expanded }, shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.align(Alignment.End).padding(top = 6.dp)) {
                    Text(if (expanded) "收起概览" else "查看概览")
                    DisclosureArrow(expanded)
                }
            }
        }
        RevealSection(expanded) {
            FormGroup {
                DetailLine("今日有效", overview.activeCount.toString())
                if (overview.recent.items.isNotEmpty()) DetailLine("近 $recentDays 天日均摊销", if (overview.recent.unknownCostCount == 0 && overview.recent.coveredDays > 0) displayAmount(overview.recent.dailyAverage, overview.currency) else "—")
                if (overview.recent.trend.any { it.hasAmounts }) {
                    Section("近 $recentDays 天支出趋势")
                    ReportTrend(overview.recent.trend, overview.currency, today, trendDay) { trendDay = it }
                }
                Section("未来 30 天续费日程")
                if (overview.upcoming.isEmpty()) Text("未来 30 天没有续费日程")
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    overview.upcoming.forEachIndexed { index, renewal ->
                        val days = renewal.day - today
                        SegmentedListItem(onClick = { open(renewal.subscription.id) },
                            shapes = ListItemDefaults.segmentedShapes(index, overview.upcoming.size),
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
                            leadingContent = { SubscriptionAvatar(renewal.subscription) },
                            supportingContent = { Text("${if (renewal.estimated) "预计续费" else "到期"} · ${dateText(renewal.day)}") },
                            trailingContent = { Text(if (days == 1L) "明天" else "$days 天后") },
                        ) { Text(renewal.subscription.name) }
                    }
                }
            }
        }
    }
}
