package icu.gxb.subtrace.data

import icu.gxb.subtrace.data.eventlog.EventBackup
import icu.gxb.subtrace.data.eventlog.LedgerImportPreview
import icu.gxb.subtrace.data.eventlog.LedgerPreview
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.LedgerEventPayload
import icu.gxb.subtrace.data.eventlog.effectivePlanPrices
import icu.gxb.subtrace.data.eventlog.recordKey
import icu.gxb.subtrace.data.eventlog.backupCredentials
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BackupPolicy
import icu.gxb.subtrace.domain.ReminderPolicy
import icu.gxb.subtrace.domain.BusinessSettings
import icu.gxb.subtrace.domain.PresentationPreferences
import icu.gxb.subtrace.domain.BundleReceipt
import icu.gxb.subtrace.domain.FxSettings
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.time.OffsetDateTime

@Serializable
enum class RecordKind { SUBSCRIPTION, PAYMENT, BUNDLE, RATE, FX_SETTINGS, BUNDLE_RECEIPT, CATEGORY, FIELD_TEMPLATE, BACKUP_SETTINGS, PLAN_PRICE, REMINDER_SETTINGS, BUSINESS_SETTINGS, PRESENTATION_SETTINGS }

@Serializable
data class RecordRef(val kind: RecordKind, val id: String)

enum class ChangeKind { ADDED, UPDATED, DELETED }

@Serializable
enum class RevisionAction { UPDATE, RESTORE, REVERT, MERGE }

data class RecordDiff(val record: RecordRef, val kind: ChangeKind, val before: String?, val after: String?)

@Serializable
internal data class PriceHistoryRecord(val subscriptionId: String, val planName: String, val price: LedgerEventPayload.PlanPrice)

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
        if (record.kind == RecordKind.SUBSCRIPTION) return changes.filter { change ->
            change.record == record || change.record.kind == RecordKind.PLAN_PRICE && listOfNotNull(change.before, change.after).any {
                ledgerJson.decodeFromString<PriceHistoryRecord>(it).subscriptionId == record.id
            }
        }
        if (record.kind != RecordKind.BUNDLE && record.kind != RecordKind.BUNDLE_RECEIPT) return changes.filter { it.record == record }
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
    internal val journalPreview: LedgerPreview?,
) {
    val added: Int get() = changes.count { it.kind == ChangeKind.ADDED }
    val updated: Int get() = changes.count { it.kind == ChangeKind.UPDATED }
    val deleted: Int get() = changes.count { it.kind == ChangeKind.DELETED }
}

enum class ImportKind { FRESH, CURRENT, OLDER, NEWER, MERGE, DIFFERENT }

class LedgerBackup internal constructor(internal val eventBackup: EventBackup) {
    val exportedAt: Long get() = eventBackup.inspection.revisions.lastOrNull()?.header?.recordedAt?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() } ?: 0L
    val revisionCount: Int get() = eventBackup.inspection.revisions.size
    val headId: String? get() = eventBackup.inspection.head
    internal val credentialLocations: Set<String> by lazy { backupCredentials(eventBackup) }
}

class ImportPreview internal constructor(
    val kind: ImportKind,
    val changes: List<RecordDiff>,
    val expectedHead: String?,
    internal val expectedDataset: String?,
    internal val backup: LedgerBackup,
    internal var journalPreview: LedgerImportPreview,
) {
    val requiresSafetyBackup: Boolean get() = kind == ImportKind.DIFFERENT
    val credentialLocations: Set<String> get() = if (kind == ImportKind.CURRENT) emptySet() else journalPreview.credentials
    val revisionCount: Int get() = backup.revisionCount
    val added: Int get() = changes.count { it.kind == ChangeKind.ADDED }
    val updated: Int get() = changes.count { it.kind == ChangeKind.UPDATED }
    val deleted: Int get() = changes.count { it.kind == ChangeKind.DELETED }
}

class StalePreviewException : IllegalStateException("账本已更新，请重新预览")

internal val ledgerJson = Json { encodeDefaults = true }
internal fun subscriptionRecord(payload: String): Subscription = ledgerJson.decodeFromString(payload)
internal fun bundleRecord(payload: JsonObject): Bundle = ledgerJson.decodeFromJsonElement(payload)
internal fun bundleReceiptRecord(payload: JsonObject): BundleReceipt = ledgerJson.decodeFromJsonElement(payload)

/** 为历史界面生成当时的显示记录，保留编译后的实际分摊份额。 */
internal fun LedgerState.toRecords(): Map<RecordRef, JsonObject> = buildMap {
    categories.forEach { (id, value) -> put(RecordRef(RecordKind.CATEGORY, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
    fieldTemplates.forEach { (id, value) -> put(RecordRef(RecordKind.FIELD_TEMPLATE, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
    subscriptions.forEach { (id, value) -> put(RecordRef(RecordKind.SUBSCRIPTION, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
    payments.forEach { (id, value) -> put(RecordRef(RecordKind.PAYMENT, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
    bundles.forEach { (id, value) -> put(RecordRef(RecordKind.BUNDLE, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
    rates.forEach { (id, value) -> put(RecordRef(RecordKind.RATE, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
    if (fx != FxSettings()) put(RecordRef(RecordKind.FX_SETTINGS, "ledger-currency"), ledgerJson.encodeToJsonElement(fx).jsonObject)
    if (backupPolicy != BackupPolicy()) put(RecordRef(RecordKind.BACKUP_SETTINGS, "ledger-backup"), ledgerJson.encodeToJsonElement(backupPolicy).jsonObject)
    if (reminderPolicy != ReminderPolicy()) put(RecordRef(RecordKind.REMINDER_SETTINGS, "ledger-reminder"), ledgerJson.encodeToJsonElement(reminderPolicy).jsonObject)
    if (businessSettings != BusinessSettings()) put(RecordRef(RecordKind.BUSINESS_SETTINGS, "ledger-business"), ledgerJson.encodeToJsonElement(businessSettings).jsonObject)
    if (presentation != PresentationPreferences()) put(RecordRef(RecordKind.PRESENTATION_SETTINGS, "ledger-presentation"), ledgerJson.encodeToJsonElement(presentation).jsonObject)
    bundleReceipts.forEach { (id, value) -> put(RecordRef(RecordKind.BUNDLE_RECEIPT, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
}

internal fun CompiledLedger.priceHistoryRecords(): Map<RecordRef, JsonObject> = facts.effectivePlanPrices()
    .filter { subscriptions[plans.getValue(it.price.plan).subscription]?.removed == false }.associate { row ->
        val plan = plans.getValue(row.price.plan)
        RecordRef(RecordKind.PLAN_PRICE, row.price.recordKey()) to
            ledgerJson.encodeToJsonElement(PriceHistoryRecord(plan.subscription.value, plan.name, row.price)).jsonObject
    }

internal fun recordDiffs(before: Map<RecordRef, JsonObject>, after: Map<RecordRef, JsonObject>): List<RecordDiff> =
    (before.keys + after.keys).filter { before[it] != after[it] }.sortedWith(compareBy({ it.kind.ordinal }, { it.id })).map { record ->
        val previous = before[record]
        val current = after[record]
        val kind = when {
            current == null -> ChangeKind.DELETED
            previous == null -> ChangeKind.ADDED
            else -> ChangeKind.UPDATED
        }
        RecordDiff(record, kind, previous?.toString(), current?.toString())
    }
