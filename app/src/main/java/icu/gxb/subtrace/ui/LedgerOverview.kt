package icu.gxb.subtrace.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Overview
import icu.gxb.subtrace.domain.ledgerOverview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class SummaryLine(val text: String, val subscriptionId: String? = null)

internal fun summaryLines(overview: Overview, today: Long): List<SummaryLine> = buildList {
    val imminent = overview.upcoming.firstOrNull { it.day <= today + 7 }
    if (imminent != null) {
        val subscription = imminent.subscription
        val whenDue = when (val days = imminent.day - today) {
            0L -> "今天"
            1L -> "明天"
            else -> "${days} 天后"
        }
        val action = if (subscription.autoRenew) "预计自动续费" else "到期，需手动续费"
        add(SummaryLine("${subscription.name}$whenDue$action", subscription.id))
    } else overview.overdue?.let {
        add(SummaryLine("${it.subscription.name}已于 ${dateText(it.day)} 到期，可核对续费情况", it.subscription.id))
    }
    if (overview.missingPayments.isNotEmpty()) {
        add(SummaryLine("有 ${overview.missingPayments.size} 笔付款待补金额", overview.missingPayments.first().subscriptionId))
    }
    if (isEmpty()) {
        val change = overview.changeFromLastMonth
        val comparison = when (change.signum()) {
            1 -> "，较上月同期多 ${displayAmount(change, overview.currency)}"
            -1 -> "，较上月同期少 ${displayAmount(change.abs(), overview.currency)}"
            else -> ""
        }
        add(SummaryLine("本月已付 ${displayAmount(overview.monthPaid, overview.currency)}$comparison"))
        overview.upcoming.firstOrNull()?.let {
            add(SummaryLine("下一项到期的是${it.subscription.name}，到期日为 ${dateText(it.day)}", it.subscription.id))
        }
    }
}

@Composable
internal fun LedgerOverview(state: LedgerState, today: Long, open: (String) -> Unit) {
    if (state.subscriptions.isEmpty() && state.bundles.isEmpty() && state.bundleReceipts.isEmpty()) return
    val result by produceState<Overview?>(null, state, today) {
        value = withContext(Dispatchers.Default) { ledgerOverview(state, today) }
    }
    val overview = result ?: return
    var expanded by rememberSaveable { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth().padding(bottom = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("账本摘要", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起概览" else "查看概览") }
            }
            for (line in summaryLines(overview, today)) {
                val target = line.subscriptionId
                if (target == null) Text(line.text) else TextButton(onClick = { open(target) }) { Text(line.text) }
            }
            if (expanded) {
                HorizontalDivider()
                DetailLine("今日摊销", displayAmount(overview.todayCost, overview.currency))
                DetailLine("本月实付", displayAmount(overview.monthPaid, overview.currency))
                DetailLine("活跃订阅", overview.activeCount.toString())
                DetailLine("近 30 天日均摊销", displayAmount(overview.recent.dailyAverage, overview.currency))
                Section("近 30 天支出趋势")
                ReportTrend(overview.recent.trend, overview.currency)
                Section("未来 30 天到期")
                if (overview.upcoming.isEmpty()) Text("未来 30 天没有到期订阅")
                for (renewal in overview.upcoming) {
                    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "查看订阅") { open(renewal.subscription.id) }
                        .padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(renewal.subscription.name, Modifier.weight(1f))
                        Text(dateText(renewal.day))
                    }
                }
            }
        }
    }
}
