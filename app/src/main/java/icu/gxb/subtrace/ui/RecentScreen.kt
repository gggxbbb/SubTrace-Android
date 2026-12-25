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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import icu.gxb.subtrace.platform.label
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.LedgerNoticeKind
import icu.gxb.subtrace.platform.SubscriptionAvatar
import icu.gxb.subtrace.platform.ReminderAction
import icu.gxb.subtrace.platform.ReminderCard
import icu.gxb.subtrace.platform.ReminderDevice
import icu.gxb.subtrace.platform.ReminderOptions
import icu.gxb.subtrace.platform.ReminderEntry
import java.time.LocalDate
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
    welcome: @Composable () -> Unit,
    request: Int,
    requestHandled: () -> Unit,
    openReport: () -> Unit,
    feedback: (String) -> Unit,
    navigate: (Screen) -> Unit,
) {
    val agenda by key(compiled.facts.ledgerId) {
        produceState<RecentAgenda?>(null, compiled, today) {
            value = withContext(Dispatchers.Default) { recentAgenda(compiled, today) }
        }
    }
    val loaded = agenda ?: return LoadingLedger()
    if (loaded.emptyLedger) {
        LaunchedEffect(request) { if (request != 0) requestHandled() }
        return welcome()
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ledgerId = compiled.facts.ledgerId.value
    val pendingFlow = remember(context, ledgerId) {
        ReminderDevice.changes(context).map {
            ReminderDevice.pendingEntries(context, ledgerId) to ReminderDevice.options(context)
        }.flowOn(Dispatchers.IO)
    }
    val pendingState by pendingFlow.collectAsStateWithLifecycle(initialValue = null)
    val (entries, options) = pendingState ?: return LoadingLedger()
    val pending = remember(loaded, entries) { loaded.pending(entries).sortedBy { it.first.card.proof.day } }
    AgendaView(loaded, today, pending, options, request, requestHandled, { card, action, done ->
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
    pending: List<Pair<ReminderEntry, AgendaItem>>,
    options: ReminderOptions,
    request: Int,
    requestHandled: () -> Unit,
    act: (ReminderCard, ReminderAction, (Boolean) -> Unit) -> Unit,
    feedback: (String) -> Unit,
    openReport: () -> Unit,
    navigate: (Screen) -> Unit,
) {
    var selected by rememberSaveable(today) { mutableStateOf<Long?>(null) }
    var month by rememberSaveable(today) { mutableStateOf<Long?>(null) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val filtered = month != null || selected != null
    val days = remember(agenda, selected, month, today, pending) {
        agenda.onDate(today, selected, pending.mapTo(mutableSetOf()) { it.first.card.proof }, month)
    }
    val beyondMonth = !filtered && days.keys.firstOrNull()?.let { it > today + 30 } == true
    val list = rememberLazyListState()
    val left = rememberLazyListState()
    val inset = LocalLedgerBottomInset.current
    val open: (String) -> Unit = { navigate(Screen(Page.SUBSCRIPTION, it)) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val scale = LocalDensity.current.fontScale
        val split = maxWidth >= 760.dp && scale <= 1.4f
        val short = maxHeight < 300.dp
        val compact = short || scale >= 1.4f || maxWidth < 350.dp
        val overview: @Composable () -> Unit = {
            LedgerOverview(agenda.overview, today, compact, short, pending.mapTo(mutableSetOf()) { it.first.card.subscriptionId },
                openReport, open)
        }
        fun chooseDate(day: Long?, first: Long?) {
            selected = day
            month = first
            expanded = false
            if (split) list.requestScrollToItem(0)
        }
        val calendar: @Composable () -> Unit = {
            AgendaCalendar(today, agenda.days, selected, month, split,
                browseMonth = { chooseDate(null, it) },
                select = { day -> chooseDate(day, if (day == today) null else month) })
        }
        LaunchedEffect(request) {
            if (request != 0) {
                expanded = pending.isNotEmpty()
                list.requestScrollToItem(0)
                if (split) left.requestScrollToItem(0)
                requestHandled()
            }
        }
        LaunchedEffect(pending.isEmpty()) { if (pending.isEmpty()) expanded = false }
        Row(Modifier.widthIn(max = 1140.dp).fillMaxSize().testTag("recent-body")) {
            if (split) {
                LazyColumn(Modifier.weight(1f).testTag("recent-calendar-panel"), state = left,
                    contentPadding = PaddingValues(20.dp, 8.dp, 12.dp, 32.dp + inset),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item("summary") { overview() }
                    item("calendar") { calendar() }
                }
            }
            AgendaColumn(Modifier.weight(if (split) 1.1f else 1f), list, header = {
                if (pending.isNotEmpty()) PendingHeader(pending.first().first.card, pending.size, expanded) {
                    expanded = !expanded
                    list.requestScrollToItem(0)
                }
            }) {
                if (expanded) itemsIndexed(pending, key = { _, (entry, _) -> "pending-${entry.card.key}" }) { index, (entry, event) ->
                    PendingReminderRow(entry, event, index, pending.size, options, act, feedback, navigate)
                }
                if (!split) {
                    item("summary") { overview() }
                    item("calendar") { calendar() }
                }
                if ((split && days.isNotEmpty()) || filtered || beyondMonth) item("filter") {
                    FlowRow(Modifier.fillMaxWidth().padding(vertical = 8.dp), itemVerticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Section(when {
                            selected != null -> "当日日程"
                            month != null -> "${LocalDate.ofEpochDay(requireNotNull(month)).monthValue} 月日程"
                            beyondMonth -> "下一项"
                            else -> "近期日程"
                        })
                        if (filtered) TextButton(onClick = { chooseDate(null, null) }) { Text("返回近期") }
                    }
                }
                if (days.isEmpty() && (filtered || pending.isEmpty())) item("empty") {
                    Text(selected?.let { "${dateText(it)} 暂无日程" } ?: if (month != null) "该月暂无日程" else "近期暂无日程",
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
                if (!filtered && agenda.recentPayments.isNotEmpty()) {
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
            }
        }
    }
}

@Composable
private fun AgendaColumn(modifier: Modifier, state: LazyListState, header: @Composable () -> Unit,
                         content: LazyListScope.() -> Unit) {
    Column(modifier) {
        header()
        LazyColumn(Modifier.fillMaxWidth().testTag("recent-agenda"), state = state,
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp + LocalLedgerBottomInset.current),
            verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
    }
}

@Composable
private fun PendingHeader(first: ReminderCard, size: Int, expanded: Boolean, toggle: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
        val stacked = maxWidth < 254.dp * LocalDensity.current.fontScale
        val title = "待处理 · $size"
        Surface(onClick = toggle, modifier = Modifier.fillMaxWidth().testTag("pending-header")
            .semantics { stateDescription = if (expanded) "已展开" else "已收起" },
            shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = if (stacked) 4.dp else 0.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!stacked) Text(title, style = MaterialTheme.typography.labelLarge)
                Column(Modifier.weight(1f)) {
                    if (stacked) Text(title, style = MaterialTheme.typography.labelLarge)
                    Text(first.name, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(LocalDate.ofEpochDay(first.proof.day).format(DateTimeFormatter.ofPattern("M/d")),
                    style = MaterialTheme.typography.labelLarge)
                DisclosureArrow(expanded)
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
private fun agendaNoticeLabel(kind: LedgerNoticeKind): String = kind.label(LocalContext.current)

private fun agendaActionLabel(kind: LedgerNoticeKind): String = when (kind) {
        LedgerNoticeKind.CASH_PENDING -> "补录金额"
        LedgerNoticeKind.FIRST_CHARGE -> "登记付款"
        else -> "登记续费"
}

@Composable
private fun PendingReminderRow(
    entry: ReminderEntry,
    item: AgendaItem,
    index: Int,
    size: Int,
    options: ReminderOptions,
    act: (ReminderCard, ReminderAction, (Boolean) -> Unit) -> Unit,
    feedback: (String) -> Unit,
    navigate: (Screen) -> Unit,
) {
    val card = entry.card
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
                            val choices = currentSnoozeChoices(options, entry.until)
                            if (choices.isEmpty()) Text("本期已无可用提醒时间", Modifier.padding(16.dp))
                            for (choice in choices) {
                                DropdownMenuItem(text = {
                                    Column {
                                        Text(stringResource(choice.label))
                                        Text(reminderMomentText(choice.at), style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }, onClick = {
                                    showSnooze = false
                                    perform(choice.action) { feedback("已设置稍后提醒") }
                                })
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
