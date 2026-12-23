package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import icu.gxb.subtrace.R
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.LedgerNoticeKind
import icu.gxb.subtrace.platform.SubscriptionAvatar
import icu.gxb.subtrace.platform.ReminderAction
import icu.gxb.subtrace.platform.ReminderCard
import icu.gxb.subtrace.platform.ReminderDevice
import icu.gxb.subtrace.platform.ReminderOptions
import icu.gxb.subtrace.platform.snoozeAt
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

@Composable
internal fun RecentScreen(
    compiled: CompiledLedger,
    today: Long,
    create: () -> Unit,
    openReport: () -> Unit,
    feedback: (String) -> Unit,
    navigate: (Screen) -> Unit,
) {
    val agenda by key(compiled, today) {
        produceState<RecentAgenda?>(null) {
            value = withContext(Dispatchers.Default) { recentAgenda(compiled, today) }
        }
    }
    val loaded = agenda ?: return LoadingLedger()
    if (loaded.emptyLedger) return EmptyPage("暂无订阅", actionLabel = "添加第一项订阅", onAction = create)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ledgerId = compiled.facts.ledgerId.value
    val pendingFlow = remember(context, ledgerId) {
        ReminderDevice.changes(context).map {
            ReminderDevice.pending(context, ledgerId) to ReminderDevice.options(context)
        }.flowOn(Dispatchers.IO)
    }
    val pendingState by pendingFlow.collectAsStateWithLifecycle(initialValue = emptyList<ReminderCard>() to ReminderOptions())
    val (cards, options) = pendingState
    val pending = remember(loaded, cards) { loaded.pending(cards) }
    AgendaView(loaded, today, pending, options, { card, action, done ->
        scope.launch {
            val changed = withContext(Dispatchers.IO) { ReminderDevice.act(context, card, action) }
            if (!changed) feedback("提醒已变化或所选时间超出有效期限，请重新核对")
            done(changed)
        }
    }, feedback, openReport, navigate)
}

@Composable
private fun AgendaView(
    agenda: RecentAgenda,
    today: Long,
    pending: List<Pair<ReminderCard, AgendaItem>>,
    options: ReminderOptions,
    act: (ReminderCard, ReminderAction, (Boolean) -> Unit) -> Unit,
    feedback: (String) -> Unit,
    openReport: () -> Unit,
    navigate: (Screen) -> Unit,
) {
    var selected by rememberSaveable(today) { mutableStateOf<Long?>(null) }
    val days = remember(agenda, selected, today, pending) {
        agenda.onDate(today, selected, pending.mapTo(mutableSetOf()) { it.first.proof })
    }
    val list = rememberLazyListState()
    val inset = LocalLedgerBottomInset.current
    val open: (String) -> Unit = { navigate(Screen(Page.SUBSCRIPTION, it)) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val split = maxWidth >= 760.dp && LocalDensity.current.fontScale <= 1.4f
        val calendar: @Composable () -> Unit = {
            AgendaCalendar(today, agenda.days, selected, split) { selected = it }
        }
        LaunchedEffect(selected, pending.isNotEmpty()) {
            if ((split && selected != null) || (selected == null && pending.isNotEmpty())) list.scrollToItem(0)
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
                if (selected == null && pending.isNotEmpty()) {
                    item("pending") {
                        Column(Modifier.padding(start = 4.dp, top = 8.dp, bottom = 6.dp)) { Section("待处理") }
                    }
                    itemsIndexed(pending, key = { _, (card, _) -> "pending-${card.key}" }) { index, (card, event) ->
                        PendingReminderRow(card, event, index, pending.size, options, act, feedback, navigate)
                    }
                }
                if (!split) {
                    item("summary") { LedgerOverview(agenda.overview, today, openReport) }
                    item("calendar") { calendar() }
                }
                if ((split && days.isNotEmpty()) || selected != null) item("filter") {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Section(if (selected == null) "近期日程" else "当日日程")
                        if (selected != null) TextButton(onClick = { selected = null }) { Text("显示全部") }
                    }
                }
                if (days.isEmpty() && (selected != null || pending.isEmpty())) item("empty") {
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
    val label = agendaNoticeLabel(item.kind)
    val actionLabel = agendaActionLabel(item.kind)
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

@Composable
private fun agendaNoticeLabel(kind: LedgerNoticeKind): String = when (kind) {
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

private fun agendaActionLabel(kind: LedgerNoticeKind): String = when (kind) {
        LedgerNoticeKind.CASH_PENDING -> "补录金额"
        LedgerNoticeKind.FIRST_CHARGE -> "登记付款"
        else -> "登记续费"
}

@Composable
private fun PendingReminderRow(
    card: ReminderCard,
    item: AgendaItem,
    index: Int,
    size: Int,
    options: ReminderOptions,
    act: (ReminderCard, ReminderAction, (Boolean) -> Unit) -> Unit,
    feedback: (String) -> Unit,
    navigate: (Screen) -> Unit,
) {
    var showSnooze by remember { mutableStateOf(false) }
    var confirmClose by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    fun perform(action: ReminderAction, done: () -> Unit) {
        busy = true
        act(card, action) { changed ->
            busy = false
            if (changed) done()
        }
    }
    fun open(screen: Screen) {
        perform(ReminderAction.OPEN) { navigate(screen) }
    }
    SegmentedListItem(
        onClick = { open(Screen(Page.SUBSCRIPTION, card.subscriptionId)) },
        modifier = Modifier.testTag("reminder-pending-${card.key}"),
        enabled = !busy,
        shapes = ListItemDefaults.segmentedShapes(index, size),
        supportingContent = {
            Column {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    item.action?.let { target ->
                        FilledTonalButton(onClick = { open(target) }, enabled = !busy,
                            modifier = Modifier.semantics { contentDescription = "${agendaActionLabel(item.kind)} ${card.name}" }) { Text(agendaActionLabel(item.kind)) }
                    }
                    Box {
                        TextButton(onClick = { showSnooze = true }, enabled = !busy,
                            modifier = Modifier.semantics { contentDescription = "稍后提醒 ${card.name}" }) { Text("稍后提醒") }
                        DropdownMenu(expanded = showSnooze, onDismissRequest = { showSnooze = false }) {
                            val now = remember(showSnooze, options) { ZonedDateTime.now() }
                            listOf("30 分钟后" to ReminderAction.HALF_HOUR, "2 小时后" to ReminderAction.TWO_HOURS,
                                "今晚" to ReminderAction.TONIGHT).forEach { (label, action) ->
                                options.snoozeAt(action, now)?.let { target ->
                                    DropdownMenuItem(text = {
                                        Column {
                                            Text(label)
                                            Text(reminderMomentText(target), style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }, onClick = {
                                        showSnooze = false
                                        if (options.snoozeAt(action) == null) feedback("今晚的提醒时间已过去")
                                        else perform(action) { feedback("已设置稍后提醒") }
                                    })
                                }
                            }
                        }
                    }
                    TextButton(onClick = { confirmClose = true }, enabled = !busy,
                        modifier = Modifier.semantics { contentDescription = "本期不再提醒 ${card.name}" }) { Text("本期不再提醒") }
                }
            }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SubscriptionAvatar(item.subscription, size = 40.dp)
            Column {
                Text(card.name, style = MaterialTheme.typography.titleMedium)
                Text("${dateText(card.proof.day)} · ${agendaNoticeLabel(card.proof.kind)}",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (confirmClose) ConfirmDialog(
        title = "本期不再提醒", message = "关闭「${card.name}」${dateText(card.proof.day)} 的本期${agendaNoticeLabel(card.proof.kind)}提醒。",
        confirm = "确认关闭", dismiss = { confirmClose = false },
    ) {
        confirmClose = false
        perform(ReminderAction.CLOSE) { feedback("已关闭本期提醒") }
    }
}
