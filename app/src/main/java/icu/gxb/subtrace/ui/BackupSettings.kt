package icu.gxb.subtrace.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import icu.gxb.subtrace.data.eventlog.RepositoryState
import icu.gxb.subtrace.domain.BackupPolicy
import icu.gxb.subtrace.platform.AutomaticBackups
import icu.gxb.subtrace.platform.BackupRun
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val backupTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackupSettings(policy: BackupPolicy, actions: LedgerActions) {
    val context = LocalContext.current.applicationContext
    val device by AutomaticBackups.state(context).collectAsStateWithLifecycle()
    val repository by actions.store.repositoryStatus.collectAsStateWithLifecycle()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val directory = device.directory
    val compiled = (repository as? RepositoryState.Ready)?.ledger
    val ledgerId = compiled?.facts?.ledgerId?.value.orEmpty()
    val authorized = remember(directory, lifecycle, ledgerId, device.failure) {
        AutomaticBackups.hasPermission(context, directory, ledgerId)
    }
    val passphraseConfigured = device.passphrase?.ledgerId == ledgerId
    var enableAfterSelection by rememberSaveable { mutableStateOf(false) }
    var selectionLedger by rememberSaveable { mutableStateOf("") }
    var edit by rememberSaveable { mutableStateOf<String?>(null) }
    var entered by rememberSaveable { mutableStateOf("") }
    var revoke by rememberSaveable { mutableStateOf(false) }
    var encryptionChoice by rememberSaveable { mutableStateOf(false) }
    var setEncryptionPassphrase by rememberSaveable { mutableStateOf(false) }
    fun updatePolicy(description: String, change: (BackupPolicy) -> BackupPolicy) {
        actions.update(description) { it.copy(backupPolicy = change(it.backupPolicy)) }
    }
    val pickDirectory = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val enable = enableAfterSelection
        val requestedLedger = selectionLedger
        enableAfterSelection = false
        selectionLedger = ""
        if (uri != null) actions.run {
            val confirmedLedger = actions.store.awaitCompiled().facts.ledgerId.value
            require(requestedLedger == confirmedLedger) { "账本已更新，请重新选择备份目录" }
            AutomaticBackups.selectDirectory(context, uri, confirmedLedger)
            if (enable) actions.commit("启用定时备份") { it.copy(backupPolicy = it.backupPolicy.copy(enabled = true)) }
            AutomaticBackups.schedule(context, actions.store.awaitState().backupPolicy, confirmedLedger)
            actions.tell("已授权备份目录")
        }
    }

    PreferenceSection("自动备份") {
        SegmentedListItem(checked = policy.enabled, onCheckedChange = { enabled ->
            if (enabled && !authorized) {
                enableAfterSelection = true
                selectionLedger = ledgerId
                pickDirectory.launch(null)
            } else updatePolicy(if (enabled) "启用定时备份" else "关闭定时备份") { it.copy(enabled = enabled) }
        }, enabled = !actions.busy, shapes = ListItemDefaults.segmentedShapes(0, 7),
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            trailingContent = { Switch(checked = policy.enabled, onCheckedChange = null) },
            supportingContent = {
                Text(when {
                    !policy.enabled -> "已关闭"
                    !authorized -> "等待授权目录"
                    policy.encrypted && !passphraseConfigured -> "等待设置本机口令"
                    else -> "由系统定时调度"
                })
            }) { Text("定时自动备份") }
        SettingsAction("备份目录", 1, 7, summary = directory?.takeIf { it.ledgerId == ledgerId }?.name ?: "尚未选择",
            value = when {
                policy.enabled && !authorized -> "授权目录"
                directory != null && !authorized -> "授权失效"
                else -> null
            }, enabled = !actions.busy) {
            enableAfterSelection = false
            selectionLedger = ledgerId
            pickDirectory.launch(null)
        }
        SettingsAction("备份间隔", 2, 7, value = "${policy.intervalDays} 天", enabled = !actions.busy) {
            edit = "备份间隔"; entered = policy.intervalDays.toString()
        }
        SettingsAction("保留数量", 3, 7, value = "${policy.retention} 份", summary = "每个账本最近的已验证备份", enabled = !actions.busy) {
            edit = "保留数量"; entered = policy.retention.toString()
        }
        SettingsAction("备份加密", 4, 7, value = when {
            !policy.encrypted -> "明文"
            !passphraseConfigured -> "设置本机口令"
            else -> "age"
        }, enabled = !actions.busy) {
            encryptionChoice = true
        }
        SettingsAction("立即备份", 5, 7, showChevron = false, enabled = authorized && (!policy.encrypted || passphraseConfigured) && !actions.busy) {
            actions.run {
                val message = when (val result = AutomaticBackups.run(context, actions.store, immediate = true)) {
                    is BackupRun.Saved -> if (result.cleanupFailed) "备份已保存，旧备份清理失败" else "已保存并验证备份"
                    BackupRun.Unchanged -> "当前版本已有完整备份"
                    is BackupRun.Failed -> result.failure.message
                    BackupRun.Disabled -> "自动备份已关闭"
                }
                actions.tell(message)
            }
        }
        SettingsAction("撤销目录授权", 6, 7, enabled = directory != null && !actions.busy) { revoke = true }
    }
    SettingsGroup("备份状态") {
        val last = device.lastSuccess?.takeIf { it.version.ledgerId == ledgerId }
        DetailLine("最近一次成功备份", last?.let { backupTime.format(Instant.ofEpochMilli(it.savedAt)) } ?: "尚未备份")
        last?.let { DetailLine("已备份版本", it.version.head) }
        val current = compiled != null && last != null && last.version.ledgerId == compiled.facts.ledgerId.value && last.version.head == compiled.facts.head?.value
        DetailLine("当前账本", if (current) "已备份当前版本" else "有内容尚未备份")
        if (directory != null && !authorized) DetailLine("目录状态", "请重新授权目录")
        device.failure?.let { DetailLine("最近任务状态", it.message) }
        Text("备份包含账本及修改历史。目录提供方可能根据其设置同步文件。", style = MaterialTheme.typography.bodySmall)
    }

    edit?.let { title ->
        val number = entered.toIntOrNull()?.takeIf { it in 1..30 }
        AlertDialog(onDismissRequest = { edit = null }, title = { Text(title) },
            text = { TextField(if (title == "备份间隔") "天数" else "份数", entered, { entered = it }, KeyboardType.Number,
                error = if (number == null) "请输入 1 至 30 的整数" else null) },
            confirmButton = { TextButton(enabled = number != null, onClick = {
                val value = requireNotNull(number)
                edit = null
                updatePolicy("修改$title") { existing -> if (title == "备份间隔") existing.copy(intervalDays = value) else existing.copy(retention = value) }
            }) { Text("保存") } }, dismissButton = { TextButton(onClick = { edit = null }) { Text("取消") } })
    }
    if (encryptionChoice) AlertDialog(onDismissRequest = { encryptionChoice = false }, title = { Text("自动备份加密") },
        text = { Text("使用 age 口令保护备份。本机通过 Android Keystore 安全保存自动备份口令。") },
        confirmButton = { TextButton(onClick = { encryptionChoice = false; setEncryptionPassphrase = true }) { Text("设置口令") } },
        dismissButton = { TextButton(onClick = {
            encryptionChoice = false
            actions.run {
                actions.commit("使用明文自动备份") { it.copy(backupPolicy = it.backupPolicy.copy(encrypted = false)) }
                AutomaticBackups.forgetPassphrase(context)
                actions.tell("已使用明文自动备份")
            }
        }) { Text("使用明文") } })
    if (setEncryptionPassphrase) BackupPassphraseDialog("设置自动备份口令", create = true, onDismiss = { setEncryptionPassphrase = false }) { passphrase ->
        setEncryptionPassphrase = false
        actions.run {
            val confirmedLedger = actions.store.awaitCompiled().facts.ledgerId.value
            require(confirmedLedger == ledgerId) { "账本已更新，请重新设置口令" }
            AutomaticBackups.setPassphrase(context, confirmedLedger, passphrase)
            if (!actions.store.awaitState().backupPolicy.encrypted) {
                actions.commit("启用自动备份加密") { it.copy(backupPolicy = it.backupPolicy.copy(encrypted = true)) }
            }
            AutomaticBackups.schedule(context, actions.store.awaitState().backupPolicy, confirmedLedger)
            actions.tell("已设置自动备份口令")
        }
    }
    if (revoke) ConfirmDialog("撤销备份目录授权", "将关闭定时备份并撤销目录的读写权限。已经保存的备份文件仍留在所选目录。", "撤销授权", { revoke = false }, destructive = true) {
        revoke = false
        actions.run {
            AutomaticBackups.revokeDirectory(context)
            actions.commit("关闭定时备份") { it.copy(backupPolicy = it.backupPolicy.copy(enabled = false)) }
            actions.tell("已撤销目录授权")
        }
    }
}
