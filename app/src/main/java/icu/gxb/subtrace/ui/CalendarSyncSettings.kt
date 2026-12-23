package icu.gxb.subtrace.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import icu.gxb.subtrace.platform.CalendarSyncStatus
import icu.gxb.subtrace.platform.ReminderDiagnostics
import icu.gxb.subtrace.platform.SubscriptionCalendar
import kotlinx.coroutines.CancellationException

private val calendarReminderOptions = linkedMapOf(
    0 to "当时",
    1440 to "提前 1 天",
    4320 to "提前 3 天",
    10080 to "提前 7 天",
)

private enum class CalendarDialog { SETTINGS, ENABLE, DISABLE, REMINDERS }
private enum class CalendarOperation { ENABLE, DISABLE, REFRESH, SAVE }

@Composable
internal fun rememberCalendarSyncStatus(): MutableState<CalendarSyncStatus> {
    val context = LocalContext.current
    val status = remember(context) { mutableStateOf(SubscriptionCalendar.status(context)) }
    LaunchedEffect(context) {
        SubscriptionCalendar.changes(context).collect { status.value = SubscriptionCalendar.status(context) }
    }
    LifecycleResumeEffect(context) {
        status.value = SubscriptionCalendar.status(context)
        onPauseOrDispose { }
    }
    return status
}

internal fun CalendarSyncStatus.displayText(): String = when {
    !available -> "此设备未提供系统日历服务"
    enabled && !permitted -> "需要日历权限"
    problem != null -> "同步异常"
    !enabled -> "已关闭"
    else -> "已开启"
}

@Composable
internal fun CalendarSyncSettings(actions: LedgerActions, index: Int, count: Int) {
    val context = LocalContext.current
    var status by rememberCalendarSyncStatus()
    var dialog by rememberSaveable { mutableStateOf<CalendarDialog?>(null) }
    var failure by rememberSaveable { mutableStateOf<String?>(null) }
    var retry by rememberSaveable { mutableStateOf<CalendarOperation?>(null) }
    var permissionOperation by rememberSaveable { mutableStateOf<CalendarOperation?>(null) }
    var selected by rememberSaveable { mutableStateOf(intArrayOf()) }

    fun perform(operation: CalendarOperation) {
        actions.run {
            failure = null
            retry = operation
            try {
                when (operation) {
                    CalendarOperation.ENABLE -> SubscriptionCalendar.enable(context)
                    CalendarOperation.DISABLE -> SubscriptionCalendar.disable(context)
                    CalendarOperation.REFRESH -> SubscriptionCalendar.refresh(context)
                    CalendarOperation.SAVE -> SubscriptionCalendar.setMinutes(context, selected.toSet())
                }
                retry = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = SubscriptionCalendar.status(context).problem ?: error.message ?: "日历操作失败，请重试"
            } finally {
                status = SubscriptionCalendar.status(context)
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val operation = permissionOperation
        permissionOperation = null
        status = SubscriptionCalendar.status(context)
        if (operation != null) {
            if (status.permitted) perform(operation)
            else failure = "请允许 SubTrace 读取和写入日历"
        }
    }
    fun requestPermission(operation: CalendarOperation) {
        if (status.permitted) perform(operation)
        else {
            permissionOperation = operation
            retry = operation
            permission.launch(SubscriptionCalendar.permissions)
        }
    }

    val busy = actions.busy || permissionOperation != null
    SettingsAction("系统日历", index, count, summary = status.displayText(), enabled = !busy) {
        dialog = CalendarDialog.SETTINGS
    }

    val backToSettings = { dialog = CalendarDialog.SETTINGS }
    when (dialog) {
        CalendarDialog.SETTINGS -> AlertDialog(
            onDismissRequest = { if (!busy) dialog = null },
            title = { Text("系统日历") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        SegmentedListItem(
                            checked = status.enabled,
                            onCheckedChange = { checked -> dialog = if (checked) CalendarDialog.ENABLE else CalendarDialog.DISABLE },
                            enabled = !busy && (status.available || status.enabled),
                            shapes = ListItemDefaults.segmentedShapes(0, 2),
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            supportingContent = { Text(if (status.available) "只读订阅提醒日历" else status.displayText()) },
                            trailingContent = { Switch(status.enabled, onCheckedChange = null) },
                        ) { Text("同步到系统日历") }
                        SettingsAction("日历提醒", 1, 2,
                            summary = calendarReminderOptions.filterKeys { it in status.minutes }.values.joinToString("、").ifEmpty { "仅显示日程" },
                            enabled = !busy && status.available,
                        ) {
                            selected = status.minutes.toIntArray()
                            dialog = CalendarDialog.REMINDERS
                        }
                    }
                    Text("日历应用独立发送这些提醒。", style = MaterialTheme.typography.bodyMedium)
                    val interrupted = retry != null && !busy
                    val problem = failure ?: status.problem ?: if (interrupted) "日历操作未完成，请重试" else null
                    val needsPermission = !status.permitted && retry != CalendarOperation.DISABLE &&
                        (status.enabled || retry == CalendarOperation.ENABLE || retry == CalendarOperation.REFRESH)
                    if (!busy && (problem != null || needsPermission)) {
                        Text(problem ?: "日历权限已撤回，请重新授权。", color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (needsPermission) {
                                TextButton(onClick = {
                                    requestPermission(retry ?: CalendarOperation.REFRESH)
                                }) { Text("授予日历权限") }
                                TextButton(onClick = {
                                    if (retry == null) retry = CalendarOperation.REFRESH
                                    if (!ReminderDiagnostics.openSettings(context, ReminderDiagnostics.applicationSettings(context))) {
                                        failure = "无法打开系统设置，请在系统设置中搜索 SubTrace"
                                    }
                                }) { Text("打开系统设置") }
                            } else {
                                TextButton(enabled = status.available || retry == CalendarOperation.DISABLE, onClick = {
                                    val operation = retry
                                    when {
                                        operation != null -> perform(operation)
                                        status.enabled -> perform(CalendarOperation.REFRESH)
                                        else -> dialog = CalendarDialog.ENABLE
                                    }
                                }) { Text("重试") }
                            }
                        }
                    }
                    if (busy) Text("正在处理…", style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = { TextButton(enabled = !busy, onClick = { dialog = null }) { Text("完成") } },
        )
        CalendarDialog.ENABLE -> ConfirmDialog(
            title = "开启日历同步",
            message = "SubTrace 会在本机创建 SubTrace 账户及只读的「订阅提醒」日历，将全部近期和未来有效的订阅日程同步到该日历。日程包含订阅名称、事项类型和时间。\n\n其他拥有日历读取权限的应用可能读取这些信息。日历应用独立发送提醒，与 SubTrace 应用通知分别设置。",
            confirm = "开启", dismiss = backToSettings,
        ) {
            backToSettings()
            requestPermission(CalendarOperation.ENABLE)
        }
        CalendarDialog.DISABLE -> ConfirmDialog(
            title = "关闭日历同步",
            message = "关闭后将移除本机专属 SubTrace 账户及其「订阅提醒」日历和日程。",
            confirm = "关闭并删除", dismiss = backToSettings, destructive = true,
        ) {
            backToSettings()
            perform(CalendarOperation.DISABLE)
        }
        CalendarDialog.REMINDERS -> AlertDialog(
            onDismissRequest = backToSettings,
            title = { Text("日历提醒") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    calendarReminderOptions.forEach { (minutes, label) ->
                        val checked = minutes in selected
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox) {
                                selected = if (it) selected + minutes else selected.filter { value -> value != minutes }.toIntArray()
                            },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            Text(label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = {
                backToSettings()
                perform(CalendarOperation.SAVE)
            }) { Text("保存") } },
            dismissButton = { TextButton(onClick = backToSettings) { Text("取消") } },
        )
        null -> Unit
    }
}
