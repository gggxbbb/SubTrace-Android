package icu.gxb.subtrace.data

import icu.gxb.subtrace.domain.AllocationRule
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundleReceipt
import icu.gxb.subtrace.domain.FieldTemplate
import icu.gxb.subtrace.domain.FxSettings
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.Rate
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.domainFieldTemplate
import icu.gxb.subtrace.domain.withCategoryIdentities
import icu.gxb.subtrace.data.eventlog.EventBackup
import icu.gxb.subtrace.data.eventlog.backupCredentials
import icu.gxb.subtrace.data.eventlog.LedgerImportPreview
import icu.gxb.subtrace.data.eventlog.LedgerPreview
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

@Serializable
enum class RecordKind { SUBSCRIPTION, PAYMENT, BUNDLE, RATE, FX_SETTINGS, BUNDLE_RECEIPT, CATEGORY, FIELD_TEMPLATE }

@Serializable
data class RecordRef(val kind: RecordKind, val id: String)

enum class ChangeKind { ADDED, UPDATED, DELETED }

@Serializable
enum class RevisionAction { UPDATE, RESTORE, RESTORE_BACKUP, REVERT }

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

    internal fun changesFor(record: RecordRef?, relatedPayments: Set<String> = emptySet()): List<RecordDiff> {
        if (record == null) return changes
        if (record.kind == RecordKind.PAYMENT && relatedPayments.isNotEmpty()) {
            return changes.filter { it.record.kind == RecordKind.PAYMENT && it.record.id in relatedPayments }
        }
        if (record.kind != RecordKind.BUNDLE && record.kind != RecordKind.BUNDLE_RECEIPT) {
            return changes.filter { it.record == record }
        }
        val receipt = RecordRef(RecordKind.BUNDLE_RECEIPT, record.id)
        val members = changes.filter { it.record == receipt }.flatMap { change ->
            listOfNotNull(change.before, change.after).flatMap { ledgerJson.decodeFromString<BundleReceipt>(it).memberIds }
        }.toSet()
        return changes.filter { change ->
            when (change.record.kind) {
                RecordKind.BUNDLE, RecordKind.BUNDLE_RECEIPT -> change.record.id == record.id
                RecordKind.PAYMENT -> change.record.id in members || listOfNotNull(change.before, change.after).any {
                    ledgerJson.decodeFromString<Payment>(it).bundleId == record.id
                }
                else -> false
            }
        }
    }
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
    internal val planEffects: List<PlanCostChange>,
    val credentialLocations: Set<String>,
    internal val journalPreview: LedgerPreview? = null,
) {
    val added: Int get() = changes.count { it.kind == ChangeKind.ADDED }
    val updated: Int get() = changes.count { it.kind == ChangeKind.UPDATED }
    val deleted: Int get() = changes.count { it.kind == ChangeKind.DELETED }
}

enum class ImportKind { FRESH, CURRENT, OLDER, NEWER, MERGE, DIFFERENT }

class LedgerBackup internal constructor(
    private val legacyArchive: BackupArchive?,
    internal val records: Map<RecordRef, JsonObject>,
    internal val eventBackup: EventBackup? = null,
) {
    internal val archive: BackupArchive get() = requireNotNull(legacyArchive) { "新版备份使用事件文件" }
    val exportedAt: Long get() = legacyArchive?.exportedAt ?: eventBackup?.inspection?.revisions?.lastOrNull()?.header?.recordedAt
        ?.let { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() } ?: 0L
    val revisionCount: Int get() = legacyArchive?.revisions?.size ?: requireNotNull(eventBackup).inspection.revisions.size
    val headId: String? get() = legacyArchive?.headId ?: eventBackup?.inspection?.head
    internal val credentialLocations: Set<String> by lazy {
        legacyArchive?.let { backupCredentialLocations(it.revisions) }
            ?: eventBackup?.let(::backupCredentials).orEmpty()
    }
}

class ImportPreview internal constructor(
    val kind: ImportKind,
    val changes: List<RecordDiff>,
    val expectedHead: String?,
    internal val expectedDataset: String?,
    internal val backup: LedgerBackup,
    internal var journalPreview: LedgerImportPreview? = null,
) {
    val requiresSafetyBackup: Boolean get() = kind == ImportKind.DIFFERENT
    val credentialLocations: Set<String> get() = if (kind == ImportKind.CURRENT) emptySet() else journalPreview?.credentials ?: backup.credentialLocations
    val revisionCount: Int get() = backup.revisionCount
    val added: Int get() = changes.count { it.kind == ChangeKind.ADDED }
    val updated: Int get() = changes.count { it.kind == ChangeKind.UPDATED }
    val deleted: Int get() = changes.count { it.kind == ChangeKind.DELETED }
    internal val safetyBackupIssued = AtomicBoolean(false)
}

class StalePreviewException : IllegalStateException("账本已更新，请重新预览")

internal const val BACKUP_FORMAT = 6
internal const val REVISION_FORMAT = 6

private const val FX_ID = "ledger-currency"
private val planPaymentFields = setOf("planName", "upgrade", "onlyExpiry", "term")

internal val ledgerJson = Json { encodeDefaults = true }

internal fun subscriptionRecord(payload: String): Subscription =
    subscriptionRecord(ledgerJson.parseToJsonElement(payload).jsonObject)

private fun subscriptionRecord(payload: JsonObject): Subscription {
    val fields = payload - setOf("anchorDay", "autoRenew", "inactiveSinceDay")
    return ledgerJson.decodeFromJsonElement<Subscription>(JsonObject(fields))
}

internal fun bundleRecord(payload: JsonObject): Bundle {
    val bundle = ledgerJson.decodeFromJsonElement<Bundle>(payload)
    return if ("allocationRule" in payload) bundle else bundle.copy(allocationRule = AllocationRule.KNOWN_PRICES)
}

internal fun bundleReceiptRecord(payload: JsonObject): BundleReceipt {
    val receipt = ledgerJson.decodeFromJsonElement<BundleReceipt>(payload)
    return receipt.copy(bundle = bundleRecord(payload.getValue("bundle").jsonObject))
}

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
)

@Serializable
internal data class RecordedChange(
    val record: RecordRef,
    val after: JsonObject?,
)

internal fun validUuid(value: String): Boolean =
    value.length == 36 && runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

internal fun LedgerState.toRecords(): Map<RecordRef, JsonObject> = buildMap {
    val categorized = this@toRecords.withCategoryIdentities()
    categorized.categories.forEach { (id, value) ->
        put(RecordRef(RecordKind.CATEGORY, id), ledgerJson.encodeToJsonElement(value).jsonObject)
    }
    fieldTemplates.forEach { (id, value) ->
        require(id.isNotBlank() && id == value.id) { "字段模板标识与索引不一致" }
        put(RecordRef(RecordKind.FIELD_TEMPLATE, id), ledgerJson.encodeToJsonElement(value).jsonObject)
    }
    categorized.subscriptions.forEach { (id, value) ->
        require(id.isNotBlank() && id == value.id) { "订阅标识与索引不一致" }
        put(RecordRef(RecordKind.SUBSCRIPTION, id), ledgerJson.encodeToJsonElement(value).jsonObject)
    }
    payments.forEach { (id, value) ->
        require(id.isNotBlank() && id == value.id) { "付款标识与索引不一致" }
        val payload = ledgerJson.encodeToJsonElement(value).jsonObject
        put(RecordRef(RecordKind.PAYMENT, id), if (value.source == PaymentSource.BUNDLE) JsonObject(payload - "amount") else payload)
    }
    bundles.forEach { (id, value) ->
        require(id.isNotBlank() && id == value.id) { "联合会员标识与索引不一致" }
        put(RecordRef(RecordKind.BUNDLE, id), ledgerJson.encodeToJsonElement(value).jsonObject)
    }
    rates.forEach { (id, value) ->
        require(id.isNotBlank() && id == value.currency) { "货币代码与汇率索引不一致" }
        put(RecordRef(RecordKind.RATE, id), ledgerJson.encodeToJsonElement(value).jsonObject)
    }
    if (fx != FxSettings()) put(RecordRef(RecordKind.FX_SETTINGS, FX_ID), ledgerJson.encodeToJsonElement(fx).jsonObject)
    bundleReceipts.forEach { (id, value) ->
        require(id == value.bundle.id) { "联合会员付款凭证与索引不一致" }
        put(RecordRef(RecordKind.BUNDLE_RECEIPT, id), ledgerJson.encodeToJsonElement(value).jsonObject)
    }
}

internal fun Map<RecordRef, JsonObject>.toState(): LedgerState {
    val subscriptions = mutableMapOf<String, Subscription>()
    val categories = mutableMapOf<String, SubscriptionCategory>()
    val templates = mutableMapOf<String, FieldTemplate>()
    val payments = mutableMapOf<String, Payment>()
    val bundles = mutableMapOf<String, Bundle>()
    val rates = mutableMapOf<String, Rate>()
    val receipts = mutableMapOf<String, BundleReceipt>()
    var fx = FxSettings()
    for ((record, payload) in this) {
        val id = record.id
        require(id.isNotBlank()) { "记录缺少标识" }
        when (record.kind) {
            RecordKind.FIELD_TEMPLATE -> {
                val value = ledgerJson.decodeFromJsonElement<FieldTemplate>(payload)
                require(value.id == id) { "字段模板标识与历史记录不一致" }
                templates[id] = value
            }
            RecordKind.CATEGORY -> {
                val value = ledgerJson.decodeFromJsonElement<SubscriptionCategory>(payload)
                require(value.id == id) { "分类标识与历史记录不一致" }
                categories[id] = value
            }
            RecordKind.SUBSCRIPTION -> {
                val value = subscriptionRecord(payload)
                require(value.id == id) { "订阅标识与历史记录不一致" }
                subscriptions[id] = value
            }
            RecordKind.PAYMENT -> {
                val value = ledgerJson.decodeFromJsonElement<Payment>(payload)
                require(value.id == id) { "付款标识与历史记录不一致" }
                require(value.source != PaymentSource.BUNDLE || "amount" !in payload) { "分摊记录只能保存分摊依据" }
                payments[id] = value
            }
            RecordKind.BUNDLE -> {
                val value = bundleRecord(payload)
                require(value.id == id) { "联合会员标识与历史记录不一致" }
                bundles[id] = value
            }
            RecordKind.RATE -> {
                val value = ledgerJson.decodeFromJsonElement<Rate>(payload)
                require(value.currency == id) { "货币代码与历史记录不一致" }
                rates[id] = value
            }
            RecordKind.FX_SETTINGS -> {
                require(id == FX_ID) { "主币设置标识无效" }
                fx = ledgerJson.decodeFromJsonElement<FxSettings>(payload)
            }
            RecordKind.BUNDLE_RECEIPT -> {
                val value = bundleReceiptRecord(payload)
                require(id == value.bundle.id) { "联合会员付款凭证与历史标识不一致" }
                receipts[id] = value
            }
        }
    }
    return Billing.deriveBundleShares(LedgerState(subscriptions = subscriptions, payments = payments,
        bundles = bundles, rates = rates, fx = fx, bundleReceipts = receipts, categories = categories,
        fieldTemplates = templates).withCategoryIdentities())
}

internal fun MutableMap<RecordRef, JsonObject>.keepReferencedFieldTemplates(
    source: Map<RecordRef, JsonObject>,
    kept: (String) -> Unit = {},
) {
    val references = mutableMapOf<String, MutableSet<String>>()
    for ((record, payload) in this) {
        if (record.kind != RecordKind.SUBSCRIPTION) continue
        val subscription = subscriptionRecord(payload)
        subscription.templateId?.let { references.getOrPut(it) { mutableSetOf() } }
        for ((id, fields) in subscription.fieldValues) references.getOrPut(id) { mutableSetOf() }.addAll(fields.keys)
    }
    for ((id, usedFields) in references) {
        val record = RecordRef(RecordKind.FIELD_TEMPLATE, id)
        val preset = domainFieldTemplate.takeIf { it.id == id }
        val selected = this[record]?.let { ledgerJson.decodeFromJsonElement<FieldTemplate>(it) } ?: preset
        val missing = usedFields - selected?.fields.orEmpty().map { it.id }.toSet()
        if (selected != null && missing.isEmpty()) continue
        val retained = source[record]?.let { ledgerJson.decodeFromJsonElement<FieldTemplate>(it) } ?: preset ?: continue
        val value = if (selected == null) retained else selected.copy(fields = selected.fields +
            retained.fields.filter { it.id in missing }.map { it.copy(retired = true) })
        if (value != selected) {
            put(record, ledgerJson.encodeToJsonElement(value).jsonObject)
            kept(value.name)
        }
    }
}

/** 首次写入格式 5 时补齐分类记录，原有订阅的其他历史字段保持原样。 */
internal fun Map<RecordRef, JsonObject>.withCategoryIdentities(): Map<RecordRef, JsonObject> {
    val state = toState()
    return toMutableMap().apply {
        state.categories.forEach { (id, category) ->
            putIfAbsent(RecordRef(RecordKind.CATEGORY, id), ledgerJson.encodeToJsonElement(category).jsonObject)
        }
        state.subscriptions.forEach { (id, sub) ->
            val ref = RecordRef(RecordKind.SUBSCRIPTION, id)
            val original = getValue(ref)
            if (sub.categoryId != null && "categoryId" !in original) {
                put(ref, JsonObject(original + ("categoryId" to JsonPrimitive(sub.categoryId))))
            }
        }
    }
}

internal fun restoreCategoryRecords(ref: RecordRef, result: MutableMap<RecordRef, JsonObject>, historical: Map<RecordRef, JsonObject>) {
    val earlier = historical.toState()
    fun restoreCategory(category: SubscriptionCategory): JsonObject {
        val key = RecordRef(RecordKind.CATEGORY, category.id)
        require(result.none { (other, payload) ->
            other.kind == RecordKind.CATEGORY && other != key && ledgerJson.decodeFromJsonElement<SubscriptionCategory>(payload).name == category.name
        }) { "请先重命名当前同名分类「${category.name}」" }
        return ledgerJson.encodeToJsonElement(category).jsonObject.also { result[key] = it }
    }
    if (ref.kind == RecordKind.SUBSCRIPTION) {
        val member = earlier.subscriptions[ref.id] ?: return
        val id = member.categoryId ?: return
        val category = RecordRef(RecordKind.CATEGORY, id)
        val payload = result[category] ?: restoreCategory(earlier.categories.getValue(id))
        val name = ledgerJson.decodeFromJsonElement<SubscriptionCategory>(payload).name
        result[ref] = JsonObject(result.getValue(ref) + mapOf("categoryId" to JsonPrimitive(id), "category" to JsonPrimitive(name)))
    } else if (ref.kind == RecordKind.CATEGORY) {
        val category = earlier.categories[ref.id]
        if (category != null) restoreCategory(category)
        for ((key, payload) in result.toMap()) {
            if (key.kind != RecordKind.SUBSCRIPTION || subscriptionRecord(payload).categoryId != ref.id) continue
            val updated = if (category != null) payload + ("category" to JsonPrimitive(category.name))
                else (payload - "categoryId") + ("category" to JsonPrimitive(""))
            result[key] = JsonObject(updated)
        }
    }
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

internal data class ReplayedLedger(val records: Map<RecordRef, JsonObject>, val history: List<Revision>)

internal fun List<RecordedRevision>.history(): List<Revision> = replay(includeHistory = true).history

internal fun List<RecordedRevision>.recordsAt(revisionId: String): Map<RecordRef, JsonObject> {
    val index = indexOfFirst { it.id == revisionId }
    require(index >= 0) { "找不到所选历史版本" }
    return subList(0, index + 1).replay().records
}

internal fun validateBackup(archive: BackupArchive): LedgerBackup {
    require(archive.format in 1..BACKUP_FORMAT) { "备份格式版本不受支持" }
    require(archive.revisions.none { it.version >= 3 && it.version > archive.format }) { "备份格式与账目版本不匹配" }
    require(validUuid(archive.datasetId) && archive.exportedAt >= 0) { "备份标识或导出时间无效" }
    require(archive.headId == archive.revisions.lastOrNull()?.id) { "备份标记的最新版本与历史记录不一致" }
    return LedgerBackup(archive, archive.revisions.replay(validate = true).records)
}

/** 每次调用只根据提供的版本序列还原记录。工作副本和差异列表都只在该次计算中使用。 */
internal fun List<RecordedRevision>.replay(includeHistory: Boolean = false, validate: Boolean = false): ReplayedLedger {
    val history = mutableListOf<Revision>()
    val revisions = mutableSetOf<String>()
    val sequences = mutableMapOf<String, Long>()
    val records = mutableMapOf<RecordRef, JsonObject>()
    var previous: String? = null
    var previousState: LedgerState? = null
    var minimumVersion = 1
    var checkLegacyCategories = false
    for (revision in this) {
        val restoring = revision.action == RevisionAction.RESTORE || revision.action == RevisionAction.RESTORE_BACKUP
        if (checkLegacyCategories && revision.version >= 5 && !restoring) records.putAll(records.withCategoryIdentities())
        checkLegacyCategories = revision.version < 5 || restoring
        if (includeHistory) history.add(revision.publicRevision(revision.changes.diffs(records)))
        if (validate) {
            require(revision.version >= minimumVersion) { "历史版本格式出现倒退" }
            if (revision.version >= 3) minimumVersion = revision.version
            validateRevision(revision, records, revisions, sequences, previous)
            revisions += revision.id
            sequences[revision.actorId] = revision.sequence
            previous = revision.id
        }
        records.applyChanges(revision.changes)
        if (validate) {
            val state = records.toState()
            Billing.validate(state)
            if (revision.version >= 3) {
                val sourceId = if (revision.action == RevisionAction.REVERT) {
                    first { it.id == revision.restoredFrom }.parents.singleOrNull()
                } else revision.restoredFrom
                val source = sourceId?.let { recordsAt(it) }
                if (revision.action == RevisionAction.RESTORE_BACKUP) {
                    require(records == source.orEmpty()) { "恢复后的账本与所选备份版本不符" }
                } else {
                    Billing.validateEdits(previousState ?: LedgerState(), state, source?.toState())
                }
            }
            previousState = state
        }
    }
    return ReplayedLedger(records, history.asReversed())
}

private fun validateRevision(
    revision: RecordedRevision,
    records: Map<RecordRef, JsonObject>,
    revisions: Set<String>,
    sequences: Map<String, Long>,
    previous: String?,
) {
    require(revision.version in 1..REVISION_FORMAT) { "备份含有不受支持的历史版本格式" }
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
        RevisionAction.REVERT -> revision.version >= 5 && revision.restoredFrom != null && revision.changes.isNotEmpty()
    }
    require(hasValidAction) { "历史版本的操作类型或恢复来源无效" }
    val changedRecords = mutableSetOf<RecordRef>()
    for (change in revision.changes) {
        if (revision.version < 5) require(change.record.kind != RecordKind.CATEGORY) { "旧版本不支持独立分类" }
        if (revision.version < 6) require(change.record.kind != RecordKind.FIELD_TEMPLATE) { "旧版本不支持字段模板" }
        require(changedRecords.add(change.record) && records[change.record] != change.after) {
            "历史版本包含重复或无效的记录变更"
        }
        val payload = change.after ?: continue
        if (revision.version < 6) {
            val lifetime = when (change.record.kind) {
                RecordKind.PAYMENT -> "lifetime" in payload || "refundDay" in payload || payload["endDay"] == JsonNull
                RecordKind.BUNDLE -> payload["endDay"] == JsonNull
                RecordKind.BUNDLE_RECEIPT -> payload.getValue("bundle").jsonObject["endDay"] == JsonNull ||
                    payload.getValue("members").jsonObject.values.any { row ->
                        val member = row.jsonObject
                        "lifetime" in member || "refundDay" in member || member["endDay"] == JsonNull
                    }
                else -> false
            }
            require(!lifetime) { "旧版本不支持终身权益" }
        }
        if (change.record.kind == RecordKind.SUBSCRIPTION) {
            if (revision.version < 6) require("templateId" !in payload && "fieldValues" !in payload) { "旧版本不支持自定义字段" }
            if (revision.version < 5) require("categoryId" !in payload) { "旧版本不支持分类标识" }
            else if (revision.action == RevisionAction.UPDATE || revision.action == RevisionAction.REVERT) {
                val sub = subscriptionRecord(payload)
                require(sub.category.isBlank() == (sub.categoryId == null)) { "订阅分类名称与标识不一致" }
            }
        }
        if (revision.version < 4 && change.record.kind == RecordKind.PAYMENT) {
            require(payload.keys.none { it in planPaymentFields }) { "旧版本不能写入套餐或新服务期限记录" }
        }
        if (revision.version < 3) {
            when (change.record.kind) {
                RecordKind.PAYMENT -> require("confirmedRefundExcess" !in payload) { "旧版本不支持退款汇差确认" }
                RecordKind.SUBSCRIPTION -> require("estimateFirstRenewal" !in payload && "reportIncluded" !in payload) {
                    "旧版本不支持这项订阅设置"
                }
                else -> Unit
            }
        }
        val rule = when (change.record.kind) {
            RecordKind.BUNDLE -> "allocationRule" in payload
            RecordKind.BUNDLE_RECEIPT -> "allocationRule" in payload.getValue("bundle").jsonObject
            else -> continue
        }
        if (revision.version < 3) require(!rule) { "旧版本不能写入新的分摊方式" }
        else if (revision.action == RevisionAction.UPDATE) require(rule) { "联合会员缺少已确认的分摊方式" }
    }
}
