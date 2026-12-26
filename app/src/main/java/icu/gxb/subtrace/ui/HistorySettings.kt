package icu.gxb.subtrace.ui

import android.content.ContentResolver
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Switch
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.nonInteractiveScrollbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.core.content.pm.PackageInfoCompat
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import icu.gxb.subtrace.R
import icu.gxb.subtrace.data.ChangeKind
import icu.gxb.subtrace.data.ImportKind
import icu.gxb.subtrace.data.ImportPreview
import icu.gxb.subtrace.data.eventlog.EffectiveFact
import icu.gxb.subtrace.data.eventlog.LedgerEventCodec
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.LedgerMergeConflict
import icu.gxb.subtrace.data.eventlog.MergeChoice
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.data.eventlog.screenUnit
import icu.gxb.subtrace.domain.containsSuspectedCredential
import icu.gxb.subtrace.data.PlanCostChange
import icu.gxb.subtrace.data.PlanCostSnapshot
import icu.gxb.subtrace.data.RecordDiff
import icu.gxb.subtrace.data.PriceHistoryRecord
import icu.gxb.subtrace.data.LedgerFactHistoryRecord
import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.data.RecordRef
import icu.gxb.subtrace.data.RestorePreview
import icu.gxb.subtrace.data.Revision
import icu.gxb.subtrace.data.RevisionAction
import icu.gxb.subtrace.data.relatedPlanPayments
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.BackupPolicy
import icu.gxb.subtrace.domain.ReminderPolicy
import icu.gxb.subtrace.domain.BusinessSettings
import icu.gxb.subtrace.domain.PresentationPreferences
import icu.gxb.subtrace.platform.AgendaWidgets
import icu.gxb.subtrace.data.StagedBackup
import icu.gxb.subtrace.data.AgeBackupFiles
import icu.gxb.subtrace.data.BackupPassphraseRequired
import icu.gxb.subtrace.data.BackupVerificationException
import icu.gxb.subtrace.platform.AutomaticBackups
import icu.gxb.subtrace.platform.BackupFailure
import icu.gxb.subtrace.domain.FieldTemplate
import icu.gxb.subtrace.domain.Budget
import icu.gxb.subtrace.domain.ServiceTemplate
import icu.gxb.subtrace.domain.availableFieldTemplates
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundleReceipt
import icu.gxb.subtrace.domain.FxSettings
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.Rate
import icu.gxb.subtrace.data.subscriptionRecord
import icu.gxb.subtrace.data.bundleRecord
import icu.gxb.subtrace.data.bundleReceiptRecord
import icu.gxb.subtrace.domain.includedInReports
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.platform.RenewalNotificationPermission
import icu.gxb.subtrace.platform.ReminderTiming
import icu.gxb.subtrace.platform.rememberReminderPermission
import icu.gxb.subtrace.platform.iconDescription
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun HistoryScreen(actions: LedgerActions, record: RecordRef?, initialRevisionId: String?,
                          openRevision: (String) -> Unit, openSnapshot: (Revision) -> Unit) {
    val zone = LocalLedger.current.businessSettings.zone
    val history by actions.store.history.collectAsStateWithLifecycle(initialValue = null)
    val revisions = history
    if (revisions == null) {
        LoadingLedger()
        return
    }
    var selectedKind by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedId by rememberSaveable { mutableStateOf("") }
    var expandedId by rememberSaveable { mutableStateOf(initialRevisionId) }
    var query by rememberSaveable { mutableStateOf("") }
    var revertingId by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = record ?: selectedKind?.let { RecordRef(RecordKind.valueOf(it), selectedId) }
    var restoringRevisionId by rememberSaveable { mutableStateOf<String?>(null) }
    var restoringHead by rememberSaveable { mutableStateOf<String?>(null) }
    var restoringDataset by rememberSaveable { mutableStateOf<String?>(null) }
    var restoration by remember(restoringRevisionId, selected) { mutableStateOf<RestorePreview?>(null) }
    val dismissRestore = {
        restoringRevisionId = null
        restoringHead = null
        restoringDataset = null
    }
    LaunchedEffect(restoringRevisionId, selected) {
        restoringRevisionId?.let { id ->
            if (revisions.none { it.id == id }) {
                dismissRestore()
                actions.tell("账本已更新，请重新预览")
            } else {
                val preview = try {
                    actions.store.previewRestore(id, selected)
                } catch (invalid: IllegalArgumentException) {
                    dismissRestore()
                    actions.tell(invalid.message ?: "无法预览恢复")
                    return@let
                }
                if (restoringHead == null || (restoringHead == preview.expectedHead && restoringDataset == preview.expectedDataset)) {
                    restoringHead = preview.expectedHead
                    restoringDataset = preview.expectedDataset
                    restoration = preview
                } else {
                    dismissRestore()
                    actions.tell("账本已更新，请重新预览")
                }
            }
        }
    }
    val names = remember(revisions) { historyNames(revisions) }
    val templatesByRevision = remember(revisions) { historyFieldTemplates(revisions) }
    val searchIndex = remember(revisions, names, templatesByRevision, zone) {
        lazy { historySearchIndex(revisions, names, templatesByRevision, zone) }
    }
    val terms = remember(query) { query.trim().split(Regex("\\s+")).filter(String::isNotEmpty) }
    var matches by remember(terms, searchIndex) { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(terms, searchIndex) {
        if (terms.isNotEmpty()) matches = withContext(Dispatchers.Default) {
            searchIndex.value.filterValues { words -> terms.all { words.contains(it, ignoreCase = true) } }.keys
        }
    }
    val days = remember(revisions, selected, matches, terms, zone) {
        val related = if (selected?.kind == RecordKind.PAYMENT) {
            val upgraded = revisions.asSequence().flatMap { it.changes }.filter { it.record.kind == RecordKind.PAYMENT }
                .flatMap { sequenceOf(it.before, it.after).filterNotNull() }
                .map { Json.decodeFromString<Payment>(it) }.filter { it.upgrade != null }.toList()
            relatedPlanPayments(setOf(selected.id), upgraded, includeSources = true)
        } else emptySet()
        revisions.mapNotNull { revision ->
            if (terms.isNotEmpty() && matches?.contains(revision.id) != true) return@mapNotNull null
            revision.changesFor(selected, related).takeIf { it.isNotEmpty() || selected == null }?.let { revision to it }
        }.groupBy { (revision, _) -> HISTORY_DAY.withZone(zone).format(Instant.ofEpochMilli(revision.occurredAt)) }
    }
    if (revisions.isEmpty()) {
        EmptyPage("暂无修改记录", ImageVector.vectorResource(R.drawable.ic_history))
        return
    }

    val list = rememberLazyListState()
    var positioned by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(initialRevisionId, days) {
        if (initialRevisionId != null && !positioned) {
            var index = 1
            for (rows in days.values) {
                index++
                val row = rows.indexOfFirst { it.first.id == initialRevisionId }
                if (row >= 0) {
                    list.scrollToItem(index + row)
                    positioned = true
                    break
                }
                index += rows.size
            }
        }
    }
    val indicator = list.scrollIndicatorState
    val scrollbar = if (indicator == null) Modifier else Modifier.nonInteractiveScrollbar(indicator, Orientation.Vertical)
    val motion = MaterialTheme.motionScheme
    val expansion = updateTransition(expandedId, label = "历史差异")
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val side = if (maxWidth >= 600.dp) 24.dp else 16.dp
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxWidth().then(scrollbar), state = list,
            contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            item(key = "search") {
                TextField("搜索修改历史", query, { query = it }, imeAction = ImeAction.Done, checkCredentials = false)
            }
            if (selected != null) item {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    Section(names[selected] ?: selected.kind.title())
                    if (record == null) TextButton(onClick = {
                        selectedKind = null
                        expandedId = null
                    }) { Text("全部记录") }
                }
            }
            if (days.isEmpty()) item { Text(when {
                terms.isEmpty() -> "暂无修改记录"
                matches == null -> "正在查找…"
                else -> "没有匹配的操作"
            }, Modifier.padding(vertical = 16.dp)) }
            days.forEach { (day, revisionsOfDay) ->
                item(key = "day/$day") {
                    Column(Modifier.padding(top = 12.dp, bottom = 8.dp)) { Section(day) }
                }
                revisionsOfDay.forEachIndexed { index, (revision, differences) ->
                    val expanded = expandedId == revision.id
                    item(key = revision.id) {
                        SegmentedListItem(onClick = { expandedId = if (expanded) null else revision.id },
                            shapes = ListItemDefaults.segmentedShapes(index, revisionsOfDay.size),
                            modifier = Modifier.animateItem(motion.fastEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec())
                                .semantics { stateDescription = if (expanded) "已展开" else "已收起" },
                            supportingContent = { Text("${HISTORY_CLOCK.withZone(zone).format(Instant.ofEpochMilli(revision.occurredAt))} · ${summarize(differences)}") },
                            trailingContent = { DisclosureArrow(expanded) }) {
                            Text(revision.description)
                        }
                    }
                    if (revision.id == expansion.currentState || revision.id == expansion.targetState) {
                        item(key = "restore/${revision.id}") {
                            val deleted = differences.any { it.record == selected && it.kind == ChangeKind.DELETED }
                            expansion.RevisionSection(revision.id) {
                                Column(Modifier.padding(horizontal = 12.dp)) {
                                    if (revision.action == RevisionAction.REVERT) {
                                        revisions.find { it.id == revision.restoredFrom }?.let { original ->
                                            TextButton(onClick = { openRevision(original.id) }) { Text("原操作 · ${original.description}") }
                                        }
                                    }
                                    revisions.filter { it.action == RevisionAction.REVERT && it.restoredFrom == revision.id }.forEach { undo ->
                                        TextButton(onClick = { openRevision(undo.id) }) { Text("撤销记录 · ${revisionTime(undo.occurredAt, zone)}") }
                                    }
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        FilledTonalButton(enabled = !actions.busy, onClick = { revertingId = revision.id }) { Text("撤销此次操作") }
                                        TextButton(onClick = { openSnapshot(revision) }) { Text("查看当时账本") }
                                        TextButton(enabled = !actions.busy, onClick = { restoringRevisionId = revision.id }) {
                                            Text(if (deleted) "恢复删除前版本" else "恢复此版本")
                                        }
                                    }
                                }
                            }
                        }
                        items(differences, key = { "${revision.id}/${it.record.kind}/${it.record.id}" }) { difference ->
                            expansion.RevisionSection(revision.id) {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    HistoryDifference(difference, names, templatesByRevision.getValue(revision.id))
                                    if (selected == null) TextButton(onClick = {
                                        selectedKind = difference.record.kind.name
                                        selectedId = difference.record.id
                                    }) { Text("查看记录历史") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    revertingId?.let { id -> RevertDialog(id, actions, names, LocalLedger.current.availableFieldTemplates()) { revertingId = null } }
    restoration?.let { preview ->
        AlertDialog(
            onDismissRequest = { if (!actions.busy) dismissRestore() },
            title = { Text("恢复此版本") },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item { Text("恢复到 ${revisionTime(preview.revision.occurredAt, zone)}，并保存为新的版本。") }
                    item { Text(summarize(preview.changes)) }
                    items(preview.changes, key = { "${it.record.kind}/${it.record.id}" }) {
                        HistoryDifference(it, names, templatesByRevision[preview.revision.id].orEmpty())
                    }
                    items(preview.planEffects, key = { "plan/${it.paymentId}" }) { PlanCostDifference(it) }
                }
            },
            confirmButton = { TextButton(enabled = !actions.busy, onClick = {
                actions.run {
                    if (!actions.confirmCredentials(preview.credentialLocations, LedgerActions.CredentialAction.HISTORY)) return@run
                    actions.store.restore(preview, credentialsConfirmed = true)
                    dismissRestore()
                    expandedId = null
                    actions.tell("已保存恢复版本")
                }
            }) { Text("恢复") } },
            dismissButton = { TextButton(enabled = !actions.busy, onClick = dismissRestore) { Text("取消") } },
        )
    }
}

@Composable
internal fun PlanCostDifference(change: PlanCostChange) {
    val previous = change.before
    val next = change.after
    fun summary(snapshot: PlanCostSnapshot): String = buildList {
        add(snapshot.endDay?.let { "${if (snapshot.lifetime) "权益结束" else "到期"} ${dateText(it)}" } ?: "终身权益")
        snapshot.serviceCost?.let { add("期间摊销 ${displayAmount(it, snapshot.currency)}") }
        snapshot.transfer?.let { add("转入 ${displayAmount(it, snapshot.currency)}") }
        snapshot.loss?.let { add("未抵扣成本 ${displayAmount(it, snapshot.currency)}") }
    }.joinToString(" · ")
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(requireNotNull(next ?: previous).name, style = MaterialTheme.typography.titleSmall)
        previous?.let { DetailLine("变更前", summary(it)) }
        next?.let { DetailLine("变更后", summary(it)) } ?: Text("移除本期权益", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Transition<String?>.RevisionSection(id: String, content: @Composable () -> Unit) {
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(visible = { it == id },
        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.fastEffectsSpec()),
        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec())) {
        content()
    }
}

@Composable
internal fun HistoryDifference(difference: RecordDiff, names: Map<RecordRef, String>, templates: Map<String, FieldTemplate>) {
    val fields = remember(difference, names, templates) { fieldsChanged(difference, names, templates) }
    val action = when (difference.kind) {
        ChangeKind.ADDED -> "新增"
        ChangeKind.UPDATED -> "修改"
        ChangeKind.DELETED -> "删除"
    }
    val kind = difference.record.kind.title()
    val name = recordName(difference, names)
    val heading = if (name.isBlank() || name == kind) "$action$kind" else "$action$kind · $name"
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(heading, style = MaterialTheme.typography.titleSmall)
        for ((label, value) in fields) DetailLine(label, value)
    }
}

internal class PendingImport {
    var restoredPage by mutableStateOf<Page?>(null)
    var preview by mutableStateOf<ImportPreview?>(null)
        private set
    var safetySaved by mutableStateOf(false)
    var manualExport by mutableStateOf<StagedBackup?>(null)
    var manualExportLaunched by mutableStateOf(false)
    var encryptedUri by mutableStateOf<Uri?>(null)
    var encryptionError by mutableStateOf<String?>(null)
    var safetyPassphrase: String? = null

    fun show(value: ImportPreview?) {
        preview = value
        safetySaved = false
    }
}

@Composable
internal fun SettingsScreen(
    state: LedgerState, actions: LedgerActions, pendingImport: PendingImport,
    ledgerId: String,
    showHistory: () -> Unit, showCategories: () -> Unit, showFieldTemplates: () -> Unit, showReminderCheck: () -> Unit,
    showServiceTemplates: () -> Unit,
    launchImport: () -> Unit,
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    var about by rememberSaveable { mutableStateOf<String?>(null) }
    var manualPassphraseDialog by rememberSaveable { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    val applicationName = remember(context) { context.applicationInfo.loadLabel(context.packageManager).toString() }
    val packageInfo = remember(context) {
        val packages = context.packageManager
        if (Build.VERSION.SDK_INT >= 33) {
            packages.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            packages.getPackageInfo(context.packageName, 0)
        }
    }

    fun completeExport(uri: Uri?) {
        val staged = pendingImport.manualExport
        pendingImport.manualExport = null
        pendingImport.manualExportLaunched = false
        if (uri == null) staged?.let(actions.store::discardBackup)
        else if (staged == null) actions.tell("备份会话已结束，请重新导出")
        else actions.run {
            try {
                val version = actions.store.writeBackup(staged, resolver, uri)
                AutomaticBackups.recordManualBackup(context, version, uri)
                actions.tell("已导出备份")
            } catch (error: BackupVerificationException) {
                AutomaticBackups.recordManualFailure(context, BackupFailure.VERIFY)
                throw error
            } catch (error: SecurityException) {
                AutomaticBackups.recordManualFailure(context, BackupFailure.DIRECTORY)
                throw error
            } catch (error: IOException) {
                AutomaticBackups.recordManualFailure(context, BackupFailure.WRITE)
                throw error
            } finally { actions.store.discardBackup(staged) }
        }
    }
    val exportDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(JSONL_MEDIA_TYPE), ::completeExport)
    val exportEncrypted = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(AgeBackupFiles.MEDIA_TYPE), ::completeExport)
    fun prepareExport(passphrase: String? = null) = actions.run {
        pendingImport.manualExport?.let(actions.store::discardBackup)
        pendingImport.manualExport = null
        pendingImport.manualExportLaunched = false
        try { pendingImport.manualExport = actions.store.stageBackup(passphrase) }
        catch (error: BackupVerificationException) {
            AutomaticBackups.recordManualFailure(context, BackupFailure.VERIFY)
            throw error
        } catch (error: IOException) {
            AutomaticBackups.recordManualFailure(context, if (passphrase == null) BackupFailure.LEDGER else BackupFailure.WRITE)
            throw error
        }
    }
    LaunchedEffect(pendingImport.manualExport) {
        val staged = pendingImport.manualExport
        if (staged != null && !pendingImport.manualExportLaunched) {
            pendingImport.manualExportLaunched = true
            if (staged.version.encrypted) exportEncrypted.launch(staged.version.filename()) else exportDocument.launch(staged.version.filename())
        }
    }

    ScrollPage {
        ThemeSetting(state, actions)
        WidgetSetting(ledgerId, actions)
        BusinessTimezoneSetting(state, actions)
        ReminderSettings(state, actions, showReminderCheck)
        ExchangeSettings(state, actions)
        PreferenceSection("账本与备份") {
            SettingsAction("分类管理", 0, 7, icon = R.drawable.ic_filter_list, enabled = !actions.busy, onClick = showCategories)
            SettingsAction("服务模板", 1, 7, icon = R.drawable.ic_subscriptions, enabled = !actions.busy, onClick = showServiceTemplates)
            SettingsAction("字段模板", 2, 7, icon = R.drawable.ic_layers, enabled = !actions.busy, onClick = showFieldTemplates)
            SettingsAction("修改历史", 3, 7, icon = R.drawable.ic_history, enabled = !actions.busy, onClick = showHistory)
            SettingsAction("导出备份", 4, 7, summary = "明文 JSONL，包含账本与修改历史", icon = R.drawable.ic_file_download, enabled = !actions.busy, showChevron = false) {
                prepareExport()
            }
            SettingsAction("导出加密备份", 5, 7, icon = R.drawable.ic_file_download, enabled = !actions.busy) {
                manualPassphraseDialog = true
            }
            SettingsAction("导入备份", 6, 7, icon = R.drawable.ic_file_upload, enabled = !actions.busy, showChevron = false) {
                launchImport()
            }
        }
        BackupSettings(state.backupPolicy, actions)
        PreferenceSection("关于") {
            SettingsAction("应用版本", 0, 4, value = packageInfo.versionName, summary = "$applicationName · 本地订阅账本") { about = "app" }
            SettingsAction("GitHub 项目", 1, 4, summary = PROJECT_URL) {
                actions.run { uriHandler.openUri(PROJECT_URL) }
            }
            SettingsAction("账本概况", 2, 4) { about = "ledger" }
            SettingsAction("隐私协议", 3, 4) {
                actions.run { uriHandler.openUri("$PROJECT_URL/blob/main/PRIVACY.md") }
            }
        }
    }

    if (manualPassphraseDialog) BackupPassphraseDialog("导出加密备份", create = true, onDismiss = { manualPassphraseDialog = false }) { passphrase ->
        manualPassphraseDialog = false
        prepareExport(passphrase)
    }
    val dismissAbout = { about = null }
    when (about) {
        "app" -> AlertDialog(
            onDismissRequest = dismissAbout,
            title = { Text(applicationName) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("个人订阅账本，用于记录服务日期、付款和套餐变更。")
                    packageInfo.versionName?.let { DetailLine("版本号", it) }
                    DetailLine("构建号", PackageInfoCompat.getLongVersionCode(packageInfo).toString())
                    DetailLine("应用包名", context.packageName)
                }
            },
            confirmButton = { TextButton(onClick = dismissAbout) { Text("关闭") } },
        )
        "ledger" -> {
            val history by actions.store.history.collectAsStateWithLifecycle(initialValue = null)
            AlertDialog(
                onDismissRequest = dismissAbout,
                title = { Text("账本概况") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        DetailLine("订阅", state.subscriptions.size.toString())
                        DetailLine("付费记录", state.payments.size.toString())
                        DetailLine("联合会员", state.bundles.size.toString())
                        DetailLine("历史版本", history?.size?.toString() ?: "正在读取")
                    }
                },
                confirmButton = { TextButton(onClick = dismissAbout) { Text("关闭") } },
            )
        }
    }

}

@Composable
internal fun rememberBackupImport(actions: LedgerActions, pendingImport: PendingImport): () -> Unit {
    val resolver = LocalContext.current.contentResolver
    val incoming = pendingImport.preview
    val safetySaved = pendingImport.safetySaved
    var safetyMode by rememberSaveable { mutableStateOf(false) }
    var safetyPassphraseDialog by rememberSaveable { mutableStateOf(false) }
    fun readImport(uri: Uri, passphrase: String? = null) = actions.run {
        val backup = try { actions.store.readBackup(resolver, uri, passphrase) }
        catch (_: BackupPassphraseRequired) {
            pendingImport.encryptedUri = uri
            pendingImport.encryptionError = null
            return@run
        } catch (error: IOException) {
            if (passphrase == null) throw error
            pendingImport.encryptionError = "无法解密备份，请检查口令与文件完整性"
            return@run
        } catch (error: IllegalArgumentException) {
            if (passphrase == null) throw error
            pendingImport.encryptionError = "备份无效，请检查文件完整性"
            return@run
        }
        pendingImport.encryptedUri = null
        pendingImport.encryptionError = null
        try {
            val preview = actions.store.previewImport(backup)
            if (preview.kind == ImportKind.CURRENT) {
                actions.store.discardBackup(backup)
                actions.tell("当前账本已包含此备份")
            } else {
                pendingImport.preview?.let(actions.store::discardImport)
                pendingImport.show(preview)
            }
        } catch (error: Exception) {
            actions.store.discardBackup(backup)
            throw error
        }
    }
    val importDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) readImport(uri)
    }
    fun completeSafety(uri: Uri?, encrypted: Boolean) {
        val preview = incoming
        val passphrase = pendingImport.safetyPassphrase
        pendingImport.safetyPassphrase = null
        if (uri != null && preview != null) actions.run {
            require(!encrypted || passphrase != null) { "安全备份会话已结束，请重新导出" }
            actions.store.exportSafetyBackup(preview, resolver, uri, passphrase)
            pendingImport.safetySaved = true
        }
    }
    val safetyDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(JSONL_MEDIA_TYPE)) { completeSafety(it, false) }
    val safetyEncrypted = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(AgeBackupFiles.MEDIA_TYPE)) { completeSafety(it, true) }
    fun launchSafety(passphrase: String?) {
        val preview = pendingImport.preview ?: return
        val time = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val name = "SubTrace-safety-$time-${preview.expectedDataset?.take(8)}-${preview.expectedHead?.take(8)}-${icu.gxb.subtrace.platform.newId().takeLast(8)}.jsonl"
        pendingImport.safetyPassphrase = passphrase
        if (passphrase == null) safetyDocument.launch(name) else safetyEncrypted.launch("$name.age")
    }
    pendingImport.encryptedUri?.let { uri ->
        BackupPassphraseDialog("解密备份", create = false, onDismiss = {
            if (!actions.busy) {
                pendingImport.encryptedUri = null
                pendingImport.encryptionError = null
            }
        }, busy = actions.busy, error = pendingImport.encryptionError) { passphrase ->
            pendingImport.encryptionError = null
            readImport(uri, passphrase)
        }
    }
    incoming?.let { preview ->
        ImportDialog(preview, safetySaved, actions.busy, dismiss = {
            actions.store.discardImport(preview)
            pendingImport.show(null)
        },
            exportSafety = { safetyMode = true },
            resolve = { choices -> actions.run { pendingImport.show(actions.store.resolveImport(preview, choices)) } },
            apply = {
                actions.run {
                    if (!actions.confirmCredentials(preview.credentialLocations, LedgerActions.CredentialAction.IMPORT)) return@run
                    actions.store.applyImport(preview, safetySaved, credentialsConfirmed = true)
                    actions.store.discardImport(preview)
                    pendingImport.show(null)
                    val settings = actions.store.awaitCompiled().settings
                    pendingImport.restoredPage = Page.valueOf(icu.gxb.subtrace.data.eventlog.presentationPreferences(settings).defaultPage)
                    actions.tell(if (preview.kind == ImportKind.OLDER) "已保存恢复版本" else "已导入备份")
                }
            },
        )
    }
    if (safetyMode) AlertDialog(onDismissRequest = { safetyMode = false }, title = { Text("导出安全备份") },
        text = { Text("请选择当前账本安全备份的文件格式。") },
        confirmButton = { TextButton(onClick = { safetyMode = false; safetyPassphraseDialog = true }) { Text("加密备份") } },
        dismissButton = { TextButton(onClick = { safetyMode = false; launchSafety(null) }) { Text("明文备份") } })
    if (safetyPassphraseDialog) BackupPassphraseDialog("加密安全备份", create = true, onDismiss = { safetyPassphraseDialog = false }) { passphrase ->
        safetyPassphraseDialog = false
        launchSafety(passphrase)
    }
    return { importDocument.launch(arrayOf(JSONL_MEDIA_TYPE, "application/json", "text/plain", "application/octet-stream")) }
}

@Composable
internal fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Section(title)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BusinessTimezoneSetting(state: LedgerState, actions: LedgerActions) {
    var picking by rememberSaveable { mutableStateOf(false) }
    PreferenceSection("日期与时间") {
        SettingsAction("业务时区", 0, 1, value = state.businessSettings.timezone) { picking = true }
    }
    if (picking) {
        var query by rememberSaveable { mutableStateOf("") }
        val choices = remember(query) { ZoneId.getAvailableZoneIds().filter { it.contains(query.trim(), ignoreCase = true) }.sorted() }
        AlertDialog(onDismissRequest = { picking = false }, title = { Text("业务时区") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("用于判断今日、权益日期及报表；已登记日期保持原值。")
                LedgerSearchField(query, { query = it }, "搜索时区", Modifier.fillMaxWidth())
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(choices, key = { it }) { zone ->
                        SegmentedListItem(selected = zone == state.businessSettings.timezone, onClick = {
                            actions.update("修改业务时区") { it.copy(businessSettings = BusinessSettings(zone)) }
                            picking = false
                        }, shapes = ListItemDefaults.segmentedShapes(0, 1), colors = ListItemDefaults.colors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        )) { Text(zone) }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { picking = false }) { Text("取消") } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WidgetSetting(ledgerId: String, actions: LedgerActions) {
    val app = LocalContext.current.applicationContext
    var visible by remember(ledgerId) { mutableStateOf(AgendaWidgets.namesVisible(app, ledgerId)) }
    PreferenceSection("桌面小组件") {
        SegmentedListItem(
            checked = visible, enabled = !actions.busy,
            onCheckedChange = { enabled ->
                actions.run {
                    AgendaWidgets.setNamesVisible(app, ledgerId, enabled)
                    visible = enabled
                }
            },
            shapes = ListItemDefaults.segmentedShapes(0, 1),
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            trailingContent = { Switch(checked = visible, onCheckedChange = null) },
            supportingContent = { Text("仅用于本机桌面上的当前账本") },
        ) { Text("显示订阅名称") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderSettings(state: LedgerState, actions: LedgerActions, showReminderCheck: () -> Unit) {
    val timing = ReminderTiming.from(state.reminderPolicy)
    var picking by rememberSaveable { mutableStateOf(false) }
    PreferenceSection("通知") {
        val count = if (Build.VERSION.SDK_INT >= 31) 11 else 10
        RenewalNotificationPermission(rememberReminderPermission(), count = count)
        SettingsAction("提醒时间", 1, count, value = timing.time.toString(), summary = "按设备当地时间发送") { picking = true }
        SegmentedListItem(
            checked = timing.afterExpiry, onCheckedChange = { checked ->
                actions.update("修改到期后提醒") { it.copy(reminderPolicy = it.reminderPolicy.copy(afterExpiry = checked)) }
            },
            shapes = ListItemDefaults.segmentedShapes(2, count),
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            trailingContent = { Switch(checked = timing.afterExpiry, onCheckedChange = null) },
            supportingContent = { Text("到期后七天内最多发送一次") },
        ) { Text("到期后提醒") }
        DeviceReminderSettings(index = 3, count = count)
        CalendarSyncSettings(actions, index = count - 2, count = count)
        SettingsAction("检查提醒", count - 1, count, summary = "查看运行记录和测试通知") { showReminderCheck() }
    }
    if (picking) {
        val picker = rememberTimePickerState(timing.time.hour, timing.time.minute, is24Hour = true)
        AlertDialog(onDismissRequest = { picking = false }, title = { Text("提醒时间") },
            text = { TimeInput(picker) },
            confirmButton = { TextButton(onClick = {
                val seconds = LocalTime.of(picker.hour, picker.minute).toSecondOfDay()
                actions.update("修改提醒时间") { it.copy(reminderPolicy = it.reminderPolicy.copy(secondsOfDay = seconds)) }
                picking = false
            }) { Text("保存") } },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("取消") } },
        )
    }
}

@Composable
internal fun PreferenceSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.padding(horizontal = 16.dp).semantics { heading() },
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
    }
}

@Composable
internal fun SettingsAction(
    title: String,
    index: Int,
    count: Int,
    value: String? = null,
    summary: String? = null,
    icon: Int? = null,
    enabled: Boolean = true,
    showChevron: Boolean = true,
    onClick: () -> Unit,
) {
    SegmentedListItem(onClick = onClick, shapes = ListItemDefaults.segmentedShapes(index, count), enabled = enabled,
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        leadingContent = icon?.let { { Icon(painterResource(it), null) } },
        supportingContent = summary?.let { { Text(it) } },
        trailingContent = if (showChevron) { { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) } } else null,
    ) {
        if (value == null) Text(title)
        else FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.padding(end = 12.dp))
            Text(value, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun ImportDialog(
    preview: ImportPreview,
    safetySaved: Boolean,
    busy: Boolean,
    dismiss: () -> Unit,
    exportSafety: () -> Unit,
    resolve: (Map<LedgerId, MergeChoice>) -> Unit,
    apply: () -> Unit,
) {
    val conflicts = preview.journalPreview.conflicts
    var choices by remember(preview) { mutableStateOf<Map<LedgerId, MergeChoice>>(emptyMap()) }
    val message = when (preview.kind) {
        ImportKind.FRESH -> "导入备份的账本和修改历史。"
        ImportKind.CURRENT -> "当前账本已包含此备份。"
        ImportKind.OLDER -> "将备份中的内容恢复为新的版本。"
        ImportKind.NEWER -> "将备份中较新的版本加入当前账本。"
        ImportKind.MERGE -> "将同一账本的两个历史分支合并。"
        ImportKind.DIFFERENT -> if (safetySaved) "已导出安全备份。确认后将替换当前账本及其修改历史。"
            else "备份与当前账本的修改历史不同。请先导出安全备份。"
    }
    val exporting = preview.requiresSafetyBackup && !safetySaved
    val confirm = when {
        conflicts.isNotEmpty() -> "预览合并结果"
        exporting -> "导出安全备份"
        preview.kind == ImportKind.DIFFERENT -> "替换账本"
        preview.kind == ImportKind.OLDER -> "恢复为新版本"
        else -> "导入"
    }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("导入备份") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(message)
                Text("${preview.revisionCount} 个历史版本 · ${if (conflicts.isNotEmpty()) "${conflicts.size} 项冲突" else summarize(preview.changes)}")
                for (conflict in conflicts) {
                    MergeConflictChoice(conflict, choices[conflict.fact], !busy) { choice -> choices = choices + (conflict.fact to choice) }
                }
                if (preview.credentialLocations.isNotEmpty()) {
                    Text("备份含有疑似敏感信息", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            val colors = if (preview.kind == ImportKind.DIFFERENT && !exporting) {
                ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
            } else ButtonDefaults.textButtonColors()
            TextButton(enabled = !busy && conflicts.all { it.fact in choices }, onClick = {
                when {
                    conflicts.isNotEmpty() -> resolve(choices)
                    exporting -> exportSafety()
                    else -> apply()
                }
            }, colors = colors) { Text(confirm) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = dismiss) { Text("取消") } },
    )
}

@Composable
private fun MergeConflictChoice(conflict: LedgerMergeConflict, choice: MergeChoice?, enabled: Boolean, select: (MergeChoice) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DetailLine("本机版本", mergeFactSummary(conflict.local, conflict.fields))
        DetailLine("备份版本", mergeFactSummary(conflict.incoming, conflict.fields))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(choice == MergeChoice.LOCAL, onClick = { select(MergeChoice.LOCAL) }, enabled = enabled, label = { Text("采用本机") })
            FilterChip(choice == MergeChoice.INCOMING, onClick = { select(MergeChoice.INCOMING) }, enabled = enabled, label = { Text("采用备份") })
        }
    }
}

private fun mergeFactSummary(fact: EffectiveFact?, fields: Set<String>): String {
    if (fact == null || !fact.active) return "已移除"
    val data = LedgerEventCodec.encode(fact.id, fact.payload).data
    val selected = if (fields.isNotEmpty()) (data["profile"] as? JsonObject ?: data).filterKeys { it in fields }
        else data.filterKeys { it !in setOf("expected", "argbZlib") }
    return selected.entries.joinToString("\n") { (key, value) ->
        val text = (value as? JsonPrimitive)?.content ?: value.toString()
        val label = when (key) {
            "name" -> "名称"
            "registeredOn" -> "登记日期"
            "category" -> "分类"
            "merchant" -> "商户"
            "account" -> "账号"
            "url" -> "网址"
            "note" -> "备注"
            "linkedPackage" -> "关联应用"
            "remindDays" -> "提醒天数"
            "reportIncluded" -> "计入报表"
            else -> key
        }
        "$label ${if (containsSuspectedCredential(text, key)) "疑似敏感信息" else text.take(240)}"
    }.ifBlank { fact.eventType }
}

internal suspend fun writeDocument(resolver: ContentResolver, uri: Uri, contents: String) = withContext(Dispatchers.IO) {
    val stream = try {
        resolver.openOutputStream(uri, "wt") ?: throw IOException("无法打开所选文件")
    } catch (denied: SecurityException) {
        throw IOException("系统未授予写入权限，请选择其他文件夹", denied)
    }
    stream.bufferedWriter(Charsets.UTF_8).use { it.write(contents) }
}

internal fun RecordKind.title(): String = when (this) {
    RecordKind.CATEGORY -> "分类"
    RecordKind.FIELD_TEMPLATE -> "字段模板"
    RecordKind.SERVICE_TEMPLATE -> "服务模板"
    RecordKind.BUDGET -> "预算"
    RecordKind.SUBSCRIPTION -> "订阅"
    RecordKind.PAYMENT -> "付费记录"
    RecordKind.BUNDLE -> "联合会员"
    RecordKind.RATE -> "汇率"
    RecordKind.FX_SETTINGS -> "主币与汇率设置"
    RecordKind.BACKUP_SETTINGS -> "自动备份设置"
    RecordKind.REMINDER_SETTINGS -> "提醒设置"
    RecordKind.BUSINESS_SETTINGS -> "业务时区"
    RecordKind.PRESENTATION_SETTINGS -> "界面偏好"
    RecordKind.FACT -> "权益与资金记录"
    RecordKind.PLAN_PRICE -> "套餐标准价"
    RecordKind.BUNDLE_RECEIPT -> "联合会员付款凭证"
}

private fun summarize(changes: List<RecordDiff>): String = buildList {
    changes.count { it.kind == ChangeKind.ADDED }.takeIf { it > 0 }?.let { add("新增 $it 项") }
    changes.count { it.kind == ChangeKind.UPDATED }.takeIf { it > 0 }?.let { add("修改 $it 项") }
    changes.count { it.kind == ChangeKind.DELETED }.takeIf { it > 0 }?.let { add("删除 $it 项") }
}.ifEmpty { listOf("记录内容一致") }.joinToString(" · ")

private fun historyNames(revisions: List<Revision>): Map<RecordRef, String> = buildMap {
    for (revision in revisions.asReversed()) for (difference in revision.changes) {
        val payload = difference.after ?: difference.before ?: continue
        when (difference.record.kind) {
            RecordKind.CATEGORY -> put(difference.record, Json.decodeFromString<SubscriptionCategory>(payload).name)
            RecordKind.SUBSCRIPTION -> put(difference.record, subscriptionRecord(payload).name)
            RecordKind.BUNDLE -> put(difference.record, historyBundle(payload).name)
            RecordKind.BUNDLE_RECEIPT -> put(difference.record, historyReceipt(payload).bundle.name)
            RecordKind.SERVICE_TEMPLATE, RecordKind.BUDGET -> Unit
            RecordKind.FIELD_TEMPLATE, RecordKind.PAYMENT, RecordKind.RATE, RecordKind.FX_SETTINGS, RecordKind.BACKUP_SETTINGS, RecordKind.PLAN_PRICE, RecordKind.REMINDER_SETTINGS, RecordKind.BUSINESS_SETTINGS, RecordKind.PRESENTATION_SETTINGS, RecordKind.FACT -> Unit
        }
    }
}

internal fun recordName(difference: RecordDiff, names: Map<RecordRef, String>): String {
    val payload = requireNotNull(difference.after ?: difference.before)
    return when (difference.record.kind) {
        RecordKind.FIELD_TEMPLATE -> Json.decodeFromString<FieldTemplate>(payload).name
        RecordKind.SERVICE_TEMPLATE -> Json.decodeFromString<ServiceTemplate>(payload).name
        RecordKind.BUDGET -> Json.decodeFromString<Budget>(payload).let {
            listOf(it.period.label, it.scopeName { id -> names[RecordRef(RecordKind.CATEGORY, id)] }, it.basis.label).joinToString(" · ")
        }
        RecordKind.CATEGORY -> Json.decodeFromString<SubscriptionCategory>(payload).name
        RecordKind.SUBSCRIPTION -> subscriptionRecord(payload).name
        RecordKind.BUNDLE -> historyBundle(payload).name
        RecordKind.PAYMENT -> {
            val payment = Json.decodeFromString<Payment>(payload)
            val subscription = names[RecordRef(RecordKind.SUBSCRIPTION, payment.subscriptionId)]
            val date = if (payment.onlyExpiry) payment.endDay else payment.paidDay ?: payment.startDay
            listOfNotNull(subscription, payment.planName, date?.let(::dateText))
                .distinct().joinToString(" · ")
        }
        RecordKind.RATE -> Json.decodeFromString<Rate>(payload).currency
        RecordKind.FX_SETTINGS -> Json.decodeFromString<FxSettings>(payload).baseCurrency
        RecordKind.BACKUP_SETTINGS -> "自动备份"
        RecordKind.REMINDER_SETTINGS -> "提醒设置"
        RecordKind.BUSINESS_SETTINGS -> "业务时区"
        RecordKind.PRESENTATION_SETTINGS -> "界面偏好"
        RecordKind.FACT -> Json.decodeFromString<LedgerFactHistoryRecord>(payload).let {
            listOfNotNull(names[RecordRef(RecordKind.SUBSCRIPTION, it.subscriptionId)], factHistoryTitle(it)).joinToString(" · ")
        }
        RecordKind.PLAN_PRICE -> Json.decodeFromString<PriceHistoryRecord>(payload).let { "${it.planName} · ${dateText(it.price.from.day.toEpochDay())}" }
        RecordKind.BUNDLE_RECEIPT -> historyReceipt(payload).bundle.name
    }
}

private fun fieldsChanged(difference: RecordDiff, names: Map<RecordRef, String>, templates: Map<String, FieldTemplate>): List<Pair<String, String>> {
    val before = difference.before?.let { fields(difference.record.kind, it, names, templates) }.orEmpty().associateBy(HistoryField::key)
    val after = difference.after?.let { fields(difference.record.kind, it, names, templates) }.orEmpty().associateBy(HistoryField::key)
    val titleFields = when (difference.record.kind) {
        RecordKind.SUBSCRIPTION, RecordKind.BUNDLE, RecordKind.CATEGORY, RecordKind.FIELD_TEMPLATE, RecordKind.SERVICE_TEMPLATE -> setOf("名称")
        RecordKind.BUDGET -> setOf("周期", "范围", "统计方式")
        RecordKind.PAYMENT -> setOf("所属订阅", "付款日")
        RecordKind.RATE -> setOf("币种")
        RecordKind.FX_SETTINGS, RecordKind.BACKUP_SETTINGS, RecordKind.REMINDER_SETTINGS, RecordKind.BUSINESS_SETTINGS, RecordKind.PRESENTATION_SETTINGS, RecordKind.FACT -> emptySet()
        RecordKind.PLAN_PRICE -> setOf("套餐", "生效日")
        RecordKind.BUNDLE_RECEIPT -> setOf("名称")
    }
    val keys = before.keys + after.keys
    return (if (difference.kind == ChangeKind.UPDATED) keys else keys - titleFields).mapNotNull { key ->
        val oldField = before[key]
        val newField = after[key]
        val label = (newField ?: requireNotNull(oldField)).label
        val past = oldField?.value?.takeIf(String::isNotBlank)
        val next = newField?.value?.takeIf(String::isNotBlank)
        when {
            past == next -> null
            difference.kind == ChangeKind.UPDATED -> label to "${past ?: "未设置"} → ${next ?: "未设置"}"
            else -> label to requireNotNull(next ?: past)
        }
    }
}

internal data class HistoryField(val label: String, val value: String, val key: String = label)

internal fun fields(kind: RecordKind, payload: String, names: Map<RecordRef, String>, templates: Map<String, FieldTemplate>): List<HistoryField> = buildList {
    recordFields(kind, payload, names, templates).forEach { (label, value) -> add(HistoryField(label, value)) }
    when (kind) {
        RecordKind.FIELD_TEMPLATE -> Json.decodeFromString<FieldTemplate>(payload).fields.forEach { field ->
            val options = field.options.joinToString("、") { "「$it」" }.takeIf(String::isNotEmpty)
            val details = listOfNotNull(field.name, fieldTypeText(field.type), "必填".takeIf { field.required },
                "已停用".takeIf { field.retired }, options)
            add(HistoryField("字段 · ${field.name}", details.joinToString(" · "), "definition:${field.id}"))
        }
        RecordKind.SUBSCRIPTION -> for ((templateId, values) in subscriptionRecord(payload).fieldValues) {
            val template = templates[templateId]
            val definitions = template?.fields.orEmpty().associateBy { it.id }
            for ((id, value) in values) {
                val label = definitions[id]?.name ?: "字段值"
                add(HistoryField(listOfNotNull(template?.name, label).joinToString(" · "), value, "value:${templateId.length}:$templateId:$id"))
            }
        }
        else -> Unit
    }
}

private fun recordFields(kind: RecordKind, payload: String, names: Map<RecordRef, String>, templates: Map<String, FieldTemplate>): Map<String, String> = when (kind) {
    RecordKind.FIELD_TEMPLATE -> mapOf("名称" to Json.decodeFromString<FieldTemplate>(payload).name)
    RecordKind.SERVICE_TEMPLATE -> Json.decodeFromString<ServiceTemplate>(payload).let {
        mapOf("名称" to it.name, "套餐" to it.plan, "计费周期" to it.periodLabel, "标准价" to it.priceLabel)
    }
    RecordKind.BUDGET -> Json.decodeFromString<Budget>(payload).let {
        mapOf("周期" to it.period.label, "范围" to it.scopeName { id -> names[RecordRef(RecordKind.CATEGORY, id)] },
            "统计方式" to it.basis.label, "预算金额" to historyMoney(it.limit))
    }
    RecordKind.CATEGORY -> mapOf("名称" to Json.decodeFromString<SubscriptionCategory>(payload).name)
    RecordKind.SUBSCRIPTION -> subscriptionRecord(payload).let {
        mapOf(
            "名称" to it.name,
            "分类" to it.category,
            "字段模板" to it.templateId?.let { id -> templates[id]?.name }.orEmpty(),
            "起始日" to dateText(it.startDay),
            "到期日来源" to when (it.mode) {
                TrackingMode.CYCLE -> "服务记录与已设周期"
                TrackingMode.MANUAL -> "服务记录"
                TrackingMode.DATE_ONLY -> "手填日期"
            },
            "计费周期" to if (it.mode == TrackingMode.CYCLE) "${it.cycleCount} ${cycleText(it.cycleUnit)}" else "",
            "预计首次续费" to if (it.mode == TrackingMode.CYCLE) {
                if (it.estimateFirstRenewal) "已启用" else "已关闭"
            } else "",
            "到期日" to it.expiryDay?.let(::dateText).orEmpty(),
            "标准价" to (it.standardPrice?.let(::historyMoney) ?: ""),
            "状态" to when (it.status) {
                SubscriptionStatus.ACTIVE -> "进行中"
                SubscriptionStatus.CANCELLED -> "已停止续订"
                SubscriptionStatus.ARCHIVED -> "已归档"
            },
            "提醒天数" to it.remindDays.joinToString("、"),
            "计入支出报表" to if (it.includedInReports) "计入" else "排除",
            "关联应用" to it.linkedPackage.orEmpty(),
            "订阅图标" to iconDescription(it.icon),
        )
    }
    RecordKind.PAYMENT -> Json.decodeFromString<Payment>(payload).let {
        mapOf(
            "所属订阅" to (names[RecordRef(RecordKind.SUBSCRIPTION, it.subscriptionId)] ?: "关联订阅"),
            "付款日" to if (it.onlyExpiry) "" else it.paidDay?.let(::dateText).orEmpty(),
            "服务起始日" to if (it.onlyExpiry) "" else dateText(it.startDay),
            "权益类型" to if (it.lifetime) "终身" else "",
            (if (it.lifetime) "权益结束日" else "服务到期日") to it.endDay?.let(::dateText).orEmpty(),
            "套餐" to it.planName.orEmpty(),
            "原套餐" to it.upgrade?.previousPlan.orEmpty(),
            "升级生效日" to it.upgrade?.let { _ -> dateText(it.startDay) }.orEmpty(),
            "折算补偿方式" to it.upgrade?.compensationMethod?.let(::compensationMethodText).orEmpty(),
            "商户抵扣" to it.upgrade?.merchantCredit?.let(::historyMoney).orEmpty(),
            "折算天数" to it.upgrade?.compensatedDays?.toString().orEmpty(),
            "新套餐标准周期价" to it.upgrade?.referencePrice?.let(::historyMoney).orEmpty(),
            "续费日期规则" to it.upgrade?.takeIf { change -> change.compensatedDays != null }?.let { change ->
                if (change.resetRenewalAnchor) "按延长后到期日" else "保持原计费周期"
            }.orEmpty(),
            "所选期限" to it.term?.let { term -> "${term.count} ${cycleText(term.unit)}" }.orEmpty(),
            "金额" to (it.amount?.let(::historyMoney) ?: if (it.source == PaymentSource.BUNDLE) "按联合会员分摊条件计算" else ""),
            "退款金额" to it.refund?.let(::historyMoney).orEmpty(),
            "退款日期" to it.refundDay?.let(::dateText).orEmpty(),
            "来源" to if (it.onlyExpiry) "" else paymentSourceText(it.source),
            "联合会员" to it.bundleId?.let { id -> names[RecordRef(RecordKind.BUNDLE, id)] ?: "关联联合会员" }.orEmpty(),
            "分摊权重" to it.bundleWeight?.let(::historyMoney).orEmpty(),
            "手填分摊金额" to it.bundleFixed?.let(::historyMoney).orEmpty(),
            "备注" to it.note,
        )
    }
    RecordKind.BUNDLE -> historyBundle(payload).let {
        mapOf(
            "名称" to it.name,
            "总金额" to historyMoney(it.total),
            "剩余金额分摊方式" to allocationRuleText(it.allocationRule),
            "付款日" to dateText(it.paidDay),
            "服务起始日" to dateText(it.startDay),
            "服务到期日" to it.endDay?.let(::dateText).orEmpty(),
            "状态" to if (it.archived) "已归档" else "进行中",
        )
    }
    RecordKind.RATE -> Json.decodeFromString<Rate>(payload).let {
        mapOf("币种" to it.currency, "按建账时的人民币折算" to it.toBase, "更新方式" to if (it.automatic) "自动" else "手动",
            "报价来源" to it.marketEvidence?.source.orEmpty(), "报价时间" to it.marketEvidence?.quotedAt.orEmpty(), "获取时间" to it.marketEvidence?.fetchedAt.orEmpty())
    }
    RecordKind.FX_SETTINGS -> Json.decodeFromString<FxSettings>(payload).let {
        mapOf("主币种" to it.baseCurrency, "按建账时的人民币折算" to it.anchorPerUnit, "汇率接口" to it.apiTemplate)
    }
    RecordKind.BACKUP_SETTINGS -> Json.decodeFromString<BackupPolicy>(payload).let {
        mapOf("自动备份" to if (it.enabled) "已启用" else "已关闭", "备份间隔" to "${it.intervalDays} 天", "保留数量" to "${it.retention} 份",
            "备份加密" to if (it.encrypted) "age 口令加密" else "明文")
    }
    RecordKind.REMINDER_SETTINGS -> Json.decodeFromString<ReminderPolicy>(payload).let {
        mapOf("提醒时间" to LocalTime.ofSecondOfDay(it.secondsOfDay.toLong()).toString(), "到期后提醒" to if (it.afterExpiry) "已启用" else "已关闭")
    }
    RecordKind.BUSINESS_SETTINGS -> mapOf("业务时区" to Json.decodeFromString<BusinessSettings>(payload).timezone)
    RecordKind.PRESENTATION_SETTINGS -> Json.decodeFromString<PresentationPreferences>(payload).let {
        mapOf("主题" to it.theme.title, "动态取色" to if (it.dynamicColors) "开启" else "关闭",
            "订阅布局" to if (it.directory.cards) "卡片" else "清单", "订阅筛选" to SubscriptionFilter.valueOf(it.directory.filter).label,
            "分类" to if (it.directory.categoryId == UNCATEGORIZED) "未分类"
                else (names[RecordRef(RecordKind.CATEGORY, it.directory.categoryId)] ?: "全部"),
            "订阅排序" to SubscriptionSort.valueOf(it.directory.sort).label, "排序方向" to if (it.directory.ascending) "升序" else "降序",
            "启动页面" to icu.gxb.subtrace.domain.StartupPage.valueOf(it.defaultPage).title, "报表期间" to ReportPeriod.valueOf(it.reports.period).label,
            "报表范围" to if (it.reports.wholePeriod) "完整期间" else "截至今天", "自定义开始日期" to it.reports.customStartDay?.let(::dateText).orEmpty(),
            "自定义结束日期" to it.reports.customEndDay?.let(::dateText).orEmpty())
    }
    RecordKind.FACT -> factHistoryFields(Json.decodeFromString<LedgerFactHistoryRecord>(payload))
    RecordKind.PLAN_PRICE -> Json.decodeFromString<PriceHistoryRecord>(payload).let { record ->
        val price = record.price
        val original = when (val amount = price.amount) {
            is RecordedAmount.Known -> displayAmount(amount.value.number, amount.currency.value)
            RecordedAmount.UserUnknown -> "未知"
            RecordedAmount.Pending -> "待确认"
        }
        mapOf("套餐" to record.planName, "生效日" to dateText(price.from.day.toEpochDay()),
            "计费周期" to cycleFrequency(price.term.unit.screenUnit(), price.term.count), "标准价" to original,
            "入账币种" to price.booking?.currency?.value.orEmpty(), "实际折算" to price.booking?.settled?.value.orEmpty(),
            "汇率报价版本" to price.booking?.quote?.value.orEmpty())
    }
    RecordKind.BUNDLE_RECEIPT -> historyReceipt(payload).let {
        mapOf("名称" to it.bundle.name, "付款日" to dateText(it.bundle.paidDay), "总金额" to historyMoney(it.bundle.total),
            "剩余金额分摊方式" to allocationRuleText(it.bundle.allocationRule),
            "待分摊金额（建账时的人民币）" to Billing.receiptUnallocated(it).toPlainString(), "子订阅数" to it.memberIds.size.toString())
    }
}

private fun historyBundle(payload: String): Bundle = bundleRecord(Json.parseToJsonElement(payload).jsonObject)

private fun historyReceipt(payload: String): BundleReceipt = bundleReceiptRecord(Json.parseToJsonElement(payload).jsonObject)

private fun historyMoney(money: Money): String = if (money.currency == money.entryCurrency) {
    "${money.currency} ${money.amount}"
} else {
    "${money.currency} ${money.amount}（录入时 ${money.entryCurrency} ${money.entryBase}）"
}

internal fun revisionTime(epochMillis: Long, zone: ZoneId): String = HISTORY_TIME.withZone(zone).format(Instant.ofEpochMilli(epochMillis))

private val HISTORY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val HISTORY_DAY = DateTimeFormatter.ofPattern("yyyy 年 M 月 d 日")
private val HISTORY_CLOCK = DateTimeFormatter.ofPattern("HH:mm")
private const val JSONL_MEDIA_TYPE = "application/x-ndjson"
private const val PROJECT_URL = "https://github.com/gggxbbb/SubTrace-Android"
