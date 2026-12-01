package com.gggxbbb.subtrace.data

import com.gggxbbb.subtrace.domain.Billing
import com.gggxbbb.subtrace.domain.Bundle
import com.gggxbbb.subtrace.domain.LedgerState
import com.gggxbbb.subtrace.domain.Payment
import com.gggxbbb.subtrace.domain.Rate
import com.gggxbbb.subtrace.domain.Subscription
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

@Serializable
enum class RecordKind { SUBSCRIPTION, PAYMENT, BUNDLE, RATE }

@Serializable
data class RecordRef(val kind: RecordKind, val id: String)

enum class ChangeKind { ADDED, UPDATED, DELETED }

@Serializable
enum class RevisionAction { UPDATE, RESTORE, RESTORE_BACKUP }

data class RecordDiff(
    val record: RecordRef,
    val kind: ChangeKind,
    val before: String?,
    val after: String?,
)

data class Revision(
    val id: String,
    val description: String,
    val occurredAt: Long,
    val actorId: String,
    val sequence: Long,
    val parents: List<String>,
    val restoredFrom: String?,
    val changes: List<RecordDiff>,
    val action: RevisionAction,
) {
    val added: Int get() = changes.count { it.kind == ChangeKind.ADDED }
    val updated: Int get() = changes.count { it.kind == ChangeKind.UPDATED }
    val deleted: Int get() = changes.count { it.kind == ChangeKind.DELETED }
}

data class LedgerSnapshot(val state: LedgerState, val history: List<Revision>) {
    val newestRevision: Revision? get() = history.firstOrNull()
}

class RestorePreview internal constructor(
    val revision: Revision,
    val record: RecordRef?,
    val changes: List<RecordDiff>,
    val expectedHead: String?,
    internal val expectedDataset: String?,
) {
    val added: Int get() = changes.count { it.kind == ChangeKind.ADDED }
    val updated: Int get() = changes.count { it.kind == ChangeKind.UPDATED }
    val deleted: Int get() = changes.count { it.kind == ChangeKind.DELETED }
}

enum class ImportKind { FRESH, CURRENT, OLDER, NEWER, DIFFERENT }

class LedgerBackup internal constructor(
    internal val archive: BackupArchive,
    internal val records: Map<RecordRef, JsonObject>,
) {
    val exportedAt: Long get() = archive.exportedAt
    val revisionCount: Int get() = archive.revisions.size
    val headId: String? get() = archive.headId
}

class ImportPreview internal constructor(
    val kind: ImportKind,
    val changes: List<RecordDiff>,
    val expectedHead: String?,
    internal val expectedDataset: String?,
    internal val backup: LedgerBackup,
) {
    val requiresSafetyBackup: Boolean get() = kind == ImportKind.DIFFERENT
    val revisionCount: Int get() = backup.revisionCount
    val added: Int get() = changes.count { it.kind == ChangeKind.ADDED }
    val updated: Int get() = changes.count { it.kind == ChangeKind.UPDATED }
    val deleted: Int get() = changes.count { it.kind == ChangeKind.DELETED }
    internal val safetyBackupIssued = AtomicBoolean(false)
}

class StalePreviewException : IllegalStateException("账本已更新，请重新预览")

internal const val BACKUP_FORMAT = 1
internal const val REVISION_FORMAT = 1

internal val ledgerJson = Json { encodeDefaults = true }

@Serializable
internal data class BackupArchive(
    val format: Int,
    val datasetId: String,
    val exportedAt: Long,
    val headId: String?,
    val revisions: List<RecordedRevision>,
)

@Serializable
internal data class RecordedRevision(
    val version: Int,
    val id: String,
    val actorId: String,
    val sequence: Long,
    val parents: List<String>,
    val occurredAt: Long,
    val description: String,
    val restoredFrom: String?,
    val changes: List<RecordedChange>,
    val action: RevisionAction,
) {
    fun row(position: Long) = LedgerRevisionRow(id, position, actorId, sequence, ledgerJson.encodeToString(this))
}

@Serializable
internal data class RecordedChange(
    val record: RecordRef,
    val after: JsonObject?,
)

internal fun LedgerRevisionRow.recorded(): RecordedRevision = ledgerJson.decodeFromString(payload)

internal fun validUuid(value: String): Boolean =
    value.length == 36 && runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

internal fun LedgerState.toRecords(): Map<RecordRef, JsonObject> = buildMap {
    subscriptions.forEach { (id, value) ->
        require(id.isNotBlank() && id == value.id) { "订阅标识与索引不一致" }
        put(RecordRef(RecordKind.SUBSCRIPTION, id), ledgerJson.encodeToJsonElement(value).jsonObject)
    }
    payments.forEach { (id, value) ->
        require(id.isNotBlank() && id == value.id) { "付款标识与索引不一致" }
        put(RecordRef(RecordKind.PAYMENT, id), ledgerJson.encodeToJsonElement(value).jsonObject)
    }
    bundles.forEach { (id, value) ->
        require(id.isNotBlank() && id == value.id) { "联合会员标识与索引不一致" }
        put(RecordRef(RecordKind.BUNDLE, id), ledgerJson.encodeToJsonElement(value).jsonObject)
    }
    rates.forEach { (id, value) ->
        require(id.isNotBlank() && id == value.currency) { "货币代码与汇率索引不一致" }
        put(RecordRef(RecordKind.RATE, id), ledgerJson.encodeToJsonElement(value).jsonObject)
    }
}

internal fun Map<RecordRef, JsonObject>.toState(): LedgerState {
    val subscriptions = mutableMapOf<String, Subscription>()
    val payments = mutableMapOf<String, Payment>()
    val bundles = mutableMapOf<String, Bundle>()
    val rates = mutableMapOf<String, Rate>()
    for ((record, payload) in this) {
        val id = record.id
        require(id.isNotBlank()) { "记录缺少标识" }
        when (record.kind) {
            RecordKind.SUBSCRIPTION -> {
                val value = ledgerJson.decodeFromJsonElement<Subscription>(payload)
                require(value.id == id) { "订阅标识与历史记录不一致" }
                subscriptions[id] = value
            }
            RecordKind.PAYMENT -> {
                val value = ledgerJson.decodeFromJsonElement<Payment>(payload)
                require(value.id == id) { "付款标识与历史记录不一致" }
                payments[id] = value
            }
            RecordKind.BUNDLE -> {
                val value = ledgerJson.decodeFromJsonElement<Bundle>(payload)
                require(value.id == id) { "联合会员标识与历史记录不一致" }
                bundles[id] = value
            }
            RecordKind.RATE -> {
                val value = ledgerJson.decodeFromJsonElement<Rate>(payload)
                require(value.currency == id) { "货币代码与历史记录不一致" }
                rates[id] = value
            }
        }
    }
    return LedgerState(subscriptions = subscriptions, payments = payments, bundles = bundles, rates = rates)
}

internal fun List<LedgerRecordRow>.toRecords(): Map<RecordRef, JsonObject> = associate { row ->
    RecordRef(RecordKind.valueOf(row.kind), row.recordId) to ledgerJson.decodeFromString<JsonObject>(row.payload)
}

internal fun Map<RecordRef, JsonObject>.rows(): List<LedgerRecordRow> = map { (record, payload) ->
    LedgerRecordRow(record.kind.name, record.id, payload.toString())
}

internal fun recordChanges(
    before: Map<RecordRef, JsonObject>,
    after: Map<RecordRef, JsonObject>,
): List<RecordedChange> = (before.keys + after.keys).asSequence()
    .filter { before[it] != after[it] }
    .sortedWith(compareBy({ it.kind.ordinal }, { it.id }))
    .map { RecordedChange(it, after[it]) }
    .toList()

internal fun List<RecordedChange>.diffs(before: Map<RecordRef, JsonObject>): List<RecordDiff> = map { change ->
    val previous = before[change.record]
    val kind = when {
        change.after == null -> ChangeKind.DELETED
        previous == null -> ChangeKind.ADDED
        else -> ChangeKind.UPDATED
    }
    RecordDiff(change.record, kind, previous?.toString(), change.after?.toString())
}

internal fun MutableMap<RecordRef, JsonObject>.applyChanges(changes: List<RecordedChange>) {
    for (change in changes) {
        val after = change.after
        if (after == null) remove(change.record) else put(change.record, after)
    }
}

internal fun RecordedRevision.publicRevision(diffs: List<RecordDiff>) = Revision(
    id, description, occurredAt, actorId, sequence, parents, restoredFrom, diffs, action,
)

internal fun List<RecordedRevision>.history(): List<Revision> {
    val records = mutableMapOf<RecordRef, JsonObject>()
    return map { revision ->
        val entry = revision.publicRevision(revision.changes.diffs(records))
        records.applyChanges(revision.changes)
        entry
    }.asReversed()
}

internal fun List<RecordedRevision>.recordsAt(revisionId: String): Map<RecordRef, JsonObject> {
    val records = mutableMapOf<RecordRef, JsonObject>()
    for (revision in this) {
        records.applyChanges(revision.changes)
        if (revision.id == revisionId) return records
    }
    throw IllegalArgumentException("找不到所选历史版本")
}

internal fun validateBackup(archive: BackupArchive): LedgerBackup {
    require(archive.format == BACKUP_FORMAT) { "备份格式版本不受支持" }
    require(validUuid(archive.datasetId) && archive.exportedAt >= 0) { "备份标识或导出时间无效" }
    require(archive.headId == archive.revisions.lastOrNull()?.id) { "备份标记的最新版本与历史记录不一致" }
    val revisions = mutableSetOf<String>()
    val sequences = mutableMapOf<String, Long>()
    val records = mutableMapOf<RecordRef, JsonObject>()
    var previous: String? = null
    for (revision in archive.revisions) {
        require(revision.version == REVISION_FORMAT) { "备份含有不受支持的历史版本格式" }
        require(validUuid(revision.id) && revision.id !in revisions && validUuid(revision.actorId)) {
            "历史版本标识无效或重复"
        }
        val expectedSequence = Math.incrementExact(sequences[revision.actorId] ?: 0L)
        require(revision.sequence == expectedSequence && revision.parents == listOfNotNull(previous)) {
            "历史版本的来源或顺序无效"
        }
        require(revision.restoredFrom == null || revision.restoredFrom in revisions) { "找不到恢复来源版本" }
        require(revision.occurredAt >= 0 && revision.description.isNotBlank()) { "历史版本的时间或说明无效" }
        val hasValidAction = when (revision.action) {
            RevisionAction.UPDATE -> revision.restoredFrom == null && revision.changes.isNotEmpty()
            RevisionAction.RESTORE -> revision.restoredFrom != null
            RevisionAction.RESTORE_BACKUP -> true
        }
        require(hasValidAction) { "历史版本的操作类型或恢复来源无效" }
        val changedRecords = mutableSetOf<RecordRef>()
        for (change in revision.changes) {
            require(changedRecords.add(change.record) && records[change.record] != change.after) {
                "历史版本包含重复或无效的记录变更"
            }
        }
        records.applyChanges(revision.changes)
        Billing.validate(records.toState())
        revisions += revision.id
        sequences[revision.actorId] = revision.sequence
        previous = revision.id
    }
    return LedgerBackup(archive, records)
}
