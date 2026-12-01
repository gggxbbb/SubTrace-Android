package com.gggxbbb.subtrace.data

import android.content.Context
import android.util.AtomicFile
import androidx.room.Room
import androidx.room.withTransaction
import com.gggxbbb.subtrace.domain.Billing
import com.gggxbbb.subtrace.domain.LedgerState
import com.gggxbbb.subtrace.domain.PaymentSource
import com.gggxbbb.subtrace.domain.newId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.File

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

    val state: Flow<LedgerState> = dao.observeRecords()
        .map { it.toRecords().toState() }
        .flowOn(Dispatchers.Default)

    val history: Flow<List<Revision>> = dao.observeRevisions()
        .map { it.map(LedgerRevisionRow::recorded).history() }
        .flowOn(Dispatchers.Default)

    val snapshot: Flow<LedgerSnapshot> = database.invalidationTracker
        .createFlow("ledger_records", "ledger_revisions")
        .map {
            database.withTransaction {
                LedgerSnapshot(dao.records().toRecords().toState(), recordedRevisions().history())
            }
        }

    suspend fun update(description: String, transform: (LedgerState) -> LedgerState) {
        require(description.isNotBlank()) { "版本说明不能为空" }
        database.withTransaction {
            val current = dao.records().toRecords()
            val next = transform(current.toState())
            Billing.validate(next)
            val changes = recordChanges(current, next.toRecords())
            if (changes.isNotEmpty()) appendRevision(description, changes)
        }
    }

    suspend fun previewRestore(revisionId: String, record: RecordRef? = null): RestorePreview =
        database.withTransaction {
            val journal = recordedRevisions()
            val revision = journal.history().firstOrNull { it.id == revisionId }
                ?: throw IllegalArgumentException("找不到所选历史版本")
            val current = dao.records().toRecords()
            val target = restoreTarget(journal, revisionId, record, current)
            val changes = recordChanges(current, target).diffs(current)
            RestorePreview(revision, record, changes, journal.lastOrNull()?.id, dao.metadata()?.datasetId)
        }

    suspend fun restore(preview: RestorePreview) {
        database.withTransaction {
            checkPreview(preview.expectedHead, preview.expectedDataset)
            val current = dao.records().toRecords()
            val target = restoreTarget(recordedRevisions(), preview.revision.id, preview.record, current)
            appendRevision(
                "恢复历史版本",
                recordChanges(current, target),
                preview.revision.id,
                RevisionAction.RESTORE,
            )
        }
    }

    suspend fun exportBackup(): String = database.withTransaction { encodeCurrentBackup() }

    fun parseBackup(text: String): LedgerBackup = validateBackup(ledgerJson.decodeFromString(text))

    suspend fun previewImport(backup: LedgerBackup): ImportPreview = database.withTransaction {
        val current = recordedRevisions()
        val dataset = dao.metadata()?.datasetId
        val incoming = backup.archive.revisions
        val kind = importKind(dataset, current, backup.archive)
        val records = dao.records().toRecords()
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
                    val original = dao.records().toRecords()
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
                    setProjection(backup.records)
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
    ) {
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
        val updated = buildMap {
            for (change in changes) {
                val after = change.after
                if (after != null) put(change.record, after)
            }
        }
        for (change in changes.filter { it.after == null }) {
            dao.deleteRecord(change.record.kind.name, change.record.id)
        }
        dao.putRecords(updated.rows())
        dao.insertRevisions(listOf(revision.row(Math.incrementExact(parent?.position ?: 0L))))
    }

    private suspend fun checkPreview(head: String?, datasetId: String?) {
        if (dao.latestRevision()?.id != head || dao.metadata()?.datasetId != datasetId) throw StalePreviewException()
    }

    private suspend fun encodeCurrentBackup(): String {
        val datasetId = localMetadata().datasetId
        val history = recordedRevisions()
        val archive = BackupArchive(BACKUP_FORMAT, datasetId, clock(), history.lastOrNull()?.id, history)
        return ledgerJson.encodeToString(archive)
    }

    private suspend fun recordedRevisions(): List<RecordedRevision> = dao.revisions().map(LedgerRevisionRow::recorded)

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
        setProjection(backup.records)
    }

    private suspend fun setProjection(records: Map<RecordRef, JsonObject>) {
        dao.deleteRecords()
        dao.putRecords(records.rows())
    }

    private suspend fun identity(): String = withContext(Dispatchers.IO) {
        installationId().also { check(validUuid(it)) { "设备标识无效" } }
    }

    companion object {
        private val identityLock = Any()

        fun open(context: Context): LedgerStore {
            val app = context.applicationContext
            val database = Room.databaseBuilder(app, LedgerDatabase::class.java, "subtrace-ledger.db")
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
    if (current.isEmpty()) return ImportKind.FRESH
    val incoming = archive.revisions
    validateRevisionIdentities(current, incoming, currentDataset == archive.datasetId)
    if (currentDataset != archive.datasetId) return ImportKind.DIFFERENT

    val commonLength = minOf(current.size, incoming.size)
    if (current.take(commonLength) != incoming.take(commonLength)) return ImportKind.DIFFERENT
    return when {
        current.size < incoming.size -> ImportKind.NEWER
        current.size > incoming.size -> ImportKind.OLDER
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
    val result = if (ref == null) historical else restoreRecord(journal, ref, current, historical)
    Billing.validate(result.toState())
    return result
}

private fun restoreRecord(
    journal: List<RecordedRevision>,
    ref: RecordRef,
    current: Map<RecordRef, JsonObject>,
    historical: Map<RecordRef, JsonObject>,
): Map<RecordRef, JsonObject> {
    val result = current.toMutableMap()
    val target = historical[ref]
    if (target == null) result.remove(ref) else result[ref] = target
    if (ref.kind == RecordKind.RATE) return result

    val today = current.toState()
    val earlier = historical.toState()
    val reanchor = mutableSetOf<String>()
    when (ref.kind) {
        RecordKind.SUBSCRIPTION -> when {
            target == null -> {
                val associated = today.payments.values.filter { it.subscriptionId == ref.id }
                require(associated.none { it.bundleId != null }) { "请先在联合会员中处理这项订阅的分摊付费" }
                for (payment in associated) result.remove(RecordRef(RecordKind.PAYMENT, payment.id))
            }
            else -> {
                if (ref in current) {
                    if (today.payments.values.any { it.subscriptionId == ref.id }) reanchor += ref.id
                } else {
                    val recovered = coDeletedPayments(journal, ref)
                    require(recovered.keys.none { it in result }) { "历史付费记录已关联其他订阅" }
                    result.putAll(recovered)
                    if (recovered.isNotEmpty()) reanchor += ref.id
                }
            }
        }
        RecordKind.PAYMENT -> {
            val currentPayment = today.payments[ref.id]
            val historicalPayment = earlier.payments[ref.id]
            require(currentPayment?.bundleId == null && historicalPayment?.bundleId == null) {
                "请从联合会员历史恢复分摊付费"
            }
            reanchor.addAll(listOfNotNull(currentPayment?.subscriptionId, historicalPayment?.subscriptionId))
        }
        RecordKind.BUNDLE -> {
            if (target == null) return Billing.removeBundle(today, ref.id).toRecords()
            for (payment in today.payments.values.filter { it.bundleId == ref.id }) {
                result.remove(RecordRef(RecordKind.PAYMENT, payment.id))
                reanchor += payment.subscriptionId
            }
            for (payment in earlier.payments.values.filter { it.bundleId == ref.id }) {
                val key = RecordRef(RecordKind.PAYMENT, payment.id)
                val existing = today.payments[payment.id]
                require(key !in result || existing?.let {
                    it.bundleId == null && it.source == PaymentSource.BUNDLE && it.subscriptionId == payment.subscriptionId
                } == true) { "历史分摊付费已关联其他记录" }
                result[key] = historical.getValue(key)
                reanchor += payment.subscriptionId
            }
        }
        RecordKind.RATE -> Unit
    }
    if (reanchor.isEmpty()) return result
    val targetState = result.toState()
    val subscriptions = targetState.subscriptions.mapValues { (id, subscription) ->
        if (id in reanchor) Billing.withPaymentAnchor(subscription, targetState.payments.values) else subscription
    }
    return targetState.copy(subscriptions = subscriptions).toRecords()
}

private fun coDeletedPayments(journal: List<RecordedRevision>, subscription: RecordRef): Map<RecordRef, JsonObject> {
    val deletionIndex = journal.indexOfLast { revision ->
        revision.changes.any { it.record == subscription && it.after == null }
    }
    check(deletionIndex > 0) { "找不到订阅的删除版本" }
    val previewId = journal[deletionIndex - 1].id
    val beforeDelete = journal.recordsAt(previewId)
    val payments = beforeDelete.toState().payments
    return buildMap {
        for (change in journal[deletionIndex].changes) {
            val payment = payments[change.record.id]
            if (change.after == null && change.record.kind == RecordKind.PAYMENT && payment?.subscriptionId == subscription.id) {
                put(change.record, beforeDelete.getValue(change.record))
            }
        }
    }
}
