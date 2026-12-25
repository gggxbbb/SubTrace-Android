package icu.gxb.subtrace.ui

import android.app.NotificationManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import icu.gxb.subtrace.platform.ReminderDiagnostics
import icu.gxb.subtrace.platform.ReminderDevice
import icu.gxb.subtrace.platform.ReminderOptions
import icu.gxb.subtrace.platform.ReminderTestKind
import icu.gxb.subtrace.platform.ReminderTestResult
import icu.gxb.subtrace.platform.RenewalReminders
import icu.gxb.subtrace.platform.publishReminderTest
import icu.gxb.subtrace.platform.rememberReminderPermission
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private enum class ReminderTimeField(val title: String) {
    EVENING("第二次提醒时间"), START("静默开始时间"), END("静默结束时间")
}

@Composable
internal fun ReminderCheckScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun openSettings(intent: android.content.Intent) {
        if (!ReminderDiagnostics.openSettings(context, intent)) {
            android.widget.Toast.makeText(context, "无法打开此设置，请在系统设置中搜索 SubTrace", android.widget.Toast.LENGTH_LONG).show()
        }
    }
    val permission = rememberReminderPermission()
    var system by remember(context) { mutableStateOf(ReminderDiagnostics.systemStatus(context)) }
    var options by remember(context) { mutableStateOf(ReminderDevice.options(context)) }
    var health by remember(context) { mutableStateOf(ReminderDevice.status(context)) }
    var immediate by remember(context) { mutableStateOf(ReminderDiagnostics.result(context, ReminderTestKind.IMMEDIATE)) }
    var scheduled by remember(context) { mutableStateOf(ReminderDiagnostics.result(context, ReminderTestKind.SCHEDULED)) }
    fun refresh() {
        system = ReminderDiagnostics.systemStatus(context)
        options = ReminderDevice.options(context)
        health = ReminderDevice.status(context)
        immediate = ReminderDiagnostics.result(context, ReminderTestKind.IMMEDIATE)
        scheduled = ReminderDiagnostics.result(context, ReminderTestKind.SCHEDULED)
    }
    LifecycleResumeEffect(context) {
        refresh()
        onPauseOrDispose { }
    }
    LaunchedEffect(context) {
        merge(ReminderDevice.changes(context), ReminderDiagnostics.changes(context)).conflate().collect { refresh() }
    }
    var testChannel by rememberSaveable { mutableStateOf(RenewalReminders.CHANNEL_ID) }

    ScrollPage {
        PreferenceSection("通知状态") {
            SettingsAction("应用通知", 0, 3, value = enabledText(system.notificationsEnabled)) {
                if (system.notificationsEnabled) openSettings(ReminderDiagnostics.applicationNotificationSettings(context))
                else permission.open()
            }
            system.channels.forEachIndexed { index, channel ->
                val status = when {
                    channel.importance == NotificationManager.IMPORTANCE_NONE -> "已关闭"
                    channel.importance < NotificationManager.IMPORTANCE_DEFAULT -> "静音"
                    channel.importance >= NotificationManager.IMPORTANCE_HIGH -> "高重要性"
                    else -> "默认重要性"
                }
                SettingsAction(channelName(channel.id), index + 1, 3, value = status,
                    summary = if (channel.importance == NotificationManager.IMPORTANCE_NONE) null
                    else if (channel.sound && channel.importance >= NotificationManager.IMPORTANCE_DEFAULT) "声音已开启" else "声音已关闭") {
                    openSettings(ReminderDiagnostics.channelSettings(context, channel.id))
                }
            }
        }
        PreferenceSection("提醒运行记录") {
            CheckDetails {
                DetailLine("下次计划时刻", diagnosticTime(health.nextAt))
                DetailLine("上次实际触发", diagnosticTime(health.triggeredAt))
                DetailLine("上次请求发布", diagnosticTime(health.publishedAt))
                health.problem?.let { DetailLine("运行状态", it) }
            }
        }
        PreferenceSection("电源与后台") {
            SettingsAction("应用后台活动", 0, 3, value = when (system.backgroundRestricted) {
                true -> "受限"
                false -> "未受限"
                null -> "请核对"
            }) { openSettings(ReminderDiagnostics.applicationSettings(context)) }
            SettingsAction("电池优化", 1, 3, value = if (system.batteryOptimizationExempt) "已豁免" else "已启用") {
                openSettings(ReminderDiagnostics.applicationSettings(context))
            }
            SettingsAction("省电模式", 2, 3, value = enabledText(system.powerSaveMode)) {
                openSettings(android.content.Intent(android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS))
            }
            val guide = system.vendor
            if (guide != null) {
                CheckDetails {
                    Text(guide.brand, style = MaterialTheme.typography.titleMedium)
                    Text("请在系统设置核对 SubTrace 的相关选项。${guide.instructions}", style = MaterialTheme.typography.bodyMedium)
                    Text("允许后台活动可能增加耗电量。", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { openSettings(ReminderDiagnostics.applicationSettings(context)) }) { Text("打开应用详情") }
                }
            }
        }
        PreferenceSection("自检") {
            Text("测试渠道", Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelLarge)
            FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                system.channels.forEach { channel ->
                    FilterChip(selected = testChannel == channel.id, onClick = { testChannel = channel.id },
                        modifier = Modifier.testTag("reminder_test_channel_${channel.id}"),
                        label = { Text(channelName(channel.id)) })
                }
            }
            TestResultCard("立即测试通知", "检查通知声音、横幅及通知栏显示。", immediate, "发送测试通知",
                start = { scope.launch(Dispatchers.IO) { publishReminderTest(context, null, testChannel) } },
                confirm = { result -> scope.launch(Dispatchers.IO) { ReminderDiagnostics.confirm(context, ReminderTestKind.IMMEDIATE, result.id) } })
            TestResultCard("锁屏定时测试", if (options.exact && system.exactAlarmAllowed) {
                "目标为两分钟后，请返回桌面并锁屏。"
            } else "目标为两分钟后，普通调度可能延迟。请返回桌面并锁屏。", scheduled, "预约两分钟后测试",
                pendingStatus = scheduled?.takeIf { it.triggeredAt == null }?.let {
                    if (health.testAt == it.plannedAt) "等待系统触发" else "计划已取消或尚未登记，请重新测试"
                },
                start = { scope.launch(Dispatchers.IO) { ReminderDiagnostics.scheduleTest(context, testChannel) } },
                confirm = { result -> scope.launch(Dispatchers.IO) { ReminderDiagnostics.confirm(context, ReminderTestKind.SCHEDULED, result.id) } })
            if (system.interruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                system.interruptionFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN) {
                Text("系统免打扰已开启，声音及横幅可能受限。", Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }

}

@Composable
internal fun DeviceReminderSettings(index: Int, count: Int) {
    val context = LocalContext.current
    var options by remember(context) { mutableStateOf(ReminderDevice.options(context)) }
    var allowed by remember(context) { mutableStateOf(ReminderDiagnostics.systemStatus(context).exactAlarmAllowed) }
    var picking by rememberSaveable { mutableStateOf<ReminderTimeField?>(null) }
    LifecycleResumeEffect(context) {
        allowed = ReminderDiagnostics.systemStatus(context).exactAlarmAllowed
        options = ReminderDevice.options(context)
        onPauseOrDispose { }
    }
    fun update(transform: (ReminderOptions) -> ReminderOptions) {
        val updated = transform(ReminderDevice.options(context))
        ReminderDevice.updateOptions(context, updated)
        options = updated
    }
    fun requestAlarmAccess() {
        if (Build.VERSION.SDK_INT >= 31 && !ReminderDiagnostics.openSettings(context, ReminderDiagnostics.exactAlarmSettings(context))) {
            android.widget.Toast.makeText(context, "请在系统设置中授权闹钟和提醒", android.widget.Toast.LENGTH_LONG).show()
        }
    }
    CheckSwitch("准时提醒", index, count, options.exact,
        if (options.exact && !allowed) "等待系统授权，当前使用普通调度" else "尽量在指定分钟发送提醒") { checked ->
        update { it.copy(exact = checked) }
        if (checked && !allowed) requestAlarmAccess()
    }
    val second = if (Build.VERSION.SDK_INT >= 31) {
        SettingsAction("闹钟和提醒授权", index + 1, count, value = if (allowed) "已授权" else "未授权") { requestAlarmAccess() }
        index + 2
    } else index + 1
    SettingsAction("第二次提醒时间", second, count, value = options.evening.toString(),
        summary = "重要事项距上次提醒不足四小时会跳过") { picking = ReminderTimeField.EVENING }
    CheckSwitch("静默时间", second + 1, count, options.quiet, "静默时段内暂停自动提醒") { checked ->
        update { it.copy(quiet = checked) }
    }
    SettingsAction("静默开始时间", second + 2, count, value = options.quietStart.toString(), enabled = options.quiet) {
        picking = ReminderTimeField.START
    }
    SettingsAction("静默结束时间", second + 3, count, value = options.quietEnd.toString(), enabled = options.quiet) {
        picking = ReminderTimeField.END
    }
    picking?.let { field ->
        val initial = when (field) {
            ReminderTimeField.EVENING -> options.evening
            ReminderTimeField.START -> options.quietStart
            ReminderTimeField.END -> options.quietEnd
        }
        ReminderTimeDialog(field, initial, options, dismiss = { picking = null }) { time ->
            update { current ->
                when (field) {
                    ReminderTimeField.EVENING -> current.copy(evening = time)
                    ReminderTimeField.START -> current.copy(quietStart = time)
                    ReminderTimeField.END -> current.copy(quietEnd = time)
                }
            }
            picking = null
        }
    }
}

@Composable
private fun CheckSwitch(title: String, index: Int, count: Int, checked: Boolean, summary: String, change: (Boolean) -> Unit) {
    SegmentedListItem(
        checked = checked,
        onCheckedChange = change,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
        supportingContent = { Text(summary) },
    ) { Text(title) }
}

@Composable
private fun CheckDetails(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
private fun TestResultCard(title: String, summary: String, result: ReminderTestResult?, actionLabel: String,
                           pendingStatus: String? = null, start: () -> Unit, confirm: (ReminderTestResult) -> Unit) {
    CheckDetails {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(summary, style = MaterialTheme.typography.bodyMedium)
        FilledTonalButton(onClick = start) { Text(actionLabel) }
        result?.let {
            DetailLine("渠道", channelName(it.channelId))
            DetailLine("计划时刻", diagnosticTime(it.plannedAt))
            DetailLine("实际触发", diagnosticTime(it.triggeredAt))
            DetailLine("请求发布", diagnosticTime(it.publishedAt))
            DetailLine("用户确认", diagnosticTime(it.confirmedAt))
            (it.problem ?: pendingStatus)?.let { problem -> DetailLine("测试状态", problem) }
            if (it.publishedAt != null && it.confirmedAt == null) {
                TextButton(onClick = { confirm(it) }) { Text("确认已收到") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderTimeDialog(field: ReminderTimeField, initial: LocalTime, options: ReminderOptions, dismiss: () -> Unit, save: (LocalTime) -> Unit) {
    val picker = rememberTimePickerState(initial.hour, initial.minute, is24Hour = true)
    val time = LocalTime.of(picker.hour, picker.minute)
    val valid = when (field) {
        ReminderTimeField.EVENING -> true
        ReminderTimeField.START -> time != options.quietEnd
        ReminderTimeField.END -> time != options.quietStart
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text(field.title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TimeInput(picker)
            if (!valid) Text("静默开始与结束时间需要不同。", color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = { TextButton(onClick = { save(time) }, enabled = valid) { Text("保存") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}

private fun enabledText(enabled: Boolean) = if (enabled) "已开启" else "已关闭"

private fun channelName(id: String) = if (id == RenewalReminders.IMPORTANT_CHANNEL_ID) "重要提醒" else "普通提醒"

private fun diagnosticTime(epochMillis: Long?) = epochMillis?.let {
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(it))
} ?: "暂无记录"
