package icu.gxb.subtrace.data

import android.content.Context
import android.util.AtomicFile
import androidx.room.Room
import androidx.room.withTransaction
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.FxSettings
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Rate
import icu.gxb.subtrace.domain.isBundleAllocation
import icu.gxb.subtrace.domain.plain
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.math.BigDecimal

internal data class CurrencyRequest(
    val datasetId: String?,
    val head: String?,
    val position: Long,
    val settings: FxSettings,
    val rates: Map<String, Rate>,
)

internal data class RevisionReceipt(val previousHead: String?, val appliedHead: String, val datasetId: String)

class LedgerStore private constructor(
    private val database: LedgerDatabase,
    private val installationId: () -> String,
    private val clock: () -> Long,
) : AutoCloseable {
    internal constructor(
        database: LedgerDatabase,
        actorId: String,
        clock: () -> Long = System::currentTimeMillis,
    ) : this(database, { actorId }, clock)

    private val dao = database.ledgerDao()

    private val journal = dao.observeRevisionParts(0).map { it.recorded() }

    val state: Flow<LedgerState> = journal
        .map { it.replay().records.toState() }
        .flowOn(Dispatchers.Default)

    val history: Flow<List<Revision>> = journal
        .map { it.history() }
        .flowOn(Dispatchers.Default)

    val snapshot: Flow<LedgerSnapshot> = journal.map { revisions ->
        val result = revisions.replay(includeHistory = true)
        LedgerSnapshot(result.records.toState(), result.history)
    }.flowOn(Dispatchers.Default)

    suspend fun update(description: String, transform: (LedgerState) -> LedgerState) {
        updateWithReceipt(description, transform)
    }

    internal suspend fun updateWithReceipt(description: String, transform: (LedgerState) -> LedgerState): RevisionReceipt? {
        require(description.isNotBlank()) { "版本说明不能为空" }
        return database.withTransaction {
            val journal = recordedRevisions()
            val before = journal.replay().records.toState()
            val next = Billing.retainReceiptFacts(transform(before))
            Billing.validate(next)
            Billing.validateEdits(before, next)
            val changes = recordChanges(before.toRecords(), next.toRecords())
            if (changes.isEmpty()) return@withTransaction null
            val applied = appendRevision(description, changes)
            RevisionReceipt(journal.lastOrNull()?.id, applied, checkNotNull(dao.metadata()).datasetId)
        }
    }

    internal suspend fun undoRevision(receipt: RevisionReceipt): Boolean = database.withTransaction {
        val previous = receipt.previousHead
        if (previous == null || dao.latestRevision()?.id != receipt.appliedHead ||
            dao.metadata()?.datasetId != receipt.datasetId) {
            return@withTransaction false
        }
        appendRestore(recordedRevisions(), previous, record = null)
        true
    }

    internal suspend fun currencyRequest(): CurrencyRequest = database.withTransaction {
        val ledger = recordedRevisions().replay().records.toState()
        val head = dao.latestRevision()
        CurrencyRequest(dao.metadata()?.datasetId, head?.id, head?.position ?: 0, ledger.fx, ledger.rates.filterValues { it.automatic })
    }

    internal suspend fun applyCurrencyQuotes(request: CurrencyRequest, quotes: Map<String, BigDecimal>): Set<String> =
        database.withTransaction {
            if (dao.metadata()?.datasetId != request.datasetId || dao.revisionIdAt(request.position) != request.head)
                return@withTransaction emptySet()
            val touched = dao.revisionPartsAfter(request.position).recorded().flatMap { revision -> revision.changes.map { it.record } }.toSet()
            if (touched.any { it.kind == RecordKind.FX_SETTINGS }) return@withTransaction emptySet()
            val eligible = request.rates.keys.filterTo(mutableSetOf()) { RecordRef(RecordKind.RATE, it) !in touched }
            if (eligible.isNotEmpty()) update("刷新自动汇率") { current ->
                val changed = quotes.filterKeys { it in eligible }.mapValues { (code, value) ->
                    request.settings.rate(code, value, automatic = true, inverse = true)
                }
                current.copy(rates = current.rates + changed)
            }
            eligible
        }

    suspend fun previewRestore(revisionId: String, record: RecordRef? = null): RestorePreview =
        database.withTransaction {
            val journal = recordedRevisions()
            val result = journal.replay(includeHistory = true)
            val selected = result.history.firstOrNull { it.id == revisionId }
                ?: throw IllegalArgumentException("找不到所选历史版本")
            val revision = if (record != null && selected.changes.any { it.record == record && it.kind == ChangeKind.DELETED }) {
                val beforeDeletion = selected.parents.single()
                result.history.first { it.id == beforeDeletion }
            } else selected
            val current = result.records
            val target = restoreTarget(journal, revision.id, record, current)
            val changes = recordChanges(current, target).diffs(current)
            RestorePreview(revision, record, changes, journal.lastOrNull()?.id, dao.metadata()?.datasetId,
                planCostChanges(current.toState(), target.toState()))
        }

    suspend fun restore(preview: RestorePreview) {
        database.withTransaction {
            checkPreview(preview.expectedHead, preview.expectedDataset)
            appendRestore(recordedRevisions(), preview.revision.id, preview.record)
        }
    }

    private suspend fun appendRestore(journal: List<RecordedRevision>, revisionId: String, record: RecordRef?) {
        val current = journal.replay().records
        val target = restoreTarget(journal, revisionId, record, current)
        appendRevision("恢复历史版本", recordChanges(current, target), revisionId, RevisionAction.RESTORE)
    }

    suspend fun exportBackup(): String = database.withTransaction { encodeCurrentBackup() }

    fun parseBackup(text: String): LedgerBackup = validateBackup(ledgerJson.decodeFromString(text))

    suspend fun previewImport(backup: LedgerBackup): ImportPreview = database.withTransaction {
        val current = recordedRevisions()
        val dataset = dao.metadata()?.datasetId
        val kind = importKind(dataset, current, backup.archive)
        val records = current.replay().records
        ImportPreview(kind, recordChanges(records, backup.records).diffs(records), current.lastOrNull()?.id, dataset, backup)
    }

    suspend fun exportSafetyBackup(preview: ImportPreview): String {
        require(preview.requiresSafetyBackup) { "这份备份可以直接导入" }
        val contents = database.withTransaction {
            checkPreview(preview.expectedHead, preview.expectedDataset)
            encodeCurrentBackup()
        }
        preview.safetyBackupIssued.set(true)
        return contents
    }

    suspend fun applyImport(preview: ImportPreview, safetyBackupSaved: Boolean = false) {
        database.withTransaction {
            checkPreview(preview.expectedHead, preview.expectedDataset)
            val current = recordedRevisions()
            val currentDataset = dao.metadata()?.datasetId
            val backup = preview.backup
            check(importKind(currentDataset, current, backup.archive) == preview.kind)
            when (preview.kind) {
                ImportKind.CURRENT -> Unit
                ImportKind.OLDER -> {
                    val original = current.replay().records
                    appendRevision(
                        "恢复备份中的历史版本",
                        recordChanges(original, backup.records),
                        backup.headId,
                        RevisionAction.RESTORE_BACKUP,
                    )
                }
                ImportKind.NEWER -> {
                    dao.insertRevisions(backup.archive.revisions.drop(current.size).mapIndexed { index, revision ->
                        revision.row(current.size.toLong() + index + 1)
                    })
                }
                ImportKind.FRESH -> replaceLedger(backup, rotateActor = false)
                ImportKind.DIFFERENT -> {
                    check(safetyBackupSaved && preview.safetyBackupIssued.get()) { "请先导出当前账本的安全备份" }
                    replaceLedger(backup, rotateActor = true)
                }
            }
        }
    }

    override fun close() = database.close()

    private suspend fun appendRevision(
        description: String,
        changes: List<RecordedChange>,
        restoredFrom: String? = null,
        action: RevisionAction = RevisionAction.UPDATE,
    ): String {
        val writer = localMetadata().writerId
        val parent = dao.latestRevision()
        val revision = RecordedRevision(
            version = REVISION_FORMAT,
            id = newId(),
            actorId = writer,
            sequence = Math.incrementExact(dao.maxSequence(writer) ?: 0L),
            parents = listOfNotNull(parent?.id),
            occurredAt = clock(),
            description = description,
            restoredFrom = restoredFrom,
            changes = changes,
            action = action,
        )
        dao.insertRevisions(listOf(revision.row(Math.incrementExact(parent?.position ?: 0L))))
        return revision.id
    }

    private suspend fun checkPreview(head: String?, datasetId: String?) {
        if (dao.latestRevision()?.id != head || dao.metadata()?.datasetId != datasetId) throw StalePreviewException()
    }

    private suspend fun encodeCurrentBackup(): String {
        val datasetId = localMetadata().datasetId
        val history = recordedRevisions()
        val archive = BackupArchive(BACKUP_FORMAT, datasetId, clock(), history.lastOrNull()?.id, history)
        validateBackup(archive)
        return ledgerJson.encodeToString(archive)
    }

    private suspend fun recordedRevisions(): List<RecordedRevision> = dao.revisionPartsAfter(0).recorded()

    private suspend fun localMetadata(): LedgerMetadataRow {
        val installed = identity()
        val metadata = dao.metadata()
        if (metadata?.installationId == installed) return metadata
        val created = LedgerMetadataRow(
            datasetId = metadata?.datasetId ?: newId(),
            installationId = installed,
            writerId = if (metadata == null) installed else newId(),
        )
        dao.putMetadata(created)
        return created
    }

    private suspend fun replaceLedger(backup: LedgerBackup, rotateActor: Boolean) {
        val installed = identity()
        val actorUsed = backup.archive.revisions.any { it.actorId == installed }
        dao.deleteRevisions()
        dao.insertRevisions(backup.archive.revisions.mapIndexed { index, revision -> revision.row(index + 1L) })
        dao.putMetadata(
            LedgerMetadataRow(
                datasetId = backup.archive.datasetId,
                installationId = installed,
                writerId = if (rotateActor || actorUsed) newId() else installed,
            ),
        )
    }

    private suspend fun identity(): String = withContext(Dispatchers.IO) {
        installationId().also { check(validUuid(it)) { "设备标识无效" } }
    }

    companion object {
        private val identityLock = Any()

        fun open(context: Context): LedgerStore {
            val app = context.applicationContext
            val database = Room.databaseBuilder(app, LedgerDatabase::class.java, "ledger.db")
                .enableMultiInstanceInvalidation()
                .build()
            return LedgerStore(database, { getInstallationId(app) }, System::currentTimeMillis)
        }

        private fun getInstallationId(context: Context): String = synchronized(identityLock) {
            val file = AtomicFile(File(context.noBackupFilesDir, "subtrace-installation-id"))
            if (file.baseFile.exists()) return@synchronized file.readFully().decodeToString()

            val id = newId()
            val stream = file.startWrite()
            try {
                stream.write(id.encodeToByteArray())
                file.finishWrite(stream)
                id
            } catch (error: Throwable) {
                file.failWrite(stream)
                throw error
            }
        }
    }
}

private fun importKind(
    currentDataset: String?,
    current: List<RecordedRevision>,
    archive: BackupArchive,
): ImportKind {
    val incoming = archive.revisions
    if (current.isEmpty() && currentDataset == null) return ImportKind.FRESH
    validateRevisionIdentities(current, incoming, currentDataset == archive.datasetId)
    if (currentDataset != archive.datasetId) return ImportKind.DIFFERENT

    val commonLength = minOf(current.size, incoming.size)
    if (current.take(commonLength) != incoming.take(commonLength)) return ImportKind.DIFFERENT
    return when {
        current.size < incoming.size -> ImportKind.NEWER
        current.size > incoming.size -> {
            val latest = current.last()
            if (latest.action == RevisionAction.RESTORE_BACKUP && latest.restoredFrom == archive.headId) ImportKind.CURRENT
            else ImportKind.OLDER
        }
        else -> ImportKind.CURRENT
    }
}

private fun validateRevisionIdentities(
    current: List<RecordedRevision>,
    incoming: List<RecordedRevision>,
    sameDataset: Boolean,
) {
    val byId = current.associateBy(RecordedRevision::id)
    val byActorSequence = if (sameDataset) current.associateBy { it.actorId to it.sequence } else emptyMap()
    for (revision in incoming) {
        val known = byId[revision.id]
        require(known == null || known == revision) { "备份中的同一版本标识对应了不同内容" }
        val knownActorSequence = byActorSequence[revision.actorId to revision.sequence]
        require(knownActorSequence == null || knownActorSequence.id == revision.id) {
            "备份中的同一设备版本序号对应了不同版本"
        }
    }
}

private fun restoreTarget(
    journal: List<RecordedRevision>,
    revisionId: String,
    ref: RecordRef?,
    current: Map<RecordRef, JsonObject>,
): Map<RecordRef, JsonObject> {
    val historical = journal.recordsAt(revisionId)
    val result = if (ref == null) historical else restoreRecord(journal, revisionId, ref, current, historical)
    val state = result.toState()
    Billing.validate(state)
    if (ref != null) Billing.validateEdits(current.toState(), state, historical.toState())
    return result
}

private fun restoreRecord(
    journal: List<RecordedRevision>,
    revisionId: String,
    ref: RecordRef,
    current: Map<RecordRef, JsonObject>,
    historical: Map<RecordRef, JsonObject>,
): Map<RecordRef, JsonObject> {
    val result = current.toMutableMap()
    val target = historical[ref]
    if (target == null) result.remove(ref) else result[ref] = target
    if (ref.kind == RecordKind.RATE) return result
    if (ref.kind == RecordKind.FX_SETTINGS) {
        result.keys.removeAll { it.kind == RecordKind.RATE }
        result.putAll(historical.filterKeys { it.kind == RecordKind.RATE })
        return result
    }

    val today = current.toState()
    val earlier = historical.toState()
    val planSeeds = mutableSetOf<String>()
    when (ref.kind) {
        RecordKind.SUBSCRIPTION -> when {
            target == null -> {
                val associated = today.payments.values.filter { it.subscriptionId == ref.id }
                require(associated.none { it.bundleId != null }) { "请先在联合会员中处理这项订阅的分摊付费" }
                for (payment in associated) result.remove(RecordRef(RecordKind.PAYMENT, payment.id))
            }
            ref !in current -> {
                val recovered = coDeletedPayments(journal, revisionId, ref)
                require(recovered.keys.none { it in result }) { "历史付费记录已关联其他订阅" }
                result.putAll(recovered)
            }
            else -> {
                if (today.subscriptions.getValue(ref.id).expiryDay != earlier.subscriptions.getValue(ref.id).expiryDay) {
                    (today.payments.values + earlier.payments.values).filter {
                        it.subscriptionId == ref.id && it.upgrade != null && it.upgrade.sourcePaymentId == null
                    }.mapTo(planSeeds, Payment::id)
                }
            }
        }
        RecordKind.PAYMENT -> {
            val currentPayment = today.payments[ref.id]
            val historicalPayment = earlier.payments[ref.id]
            require(currentPayment?.bundleId == null && historicalPayment?.bundleId == null &&
                today.bundleReceipts.values.none { ref.id in it.memberIds } &&
                earlier.bundleReceipts.values.none { ref.id in it.memberIds }) {
                "请从联合会员历史恢复分摊付费"
            }
            planSeeds += ref.id
        }
        RecordKind.BUNDLE, RecordKind.BUNDLE_RECEIPT -> {
            val group = RecordRef(RecordKind.BUNDLE, ref.id)
            val receipt = RecordRef(RecordKind.BUNDLE_RECEIPT, ref.id)
            if (group !in historical && receipt !in historical) {
                val removal = recordChanges(today.toRecords(), Billing.removeBundle(today, ref.id).toRecords())
                return current.toMutableMap().also { it.applyChanges(removal) }
            }
            for (key in listOf(group, receipt)) {
                result.remove(key)
                historical[key]?.let { result[key] = it }
            }
            val detachedNow = today.bundleReceipts[ref.id]?.memberIds.orEmpty()
            val detachedThen = earlier.bundleReceipts[ref.id]?.memberIds.orEmpty()
            val currentMembers = today.payments.values.filter { it.bundleId == ref.id || it.id in detachedNow }
            val previousMembers = earlier.payments.values.filter { it.bundleId == ref.id || it.id in detachedThen }
            for (payment in currentMembers) {
                result.remove(RecordRef(RecordKind.PAYMENT, payment.id))
            }
            for (payment in previousMembers) {
                val key = RecordRef(RecordKind.PAYMENT, payment.id)
                require(payment.subscriptionId in today.subscriptions) { "请先找回这项分摊对应的订阅" }
                require(key !in result) { "历史分摊付费已关联其他记录" }
                result[key] = historical.getValue(key)
            }
            val currentIds = currentMembers.mapTo(mutableSetOf(), Payment::id)
            val previousIds = previousMembers.mapTo(mutableSetOf(), Payment::id)
            restoreBundleUpgradeLinks(journal, ref.id, result, today, currentIds - previousIds, previousIds - currentIds)
        }
        RecordKind.RATE, RecordKind.FX_SETTINGS -> Unit
    }
    restoreLinkedPlans(ref, planSeeds, result, historical, today, earlier)
    val targetState = result.toState()
    val normalized = Billing.retainReceiptFacts(targetState)
    val normalizedChanges = recordChanges(targetState.toRecords(), normalized.toRecords())
    result.applyChanges(normalizedChanges)
    return result
}

private fun restoreBundleUpgradeLinks(
    journal: List<RecordedRevision>,
    bundleId: String,
    result: MutableMap<RecordRef, JsonObject>,
    current: LedgerState,
    removed: Set<String>,
    recovered: Set<String>,
) {
    if (removed.isEmpty() && recovered.isEmpty()) return
    for (payment in current.payments.values) {
        if (payment.upgrade?.sourcePaymentId in removed) {
            result[RecordRef(RecordKind.PAYMENT, payment.id)] = ledgerJson.encodeToJsonElement(payment.copy(upgrade = null)).jsonObject
        }
    }
    val pending = recovered.toMutableSet()
    for (revision in journal.asReversed()) {
        if (pending.isEmpty()) break
        val changedPurchase = revision.changes.any { it.record.id == bundleId && it.record.kind in
            setOf(RecordKind.BUNDLE, RecordKind.BUNDLE_RECEIPT) }
        val memberRemovals = revision.changes.filter { it.after == null && it.record.kind == RecordKind.PAYMENT && it.record.id in pending }
            .mapTo(mutableSetOf()) { it.record.id }
        if (memberRemovals.isEmpty()) continue
        pending.removeAll(memberRemovals)
        val before = journal.recordsAt(revision.parents.single()).toState()
        if (!changedPurchase && before.payments.values.none { it.id in memberRemovals && it.bundleId == bundleId }) continue
        for (change in revision.changes) {
            if (change.record.kind != RecordKind.PAYMENT || change.after == null) continue
            val row = current.payments[change.record.id] ?: continue
            val link = before.payments[row.id]?.upgrade ?: continue
            if (row.upgrade != null || link.sourcePaymentId !in memberRemovals) continue
            val detached = ledgerJson.decodeFromJsonElement<Payment>(change.after)
            if (detached.upgrade == null) {
                result[change.record] = ledgerJson.encodeToJsonElement(row.copy(upgrade = link)).jsonObject
            }
        }
    }
}

private fun restoreLinkedPlans(
    selected: RecordRef,
    seeds: Set<String>,
    result: MutableMap<RecordRef, JsonObject>,
    historical: Map<RecordRef, JsonObject>,
    today: LedgerState,
    earlier: LedgerState,
) {
    if (seeds.isEmpty()) return
    val all = today.payments.values + earlier.payments.values
    val restoreSources = selected.kind == RecordKind.PAYMENT && selected in historical
    val related = relatedPlanPayments(seeds, all, includeSources = restoreSources)
    if (all.none { it.id in related && it.upgrade != null }) return
    for (id in related) {
        val key = RecordRef(RecordKind.PAYMENT, id)
        val old = earlier.payments[id]
        val current = today.payments[id]
        if (old != null && earlier.isBundleAllocation(old) || current != null && today.isBundleAllocation(current)) {
            // 分摊付款由购买凭证重建，恢复个人记录时沿用现有的联合会员事实。
            require(old == null || key in result) { "请先恢复升级来源所属的联合会员" }
            continue
        }
        if (old == null) {
            result.remove(key)
            continue
        }
        val owner = RecordRef(RecordKind.SUBSCRIPTION, old.subscriptionId)
        val previousSubscription = earlier.subscriptions.getValue(old.subscriptionId)
        val existing = result[owner]?.let { subscriptionRecord(it.toString()) }
        if (existing == null) result[owner] = historical.getValue(owner)
        else if (old.upgrade != null && old.upgrade.sourcePaymentId == null &&
            existing.expiryDay != previousSubscription.expiryDay) {
            val restored = existing.copy(mode = previousSubscription.mode, expiryDay = previousSubscription.expiryDay)
            result[owner] = ledgerJson.encodeToJsonElement(restored).jsonObject
        }
        result[key] = historical.getValue(key)
    }
}

private fun coDeletedPayments(journal: List<RecordedRevision>, sourceId: String, subscription: RecordRef): Map<RecordRef, JsonObject> {
    val sourceIndex = journal.indexOfFirst { it.id == sourceId }
    val deletion = journal.asSequence().drop(sourceIndex + 1).first { revision ->
        revision.changes.any { it.record == subscription && it.after == null }
    }
    val beforeDelete = journal.recordsAt(deletion.parents.single())
    val payments = beforeDelete.toState().payments
    return buildMap {
        for (change in deletion.changes) {
            val payment = payments[change.record.id]
            if (change.after == null && change.record.kind == RecordKind.PAYMENT && payment?.subscriptionId == subscription.id) {
                put(change.record, beforeDelete.getValue(change.record))
            }
        }
    }
}
