package icu.gxb.subtrace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.data.ChangeKind
import icu.gxb.subtrace.data.RecordDiff
import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.data.RecordRef
import icu.gxb.subtrace.data.Revision
import icu.gxb.subtrace.data.toRecords
import icu.gxb.subtrace.data.priceHistoryRecords
import icu.gxb.subtrace.data.serviceFactRecords
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.ScreenLedgerProjection
import icu.gxb.subtrace.domain.FieldTemplate
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.availableFieldTemplates
import icu.gxb.subtrace.domain.domainFieldTemplate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId

internal fun historyFieldTemplates(revisions: List<Revision>): Map<String, Map<String, FieldTemplate>> = buildMap {
    var templates = mapOf(domainFieldTemplate.id to domainFieldTemplate)
    for (revision in revisions.asReversed()) {
        val deleted = mutableMapOf<String, FieldTemplate>()
        for (change in revision.changes) {
            if (change.record.kind != RecordKind.FIELD_TEMPLATE) continue
            val id = change.record.id
            val payload = change.after
            if (payload != null) templates = templates + (id to Json.decodeFromString<FieldTemplate>(payload))
            else {
                templates[id]?.let { deleted[id] = it }
                templates = if (id == domainFieldTemplate.id) templates + (id to domainFieldTemplate) else templates - id
            }
        }
        put(revision.id, if (deleted.isEmpty()) templates else templates + deleted)
    }
}

internal fun historySearchIndex(
    revisions: List<Revision>,
    latestNames: Map<RecordRef, String>,
    templatesByRevision: Map<String, Map<String, FieldTemplate>>,
    zone: ZoneId,
): Map<String, String> {
    val names = mutableMapOf<RecordRef, String>()
    return buildMap {
        for (revision in revisions.asReversed()) {
            for (change in revision.changes) {
                if (change.record.kind in setOf(RecordKind.SUBSCRIPTION, RecordKind.BUNDLE, RecordKind.CATEGORY)) {
                    names[change.record] = recordName(change, names)
                }
            }
            put(revision.id, buildString {
                appendLine(revision.description)
                appendLine(revisionTime(revision.occurredAt, zone))
                for (change in revision.changes) {
                    appendLine(change.record.kind.title())
                    appendLine(recordName(change, names))
                    appendLine(recordName(change, latestNames))
                    for ((field, value) in fieldsForSearch(change, names, templatesByRevision.getValue(revision.id))) {
                        appendLine(field)
                        appendLine(value)
                    }
                }
            })
        }
    }
}

private fun fieldsForSearch(change: RecordDiff, names: Map<RecordRef, String>, templates: Map<String, FieldTemplate>) =
    listOfNotNull(change.before, change.after).flatMap { fields(change.record.kind, it, names, templates) }

@Composable
internal fun HistoricalLedgerScreen(actions: LedgerActions, revisionId: String, occurredAt: Long) {
    var state by remember(revisionId) { mutableStateOf<Pair<CompiledLedger, LedgerState>?>(null) }
    var unavailable by remember(revisionId) { mutableStateOf<String?>(null) }
    LaunchedEffect(revisionId) {
        try {
            val compiled = actions.store.compiledAt(revisionId)
            val day = Instant.ofEpochMilli(occurredAt).atZone(compiled.timezone).toLocalDate().toEpochDay()
            state = withContext(Dispatchers.Default) { compiled to ScreenLedgerProjection(compiled, day).state() }
        } catch (missing: IllegalArgumentException) {
            unavailable = missing.message ?: "找不到这个历史版本"
        }
    }
    val (compiled, ledger) = state ?: return unavailable?.let { EmptyPage(it) } ?: LoadingLedger()
    val day = remember(occurredAt, compiled.timezone) { Instant.ofEpochMilli(occurredAt).atZone(compiled.timezone).toLocalDate().toEpochDay() }
    val records = remember(ledger, compiled) { (ledger.toRecords() + compiled.priceHistoryRecords() + compiled.serviceFactRecords())
        .mapValues { (ref, json) -> RecordDiff(ref, ChangeKind.ADDED, null, json.toString()) } }
    val templates = remember(ledger) { ledger.availableFieldTemplates() }
    val names = remember(ledger) { buildMap {
        ledger.subscriptions.forEach { (id, value) -> put(RecordRef(RecordKind.SUBSCRIPTION, id), value.name) }
        ledger.bundles.forEach { (id, value) -> put(RecordRef(RecordKind.BUNDLE, id), value.name) }
    } }
    var section by rememberSaveable { mutableStateOf("账目") }
    var detailKind by rememberSaveable { mutableStateOf<RecordKind?>(null) }
    var detailId by rememberSaveable { mutableStateOf("") }
    fun show(kind: RecordKind, id: String) {
        detailKind = kind
        detailId = id
    }
    CompositionLocalProvider(LocalLedger provides ledger) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${revisionTime(occurredAt, compiled.timezone)} · 只读")
                ConnectedChoices(listOf("账目", "报表"), section, { it }) { section = it }
            }
            if (section == "报表") {
                ReportScreen(ledger, compiled, actions, day, openPayment = { show(RecordKind.PAYMENT, it) }, openCashFact = { show(RecordKind.FACT, it) }, openBundle = {
                    show(if (it in ledger.bundles) RecordKind.BUNDLE else RecordKind.BUNDLE_RECEIPT, it)
                }) { show(RecordKind.SUBSCRIPTION, it) }
            } else {
                val grouped = remember(records, names) { records.values.groupBy { it.record.kind }
                    .mapValues { (_, rows) -> rows.sortedBy { recordName(it, names) } } }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    if (records.isEmpty()) EmptyPage("这个版本暂无账目")
                    else LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        for ((kind, rows) in grouped) {
                            item(key = kind.name) { Section(kind.title()) }
                            items(rows.size, key = { "${kind.name}/${rows[it].record.id}" }) { index ->
                                val row = rows[index]
                                SettingsAction(recordName(row, names), index, rows.size) { show(kind, row.record.id) }
                            }
                        }
                    }
                }
            }
        }
    }
    val selected = detailKind?.let { records[RecordRef(it, detailId)] }
    if (selected != null) AlertDialog(onDismissRequest = { detailKind = null }, title = { Text(recordName(selected, names)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, value) in fields(selected.record.kind, requireNotNull(selected.after), names, templates)) {
                if (value.isNotBlank()) DetailLine(label, value)
            }
        } }, confirmButton = { TextButton(onClick = { detailKind = null }) { Text("关闭") } })
}
