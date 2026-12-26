package icu.gxb.subtrace.data

import icu.gxb.subtrace.data.eventlog.EventBackup
import icu.gxb.subtrace.data.eventlog.LedgerImportPreview
import icu.gxb.subtrace.data.eventlog.LedgerPreview
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.LedgerEventPayload
import icu.gxb.subtrace.data.eventlog.FactEvent
import icu.gxb.subtrace.data.eventlog.LedgerEventCodec
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.CoverageKind
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.data.eventlog.MerchantCredit
import icu.gxb.subtrace.data.eventlog.MerchantSpend
import icu.gxb.subtrace.data.eventlog.MerchantExpire
import icu.gxb.subtrace.data.eventlog.MerchantWithdraw
import icu.gxb.subtrace.data.eventlog.CashSource
import icu.gxb.subtrace.data.eventlog.SubscriptionMerge
import icu.gxb.subtrace.data.eventlog.SubscriptionSplit
import icu.gxb.subtrace.data.eventlog.effectivePlanPrices
import icu.gxb.subtrace.data.eventlog.initialHomeSetting
import icu.gxb.subtrace.data.eventlog.presentationPreferences
import icu.gxb.subtrace.data.eventlog.recordKey
import icu.gxb.subtrace.data.eventlog.backupCredentials
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BackupPolicy
import icu.gxb.subtrace.domain.ReminderPolicy
import icu.gxb.subtrace.domain.BusinessSettings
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
enum class RecordKind { SUBSCRIPTION, PAYMENT, BUNDLE, RATE, FX_SETTINGS, BUNDLE_RECEIPT, CATEGORY, FIELD_TEMPLATE, BACKUP_SETTINGS, PLAN_PRICE, REMINDER_SETTINGS, BUSINESS_SETTINGS, PRESENTATION_SETTINGS, FACT, SERVICE_TEMPLATE, BUDGET }

@Serializable
data class RecordRef(val kind: RecordKind, val id: String)

enum class ChangeKind { ADDED, UPDATED, DELETED }

@Serializable
enum class RevisionAction { UPDATE, RESTORE, REVERT, MERGE }

data class RecordDiff(val record: RecordRef, val kind: ChangeKind, val before: String?, val after: String?)

@Serializable
internal data class PriceHistoryRecord(val subscriptionId: String, val planName: String, val price: LedgerEventPayload.PlanPrice)

@Serializable
internal data class LedgerFactHistoryRecord(val subscriptionId: String, val entitlementId: String? = null, val planName: String? = null, val event: FactEvent)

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
            return changes.filter { change -> change.record.kind == RecordKind.PAYMENT && change.record.id in relatedPayments ||
                change.record.kind == RecordKind.FACT && listOfNotNull(change.before, change.after).any {
                    ledgerJson.decodeFromString<LedgerFactHistoryRecord>(it).entitlementId in relatedPayments
                } }
        }
        if (record.kind == RecordKind.SUBSCRIPTION) return changes.filter { change ->
            change.record == record || when (change.record.kind) {
                RecordKind.PLAN_PRICE -> listOfNotNull(change.before, change.after).any { ledgerJson.decodeFromString<PriceHistoryRecord>(it).subscriptionId == record.id }
                RecordKind.FACT -> listOfNotNull(change.before, change.after).any { ledgerJson.decodeFromString<LedgerFactHistoryRecord>(it).subscriptionId == record.id }
                else -> false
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
private val presentationRecord = RecordRef(RecordKind.PRESENTATION_SETTINGS, "ledger-presentation")

/** 创建账本时确定的启动页是后续修改的比较起点。 */
internal fun CompiledLedger.initialPresentationRecord(): Pair<RecordRef, JsonObject> {
    val home = initialHomeSetting
    val initial = if (settings[home.key] == home.value) mapOf(home.key to home.value) else emptyMap()
    return presentationRecord to ledgerJson.encodeToJsonElement(presentationPreferences(initial)).jsonObject
}

internal fun subscriptionRecord(payload: String): Subscription = ledgerJson.decodeFromString(payload)
internal fun bundleRecord(payload: JsonObject): Bundle = ledgerJson.decodeFromJsonElement(payload)
internal fun bundleReceiptRecord(payload: JsonObject): BundleReceipt = ledgerJson.decodeFromJsonElement(payload)

internal fun MutableMap<RecordRef, JsonObject>.putSubscriptionRecords(state: LedgerState) {
    state.subscriptions.forEach { (id, value) -> put(RecordRef(RecordKind.SUBSCRIPTION, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
    state.payments.forEach { (id, value) -> put(RecordRef(RecordKind.PAYMENT, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
}

/** 为历史界面生成当时的显示记录，保留编译后的实际分摊份额。 */
internal fun LedgerState.toRecords(): Map<RecordRef, JsonObject> = buildMap {
    categories.forEach { (id, value) -> put(RecordRef(RecordKind.CATEGORY, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
    fieldTemplates.forEach { (id, value) -> put(RecordRef(RecordKind.FIELD_TEMPLATE, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
    serviceTemplates.forEach { (id, value) -> put(RecordRef(RecordKind.SERVICE_TEMPLATE, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
    budgets.forEach { (id, value) -> put(RecordRef(RecordKind.BUDGET, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
    putSubscriptionRecords(this@toRecords)
    bundles.forEach { (id, value) -> put(RecordRef(RecordKind.BUNDLE, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
    rates.forEach { (id, value) -> put(RecordRef(RecordKind.RATE, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
    if (fx != FxSettings()) put(RecordRef(RecordKind.FX_SETTINGS, "ledger-currency"), ledgerJson.encodeToJsonElement(fx).jsonObject)
    if (backupPolicy != BackupPolicy()) put(RecordRef(RecordKind.BACKUP_SETTINGS, "ledger-backup"), ledgerJson.encodeToJsonElement(backupPolicy).jsonObject)
    if (reminderPolicy != ReminderPolicy()) put(RecordRef(RecordKind.REMINDER_SETTINGS, "ledger-reminder"), ledgerJson.encodeToJsonElement(reminderPolicy).jsonObject)
    if (businessSettings != BusinessSettings()) put(RecordRef(RecordKind.BUSINESS_SETTINGS, "ledger-business"), ledgerJson.encodeToJsonElement(businessSettings).jsonObject)
    put(presentationRecord, ledgerJson.encodeToJsonElement(presentation).jsonObject)
    bundleReceipts.forEach { (id, value) -> put(RecordRef(RecordKind.BUNDLE_RECEIPT, id), ledgerJson.encodeToJsonElement(value).jsonObject) }
}

internal fun CompiledLedger.priceHistoryRecords(): Map<RecordRef, JsonObject> = facts.effectivePlanPrices()
    .filter { subscriptions[plans.getValue(it.price.plan).subscription]?.removed == false }.associate { row ->
        val plan = plans.getValue(row.price.plan)
        RecordRef(RecordKind.PLAN_PRICE, row.price.recordKey()) to
            ledgerJson.encodeToJsonElement(PriceHistoryRecord(plan.subscription.value, plan.name, row.price)).jsonObject
    }

internal fun CompiledLedger.serviceFactRecords(): Map<RecordRef, JsonObject> = buildMap {
    val firstAllocation = allocations.groupBy { it.cash }.mapValues { (_, values) -> values.first() }
    fun entitlementOwner(id: LedgerId) = entitlements[id]?.subscription
    fun cashOwner(id: LedgerId) = cash[id]?.subscription ?: firstAllocation[id]?.destination?.reference?.let(::entitlementOwner)
    for (fact in facts.activeFacts) {
        val payload = fact.payload
        val entitlement = when (payload) {
            is LedgerEventPayload.EntitlementTrial, is LedgerEventPayload.EntitlementGrace, is LedgerEventPayload.EntitlementGrant -> fact.id
            is LedgerEventPayload.EntitlementPause -> payload.entitlement
            is LedgerEventPayload.EntitlementResume -> (facts.facts[payload.pause]?.payload as? LedgerEventPayload.EntitlementPause)?.entitlement
            is LedgerEventPayload.EntitlementEnd -> payload.entitlement
            is LedgerEventPayload.CashRefund -> payload.entitlement
            is LedgerEventPayload.CashPay -> firstAllocation[fact.id]?.destination?.reference?.takeIf(entitlements::containsKey)
            is MerchantSpend -> payload.entitlement
            else -> null
        }
        val owner = when (payload) {
            is SubscriptionMerge -> payload.into
            is SubscriptionSplit -> payload.into
            is LedgerEventPayload.EntitlementTrial -> payload.subscription
            is LedgerEventPayload.EntitlementGrace -> payload.subscription
            is LedgerEventPayload.EntitlementGrant -> payload.subscription.takeIf { payload.coverage != CoverageKind.PRIMARY || payload.declaredAmount != null }
            is LedgerEventPayload.EntitlementPause, is LedgerEventPayload.EntitlementResume, is LedgerEventPayload.EntitlementEnd -> entitlement?.let(::entitlementOwner)
            is LedgerEventPayload.PlanSchedule -> payload.subscription.takeIf { plans[payload.plan]?.implicit != true || subscriptions[it]?.profile?.registeredOn != payload.from }
            is LedgerEventPayload.RenewalCancel -> payload.subscription.takeIf { payload.effective.day.isAfter(fact.position.instant.atZone(timezone).toLocalDate()) }
            is LedgerEventPayload.RenewalResume -> payload.subscription.takeIf { payload.effective.day.isAfter(fact.position.instant.atZone(timezone).toLocalDate()) }
            is LedgerEventPayload.CashPay -> cashOwner(fact.id).takeIf { payload.source == CashSource.PREDEPOSIT || payload.amount == RecordedAmount.Pending ||
                payload.amount is RecordedAmount.Known && payload.booking == null && payload.amount.currency != exchange.initial.code }
            is LedgerEventPayload.CashRefund -> entitlement?.let(::entitlementOwner) ?: cashOwner(payload.payment)
            is MerchantCredit -> merchantBalances[fact.id]?.subscription ?: payload.subscription
            is MerchantSpend -> entitlement?.let(::entitlementOwner)
            is MerchantExpire -> merchantBalances[payload.credit]?.subscription
            is MerchantWithdraw -> merchantBalances[payload.credit]?.subscription
            else -> null
        } ?: continue
        if (subscriptions[owner]?.removed != false) continue
        val plan = (payload as? LedgerEventPayload.PlanSchedule)?.plan ?: entitlement?.let { entitlements[it]?.definition?.plan }
        put(RecordRef(RecordKind.FACT, fact.id.value), ledgerJson.encodeToJsonElement(LedgerFactHistoryRecord(owner.value,
            entitlement?.value, plan?.let { plans[it]?.name }, LedgerEventCodec.encode(fact.id, payload))).jsonObject)
    }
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
