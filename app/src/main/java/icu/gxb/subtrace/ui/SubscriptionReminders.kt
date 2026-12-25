package icu.gxb.subtrace.ui

import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.domain.ReminderPolicy
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.platform.ReminderDevice
import icu.gxb.subtrace.platform.ReminderOptions
import icu.gxb.subtrace.platform.ReminderAction
import icu.gxb.subtrace.platform.SnoozeChoice
import icu.gxb.subtrace.platform.snoozeChoices
import icu.gxb.subtrace.R
import icu.gxb.subtrace.platform.importantReminderMoments
import icu.gxb.subtrace.platform.openReminderCalendar
import icu.gxb.subtrace.platform.openedReminderCalendarDates
import icu.gxb.subtrace.platform.reminderMoment
import icu.gxb.subtrace.platform.saveOpenedReminderCalendarDates
import icu.gxb.subtrace.platform.importantNoticeDays
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

internal fun reminderMomentText(moment: ZonedDateTime): String =
    moment.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

internal val SnoozeChoice.label: Int get() = when {
    deferredByQuietHours -> R.string.reminder_snooze_after_quiet
    action == ReminderAction.HALF_HOUR -> R.string.reminder_snooze_half_hour
    action == ReminderAction.TWO_HOURS -> R.string.reminder_snooze_two_hours
    action == ReminderAction.TONIGHT -> R.string.reminder_snooze_tonight
    else -> error("无效的稍后提醒选项")
}

@Composable
internal fun currentSnoozeChoices(options: ReminderOptions, until: Long): List<SnoozeChoice> {
    val choices by produceState(options.snoozeChoices(until, ZonedDateTime.now()), options, until) {
        while (true) {
            val now = ZonedDateTime.now()
            value = options.snoozeChoices(until, now)
            delay(60_000L - now.toInstant().toEpochMilli() % 60_000L)
        }
    }
    return choices
}

@Composable
internal fun SubscriptionReminders(
    compiled: CompiledLedger,
    subscription: Subscription,
    today: Long,
    policy: ReminderPolicy,
    actions: LedgerActions,
) {
    val context = LocalContext.current
    val calendarSync by rememberCalendarSyncStatus()
    val ledgerId = compiled.facts.ledgerId.value
    val id = subscription.id
    val archived = subscription.status == SubscriptionStatus.ARCHIVED
    var openedCalendarDates by remember(context, ledgerId, id) {
        mutableStateOf(openedReminderCalendarDates(context, ledgerId, id))
    }
    fun saveOpenedDates(days: Set<Long>) {
        saveOpenedReminderCalendarDates(context, ledgerId, id, days)
        openedCalendarDates = days
    }
    if (archived && openedCalendarDates.isEmpty()) return
    val preferenceFlow = remember(context, ledgerId, id) {
        ReminderDevice.changes(context).map {
            ReminderDevice.isImportant(context, ledgerId, id) to ReminderDevice.options(context)
        }
    }
    val preference by preferenceFlow.collectAsStateWithLifecycle(
        initialValue = ReminderDevice.isImportant(context, ledgerId, id) to ReminderDevice.options(context),
    )
    val (important, options) = preference
    val noticeDays by key(compiled, id, today) {
        produceState<List<Long>?>(null) {
            value = withContext(Dispatchers.Default) { importantNoticeDays(compiled, id, today) }
        }
    }
    val loaded = noticeDays ?: return
    val nextDay = loaded.firstOrNull { it > today } ?: loaded.firstOrNull()
    val morning = LocalTime.ofSecondOfDay(policy.secondsOfDay.toLong())
    val moments = nextDay?.let { importantReminderMoments(it, morning, options, compiled.timezone) }.orEmpty()
    val calendarMoment = nextDay?.let { reminderMoment(it - 1, morning, compiled.timezone) }
    val calendarAvailable = calendarMoment?.toInstant()?.isAfter(Instant.now()) == true
    val oldCalendarDates = if (calendarSync.enabled) openedCalendarDates else openedCalendarDates - loaded.toSet()
    val preview = importantPreview(nextDay, morning, options, moments)
    var confirmImportant by rememberSaveable(ledgerId, id, preview) { mutableStateOf(false) }
    var confirmCalendar by rememberSaveable(ledgerId, id, calendarMoment?.toString()) { mutableStateOf(false) }

    if (!archived) SettingsGroup("提醒") {
        SegmentedListItem(
            checked = important,
            onCheckedChange = { checked ->
                if (checked) confirmImportant = true
                else ReminderDevice.setImportant(context, ledgerId, id, false)
            },
            shapes = ListItemDefaults.segmentedShapes(0, 2),
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            trailingContent = { Switch(checked = important, onCheckedChange = null) },
            supportingContent = { Text(if (important) preview else "到期前一天增加提醒") },
        ) { Text("重要提醒") }
        if (calendarSync.enabled) SegmentedListItem(
            shapes = ListItemDefaults.segmentedShapes(1, 2),
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            supportingContent = { Text(calendarSync.displayText()) },
        ) { Text("系统日历同步") }
        else SettingsAction(
            title = "添加到系统日历", index = 1, count = 2,
            summary = when {
                calendarMoment == null -> "当前没有可添加的到期事项"
                !calendarAvailable -> "${reminderMomentText(calendarMoment)} 已过去"
                else -> reminderMomentText(calendarMoment)
            },
            enabled = calendarAvailable,
        ) {
            when {
                calendarMoment == null -> actions.tell("当前没有可添加的到期事项")
                !calendarMoment.toInstant().isAfter(Instant.now()) -> actions.tell("到期前一天的日程时刻已过去")
                else -> confirmCalendar = true
            }
        }
    }
    if (oldCalendarDates.isNotEmpty()) FormGroup("检查旧日程") {
        Text("曾为以下事项日期打开过系统日历：${oldCalendarDates.sorted().joinToString("、", transform = ::dateText)}。请核对是否保存了这些日程，并按当前订阅日期修改或删除。")
        TextButton(onClick = { saveOpenedDates(openedCalendarDates - oldCalendarDates) }) { Text("已检查") }
    }
    if (confirmImportant) ConfirmDialog(
        title = "开启重要提醒", message = "$preview\n\n适用于这项订阅。仍待处理时才会再次提醒。声音和横幅由系统控制。",
        confirm = "开启", dismiss = { confirmImportant = false },
    ) {
        confirmImportant = false
        ReminderDevice.setImportant(context, ledgerId, id, true)
        actions.requestReminderPermission()
    }
    if (confirmCalendar && calendarMoment != null && !calendarSync.enabled) ConfirmDialog(
        title = "添加到系统日历",
        message = "核对订阅 · 一次性日程\n${reminderMomentText(calendarMoment)}（设备当地时间）\n\n请在日历中选择账户、核对提醒并保存。云端账户可能同步日程。续费或改期后请检查旧日程。",
        confirm = "打开日历", dismiss = { confirmCalendar = false },
    ) {
        confirmCalendar = false
        val start = calendarMoment.toInstant()
        when {
            !start.isAfter(Instant.now()) -> actions.tell("到期前一天的日程时刻已过去")
            openReminderCalendar(context, start) -> {
                saveOpenedDates(openedCalendarDates + nextDay)
                actions.tell("已打开日历，请核对并保存日程")
            }
            else -> actions.tell("设备上没有可打开此日程的日历应用")
        }
    }
}

private fun importantPreview(day: Long?, morning: LocalTime, options: ReminderOptions, moments: List<ZonedDateTime>): String {
    if (day == null) return "出现到期事项后，将在到期前一天 ${morning} 和 ${options.evening} 安排提醒（设备当地时间，静默时段会顺延）"
    if (moments.isEmpty()) return "下一项日期 ${dateText(day)}，该事项没有符合静默时段和日期限制的提醒时刻"
    val upcoming = moments.filter { it.toInstant().isAfter(Instant.now()) }
    if (upcoming.isEmpty()) return "下一项日期 ${dateText(day)}，提前一天的计划时刻已过去"
    return "下一项日期 ${dateText(day)}\n提醒时间（设备当地时间）\n${upcoming.joinToString("\n", transform = ::reminderMomentText)}"
}
