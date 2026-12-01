package com.gggxbbb.subtrace.ui

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gggxbbb.subtrace.data.ChangeKind
import com.gggxbbb.subtrace.data.ImportKind
import com.gggxbbb.subtrace.data.ImportPreview
import com.gggxbbb.subtrace.data.RecordDiff
import com.gggxbbb.subtrace.data.RecordKind
import com.gggxbbb.subtrace.data.RecordRef
import com.gggxbbb.subtrace.data.RestorePreview
import com.gggxbbb.subtrace.data.Revision
import com.gggxbbb.subtrace.domain.Billing
import com.gggxbbb.subtrace.domain.Bundle
import com.gggxbbb.subtrace.domain.LedgerState
import com.gggxbbb.subtrace.domain.Money
import com.gggxbbb.subtrace.domain.Payment
import com.gggxbbb.subtrace.domain.PaymentSource
import com.gggxbbb.subtrace.domain.Rate
import com.gggxbbb.subtrace.domain.Subscription
import com.gggxbbb.subtrace.domain.SubscriptionStatus
import com.gggxbbb.subtrace.domain.TrackingMode
import com.gggxbbb.subtrace.platform.RenewalNotificationPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun HistoryScreen(actions: LedgerActions, record: RecordRef?) {
    val history by actions.store.history.collectAsStateWithLifecycle(initialValue = null)
    val revisions = history
    if (revisions == null) {
        LoadingLedger()
        return
    }
    var selectedKind by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedId by rememberSaveable { mutableStateOf("") }
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    var restoration by remember { mutableStateOf<RestorePreview?>(null) }
    val selected = record ?: selectedKind?.let { RecordRef(RecordKind.valueOf(it), selectedId) }
    val names = remember(revisions) { historyNames(revisions) }
    val filtered = remember(revisions, selected) {
        if (selected == null) revisions else revisions.filter { revision -> revision.changes.any { it.record == selected } }
    }
    if (filtered.isEmpty() && selected == null) {
        EmptyPage("暂无修改记录")
        return
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp)) {
        if (selected != null) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Section(names[selected] ?: selected.kind.title())
                    if (record == null) TextButton(onClick = {
                        selectedKind = null
                        expandedId = null
                    }) { Text("全部记录") }
                }
            }
        }
        if (filtered.isEmpty()) item { Text("暂无修改记录", Modifier.padding(16.dp)) }
        items(filtered, key = Revision::id) { revision ->
            val differences = revision.changes.filter { selected == null || it.record == selected }
            val expanded = expandedId == revision.id
            ListItem(
                headlineContent = { Text(revision.description) },
                supportingContent = { Text("${revisionTime(revision.occurredAt)} · ${summarize(differences)}") },
                modifier = Modifier.clickable { expandedId = if (expanded) null else revision.id },
                trailingContent = { Text(if (expanded) "收起" else "详情", style = MaterialTheme.typography.labelMedium) },
            )
            if (expanded) {
                val deletedRecord = selected != null && differences.any { it.kind == ChangeKind.DELETED }
                val restoreRevision = if (deletedRecord) {
                    revisions.asSequence().dropWhile { it.id != revision.id }.drop(1).firstOrNull { earlier ->
                        earlier.changes.any { it.record == selected && it.after != null }
                    }
                } else revision
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (difference in differences) {
                        HistoryDifference(difference, names)
                        if (selected == null) TextButton(onClick = {
                            selectedKind = difference.record.kind.name
                            selectedId = difference.record.id
                        }) { Text("查看记录历史") }
                    }
                    if (restoreRevision != null) TextButton(enabled = !actions.busy, onClick = {
                        actions.run { restoration = actions.store.previewRestore(restoreRevision.id, selected) }
                    }) { Text(if (deletedRecord) "恢复删除前版本" else "恢复此版本") }
                }
            }
            HorizontalDivider()
        }
    }

    restoration?.let { preview ->
        AlertDialog(
            onDismissRequest = { if (!actions.busy) restoration = null },
            title = { Text("恢复此版本") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("恢复到 ${revisionTime(preview.revision.occurredAt)}，并保存为新的版本。")
                    Text(summarize(preview.changes))
                    for (difference in preview.changes) HistoryDifference(difference, names)
                }
            },
            confirmButton = { TextButton(enabled = !actions.busy, onClick = {
                actions.run {
                    actions.store.restore(preview)
                    restoration = null
                    expandedId = null
                    actions.changed()
                    actions.tell("已保存恢复版本")
                }
            }) { Text("恢复") } },
            dismissButton = { TextButton(enabled = !actions.busy, onClick = { restoration = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun HistoryDifference(difference: RecordDiff, names: Map<RecordRef, String>) {
    val fields = remember(difference, names) { fieldsChanged(difference, names) }
    val action = when (difference.kind) {
        ChangeKind.ADDED -> "新增"
        ChangeKind.UPDATED -> "修改"
        ChangeKind.DELETED -> "删除"
    }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("$action${difference.record.kind.title()} · ${recordName(difference, names)}", style = MaterialTheme.typography.titleSmall)
        for ((label, value) in fields) DetailLine(label, value)
    }
}

@Composable
internal fun SettingsScreen(state: LedgerState, actions: LedgerActions, showHistory: () -> Unit) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    var editingRate by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingRate by rememberSaveable { mutableStateOf<String?>(null) }
    var incoming by remember { mutableStateOf<ImportPreview?>(null) }
    var safetySaved by remember { mutableStateOf(false) }

    val exportDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(JSON_MEDIA_TYPE)) { uri ->
        if (uri != null) actions.run {
            writeDocument(resolver, uri, actions.store.exportBackup())
            actions.tell("已导出备份")
        }
    }
    val importDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) actions.run {
            val backup = withContext(Dispatchers.IO) {
                actions.store.parseBackup(readDocument(resolver, uri))
            }
            val preview = actions.store.previewImport(backup)
            if (preview.kind == ImportKind.CURRENT) actions.tell("当前账本已包含此备份") else {
                incoming = preview
                safetySaved = false
            }
        }
    }
    val safetyDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(JSON_MEDIA_TYPE)) { uri ->
        val preview = incoming
        if (uri != null && preview != null) actions.run {
            writeDocument(resolver, uri, actions.store.exportSafetyBackup(preview))
            safetySaved = true
        }
    }

    ScrollPage {
        Section("账本")
        SettingsAction("修改历史", enabled = !actions.busy, onClick = showHistory)
        SettingsAction("导出备份", enabled = !actions.busy) {
            exportDocument.launch("SubTrace-备份-${dateText(Billing.today())}.json")
        }
        SettingsAction("导入备份", enabled = !actions.busy) { importDocument.launch(arrayOf(JSON_MEDIA_TYPE, "text/plain")) }
        HorizontalDivider()
        Section("通知")
        RenewalNotificationPermission()
        HorizontalDivider()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Section("汇率")
            TextButton(enabled = !actions.busy, onClick = { editingRate = "" }) { Text("添加汇率") }
        }
        for (rate in state.rates.values.sortedBy(Rate::currency)) {
            ListItem(
                headlineContent = { Text(rate.currency) },
                supportingContent = { Text("1 ${rate.currency} = ${rate.toBase} 人民币") },
                modifier = Modifier.clickable(enabled = !actions.busy) { editingRate = rate.currency },
            )
        }
    }

    editingRate?.let { code ->
        val editing = state.rates[code]
        RateDialog(editing, actions, dismiss = { editingRate = null }) {
            editingRate = null
            deletingRate = code
        }
    }
    deletingRate?.let { code ->
        ConfirmDialog("删除汇率", "移除 $code 的自动折算汇率。", "删除", { deletingRate = null }) {
            actions.update("删除 $code 汇率", done = { deletingRate = null }) { it.copy(rates = it.rates - code) }
        }
    }
    incoming?.let { preview ->
        ImportDialog(preview, safetySaved, actions.busy, dismiss = { incoming = null },
            exportSafety = { safetyDocument.launch("SubTrace-安全备份-${dateText(Billing.today())}.json") },
            apply = {
                actions.run {
                    actions.store.applyImport(preview, safetySaved)
                    incoming = null
                    actions.changed()
                    actions.tell(if (preview.kind == ImportKind.OLDER) "已保存恢复版本" else "已导入备份")
                }
            },
        )
    }
}

@Composable
private fun SettingsAction(title: String, enabled: Boolean, onClick: () -> Unit) {
    ListItem(headlineContent = { Text(title) }, modifier = Modifier.clickable(enabled = enabled, onClick = onClick))
}

@Composable
private fun RateDialog(rate: Rate?, actions: LedgerActions, dismiss: () -> Unit, delete: () -> Unit) {
    var currency by rememberSaveable(rate?.currency) { mutableStateOf(rate?.currency.orEmpty()) }
    var toBase by rememberSaveable(rate?.currency) { mutableStateOf(rate?.toBase.orEmpty()) }
    AlertDialog(
        onDismissRequest = { if (!actions.busy) dismiss() },
        title = { Text(if (rate == null) "添加汇率" else "编辑汇率") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TextField("币种代码", currency, { currency = it }, enabled = rate == null && !actions.busy)
                TextField("每单位折合人民币", toBase, { toBase = it }, KeyboardType.Decimal, enabled = !actions.busy)
                if (rate != null) TextButton(enabled = !actions.busy, onClick = delete) { Text("删除汇率") }
            }
        },
        confirmButton = { TextButton(enabled = !actions.busy && currency.isNotBlank() && toBase.isNotBlank(), onClick = {
            val code = currency.trim().uppercase(Locale.ROOT)
            val value = toBase.trim()
            actions.update("保存 $code 汇率", done = dismiss) { ledger ->
                require(rate != null || code !in ledger.rates) { "此币种已有汇率" }
                ledger.copy(rates = ledger.rates + (code to Rate(code, value)))
            }
        }) { Text("保存") } },
        dismissButton = { TextButton(enabled = !actions.busy, onClick = dismiss) { Text("取消") } },
    )
}

@Composable
private fun ImportDialog(
    preview: ImportPreview,
    safetySaved: Boolean,
    busy: Boolean,
    dismiss: () -> Unit,
    exportSafety: () -> Unit,
    apply: () -> Unit,
) {
    val message = when (preview.kind) {
        ImportKind.FRESH -> "导入备份的账本和修改历史。"
        ImportKind.CURRENT -> "当前账本已包含此备份。"
        ImportKind.OLDER -> "将备份中的内容恢复为新的版本。"
        ImportKind.NEWER -> "将备份中较新的版本加入当前账本。"
        ImportKind.DIFFERENT -> if (safetySaved) "已导出安全备份。确认后将替换当前账本及其修改历史。"
            else "备份与当前账本的修改历史不同。请先导出安全备份。"
    }
    val exporting = preview.requiresSafetyBackup && !safetySaved
    val confirm = when {
        exporting -> "导出安全备份"
        preview.kind == ImportKind.DIFFERENT -> "替换账本"
        preview.kind == ImportKind.OLDER -> "恢复为新版本"
        else -> "导入"
    }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("导入备份") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(message)
                Text("${preview.revisionCount} 个历史版本 · ${summarize(preview.changes)}")
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = if (exporting) exportSafety else apply) { Text(confirm) } },
        dismissButton = { TextButton(enabled = !busy, onClick = dismiss) { Text("取消") } },
    )
}

private suspend fun writeDocument(resolver: ContentResolver, uri: Uri, contents: String) = withContext(Dispatchers.IO) {
    val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException("无法打开备份文件")
    stream.bufferedWriter(Charsets.UTF_8).use { it.write(contents) }
}

private fun readDocument(resolver: ContentResolver, uri: Uri): String {
    val stream = resolver.openInputStream(uri) ?: throw IOException("无法读取备份文件")
    return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
}

private fun RecordKind.title(): String = when (this) {
    RecordKind.SUBSCRIPTION -> "订阅"
    RecordKind.PAYMENT -> "付费记录"
    RecordKind.BUNDLE -> "联合会员"
    RecordKind.RATE -> "汇率"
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
            RecordKind.SUBSCRIPTION -> put(difference.record, Json.decodeFromString<Subscription>(payload).name)
            RecordKind.BUNDLE -> put(difference.record, Json.decodeFromString<Bundle>(payload).name)
            RecordKind.PAYMENT, RecordKind.RATE -> Unit
        }
    }
}

private fun recordName(difference: RecordDiff, names: Map<RecordRef, String>): String {
    val payload = requireNotNull(difference.after ?: difference.before)
    return when (difference.record.kind) {
        RecordKind.SUBSCRIPTION -> Json.decodeFromString<Subscription>(payload).name
        RecordKind.BUNDLE -> Json.decodeFromString<Bundle>(payload).name
        RecordKind.PAYMENT -> {
            val payment = Json.decodeFromString<Payment>(payload)
            val subscription = names[RecordRef(RecordKind.SUBSCRIPTION, payment.subscriptionId)]
            listOfNotNull(subscription, dateText(payment.paidDay)).joinToString(" · ")
        }
        RecordKind.RATE -> Json.decodeFromString<Rate>(payload).currency
    }
}

private fun fieldsChanged(difference: RecordDiff, names: Map<RecordRef, String>): List<Pair<String, String>> {
    val before = difference.before?.let { fields(difference.record.kind, it, names) }.orEmpty()
    val after = difference.after?.let { fields(difference.record.kind, it, names) }.orEmpty()
    val titleFields = when (difference.record.kind) {
        RecordKind.SUBSCRIPTION, RecordKind.BUNDLE -> setOf("名称")
        RecordKind.PAYMENT -> setOf("所属订阅", "付款日")
        RecordKind.RATE -> setOf("币种")
    }
    val labels = before.keys + after.keys
    return (if (difference.kind == ChangeKind.UPDATED) labels else labels - titleFields).mapNotNull { label ->
        val past = before[label]?.takeIf(String::isNotBlank)
        val next = after[label]?.takeIf(String::isNotBlank)
        when {
            past == next -> null
            difference.kind == ChangeKind.UPDATED -> label to "${past ?: "未设置"} → ${next ?: "未设置"}"
            else -> label to requireNotNull(next ?: past)
        }
    }
}

private fun fields(kind: RecordKind, payload: String, names: Map<RecordRef, String>): Map<String, String> = when (kind) {
    RecordKind.SUBSCRIPTION -> Json.decodeFromString<Subscription>(payload).let {
        mapOf(
            "名称" to it.name,
            "分类" to it.category,
            "起始日" to dateText(it.startDay),
            "计费方式" to if (it.mode == TrackingMode.CYCLE) "按周期" else "手动登记",
            "计费周期" to if (it.mode == TrackingMode.CYCLE) "${it.cycleCount} ${cycleText(it.cycleUnit)}" else "",
            "续期基准日" to if (it.mode == TrackingMode.CYCLE) dateText(it.anchorDay) else "",
            "标准价" to (it.standardPrice?.let(::historyMoney) ?: ""),
            "自动续订" to if (it.autoRenew) "开启" else "关闭",
            "状态" to when (it.status) {
                SubscriptionStatus.ACTIVE -> "进行中"
                SubscriptionStatus.CANCELLED -> "已停止续订"
                SubscriptionStatus.ARCHIVED -> "已归档"
            },
            "提醒天数" to it.remindDays.joinToString("、"),
            "关联应用" to it.linkedPackage.orEmpty(),
        )
    }
    RecordKind.PAYMENT -> Json.decodeFromString<Payment>(payload).let {
        mapOf(
            "所属订阅" to (names[RecordRef(RecordKind.SUBSCRIPTION, it.subscriptionId)] ?: "关联订阅"),
            "付款日" to dateText(it.paidDay),
            "服务起始日" to dateText(it.startDay),
            "服务到期日" to dateText(it.endDay),
            "金额" to (it.amount?.let(::historyMoney) ?: "金额待补录"),
            "退款人民币金额" to it.refundedBase,
            "来源" to when (it.source) {
                PaymentSource.AUTO -> "周期续订"
                PaymentSource.MANUAL -> "手动登记"
                PaymentSource.PROMO -> "优惠活动"
                PaymentSource.BUNDLE -> "联合会员分摊"
            },
            "联合会员" to it.bundleId?.let { id -> names[RecordRef(RecordKind.BUNDLE, id)] ?: "关联联合会员" }.orEmpty(),
            "分摊权重" to it.bundleWeightBase.orEmpty(),
            "手填分摊人民币金额" to it.bundleFixedBase.orEmpty(),
            "备注" to it.note,
        )
    }
    RecordKind.BUNDLE -> Json.decodeFromString<Bundle>(payload).let {
        mapOf(
            "名称" to it.name,
            "总金额" to historyMoney(it.total),
            "付款日" to dateText(it.paidDay),
            "服务起始日" to dateText(it.startDay),
            "服务到期日" to dateText(it.endDay),
            "状态" to if (it.archived) "已归档" else "进行中",
        )
    }
    RecordKind.RATE -> Json.decodeFromString<Rate>(payload).let {
        mapOf("币种" to it.currency, "每单位折合人民币" to it.toBase)
    }
}

private fun historyMoney(money: Money): String = if (money.currency == Billing.BASE_CURRENCY) {
    "¥${money.amount}"
} else {
    "${money.currency} ${money.amount}（¥${money.base}）"
}

private fun revisionTime(epochMillis: Long): String = HISTORY_TIME.format(Instant.ofEpochMilli(epochMillis))

private val HISTORY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai"))
private const val JSON_MEDIA_TYPE = "application/json"
