package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.R
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.LedgerNoticeKind
import icu.gxb.subtrace.platform.SubscriptionAvatar
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun RecentScreen(
    compiled: CompiledLedger,
    today: Long,
    create: () -> Unit,
    openReport: () -> Unit,
    navigate: (Screen) -> Unit,
) {
    val agenda by key(compiled, today) {
        produceState<RecentAgenda?>(null) {
            value = withContext(Dispatchers.Default) { recentAgenda(compiled, today) }
        }
    }
    val loaded = agenda ?: return LoadingLedger()
    if (loaded.emptyLedger) return EmptyPage("暂无订阅", actionLabel = "添加第一项订阅", onAction = create)
    AgendaView(loaded, today, openReport, navigate)
}

@Composable
private fun AgendaView(agenda: RecentAgenda, today: Long, openReport: () -> Unit, navigate: (Screen) -> Unit) {
    var selected by rememberSaveable(today) { mutableStateOf<Long?>(null) }
    val days = remember(agenda, selected, today) { agenda.onDate(today, selected) }
    val list = rememberLazyListState()
    val inset = LocalLedgerBottomInset.current
    val open: (String) -> Unit = { navigate(Screen(Page.SUBSCRIPTION, it)) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val split = maxWidth >= 760.dp && LocalDensity.current.fontScale <= 1.4f
        val calendar: @Composable () -> Unit = {
            AgendaCalendar(today, agenda.days, selected, split) { selected = it }
        }
        LaunchedEffect(selected) {
            if (split && selected != null) list.scrollToItem(0)
        }
        Row(Modifier.widthIn(max = 1140.dp).fillMaxSize()) {
            if (split) {
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(20.dp, 8.dp, 12.dp, 32.dp + inset),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item { LedgerOverview(agenda.overview, today, openReport) }
                    item { calendar() }
                }
            }
            LazyColumn(Modifier.weight(if (split) 1.1f else 1f).testTag("recent-agenda"),
                state = list, contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp + inset),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (!split) {
                    item("summary") { LedgerOverview(agenda.overview, today, openReport) }
                    item("calendar") { calendar() }
                }
                if (split || selected != null) item("filter") {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Section(if (selected == null) "近期日程" else "当日日程")
                        if (selected != null) TextButton(onClick = { selected = null }) { Text("显示全部") }
                    }
                }
                if (days.isEmpty()) item("empty") {
                    Text(selected?.let { "${dateText(it)} 暂无日程" } ?: "近期暂无日程",
                        Modifier.padding(vertical = 20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                for ((day, events) in days) {
                    item("day-$day") {
                        Column(Modifier.padding(start = 4.dp, top = 14.dp, bottom = 6.dp)) {
                            Section(dayLabel(day, today))
                        }
                    }
                    itemsIndexed(events) { index, event ->
                        AgendaRow(event, index, events.size, { open(event.subscription.id) }, navigate)
                    }
                }
                if (selected == null && agenda.recentPayments.isNotEmpty()) {
                    item("payments") {
                        Column(Modifier.padding(start = 4.dp, top = 20.dp, bottom = 6.dp)) { Section("最近流水") }
                    }
                    itemsIndexed(agenda.recentPayments) { index, (row, target) ->
                        SegmentedListItem(onClick = { if (target == null) openReport() else navigate(target) },
                            shapes = ListItemDefaults.segmentedShapes(index, agenda.recentPayments.size),
                            supportingContent = { Text("${dateText(row.day)} · ${row.movementLabel}") },
                            trailingContent = {
                                Text(reportAmountText(row.amountBase, agenda.overview.currency, row.unknownCount > 0),
                                    style = MaterialTheme.typography.titleSmall.tabularNumbers())
                            }) { Text(row.name) }
                    }
                }
                item("trend") {
                    Column(Modifier.padding(top = 16.dp)) { SpendingOverview(agenda.overview, today, open) }
                }
            }
        }
    }
}

private fun dayLabel(day: Long, today: Long): String {
    val date = LocalDate.ofEpochDay(day)
    val format = if (date.year == LocalDate.ofEpochDay(today).year) "M 月 d 日" else "yyyy 年 M 月 d 日"
    val prefix = when (day - today) {
        -1L -> "昨天"
        0L -> "今天"
        1L -> "明天"
        else -> date.format(DateTimeFormatter.ofPattern("EEEE", Locale.CHINA))
    }
    return "$prefix   ${date.format(DateTimeFormatter.ofPattern(format, Locale.CHINA))}"
}

@Composable
private fun AgendaRow(item: AgendaItem, index: Int, size: Int, open: () -> Unit, navigate: (Screen) -> Unit) {
    val action = item.action
    val label = when (item.kind) {
        LedgerNoticeKind.RENEWAL -> "到期"
        LedgerNoticeKind.ESTIMATED_RENEWAL -> "预计续费"
        LedgerNoticeKind.EXPIRY -> "到期不续"
        LedgerNoticeKind.TRIAL_END -> stringResource(R.string.notice_trial_end)
        LedgerNoticeKind.FIRST_CHARGE -> stringResource(R.string.notice_first_charge)
        LedgerNoticeKind.GRACE_END -> stringResource(R.string.notice_grace_end)
        LedgerNoticeKind.ADDON_END -> stringResource(R.string.notice_addon_end)
        LedgerNoticeKind.PRICE_INCREASE -> stringResource(R.string.notice_price_increase)
        LedgerNoticeKind.SERVICE_START -> stringResource(R.string.notice_service_start)
        LedgerNoticeKind.PAUSE_END -> stringResource(R.string.notice_pause_end)
        LedgerNoticeKind.PLAN_CHANGE -> stringResource(R.string.notice_plan_change)
        LedgerNoticeKind.CASH_PENDING -> "实付金额待确认"
    }
    val actionLabel = when (item.kind) {
        LedgerNoticeKind.CASH_PENDING -> "补录金额"
        LedgerNoticeKind.FIRST_CHARGE -> "登记付款"
        else -> "登记续费"
    }
    val largeText = LocalDensity.current.fontScale >= 1.4f
    val button: @Composable () -> Unit = {
        if (action != null) FilledTonalButton(onClick = { navigate(action) }) { Text(actionLabel) }
    }
    SegmentedListItem(onClick = open, shapes = ListItemDefaults.segmentedShapes(index, size),
        leadingContent = { SubscriptionAvatar(item.subscription, size = 44.dp) },
        supportingContent = {
            Column {
                Text(label)
                if (largeText) button()
            }
        },
        trailingContent = {
            if (action == null) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
            else if (!largeText) button()
        }) { Text(item.subscription.name, style = MaterialTheme.typography.titleMedium) }
}
