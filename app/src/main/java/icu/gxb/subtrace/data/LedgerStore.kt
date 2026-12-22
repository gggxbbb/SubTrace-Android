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
import icu.gxb.subtrace.domain.availableFieldTemplates
import icu.gxb.subtrace.domain.containsSuspectedCredential
import icu.gxb.subtrace.domain.isBundleAllocation
import icu.gxb.subtrace.domain.plain
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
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
    val settingVersions: Map<String, String> = emptyMap(),
)

internal data class RevisionReceipt(val appliedHead: String, val datasetId: String)

private data class PreparedUpdate(
    val head: String?,
    val datasetId: String?,
    val changes: List<RecordedChange>,
    val credentialLocations: Set<String>,
)

class LedgerStore private constructor(
    private val roomDatabase: LedgerDatabase?,
    private val installationId: () -> String,
    private val clock: () -> Long,
    private val eventStore: EventLedgerStore? = null,
) : AutoCloseable {
    internal constructor(
        database: LedgerDatabase,
        actorId: String,
        clock: () -> Long = System::currentTimeMillis,
    ) : this(database, { actorId }, clock)

    private val database: LedgerDatabase get() = requireNotNull(roomDatabase)
    private val dao get() = database.ledgerDao()
    private val objects get() = SnapshotObjects(database.openHelper.writableDatabase)

    val state: Flow<LedgerState> = eventStore?.state ?: dao.observeHead().distinctUntilChanged().map {
        database.withTransaction { currentRecords().toState() }
    }.flowOn(Dispatchers.Default)

    val history: Flow<List<Revision>> = eventStore?.history ?: observeHistory { it }
    val snapshot: Flow<LedgerSnapshot> = eventStore?.snapshot ?: observeHistory { LedgerSnapshot(currentRecords().toState(), it) }
    internal val repositoryStatus get() = eventStore?.status
    internal suspend fun awaitState(): LedgerState = requireNotNull(eventStore).awaitState()
    internal suspend fun retryLoad() = requireNotNull(eventStore).retryLoad()
    internal suspend fun exportRaw(resolver: android.content.ContentResolver, uri: android.net.Uri) = requireNotNull(eventStore).exportRaw(resolver, uri)
    internal suspend fun recoverTail() = requireNotNull(eventStore).recoverTail()

    private fun <T> observeHistory(read: suspend (List<Revision>) -> T): Flow<T> = flow {
        var previous: RevisionHead? = null
        var history = emptyList<Revision>()
        dao.observeHead().distinctUntilChanged().collect {
            val value = database.withTransaction {
                val head = dao.latestRevision()
                val prior = previous
                if (prior != null && dao.revisionIdAt(prior.position) == prior.id) {
                    history = objects.history(commitsAfter(prior.position)) + history
                } else {
                    history = objects.history(commitsAfter(0))
                }
                previous = head
                read(history)
            }
            emit(value)
        }
    }.flowOn(Dispatchers.Default)

    suspend fun snapshotAt(revisionId: String): LedgerState = eventStore?.snapshotAt(revisionId) ?: database.withTransaction {
        recordsAt(revisionId).toState()
    }

    private suspend fun commitAt(revisionId: String): SnapshotCommit =
        objects.commitAt(requireNotNull(dao.positionOf(revisionId)) { "找不到所选历史版本" })

    private suspend fun recordsAt(revisionId: String?): Map<RecordRef, JsonObject> =
        revisionId?.let { objects.records(commitAt(it).root) }.orEmpty()

    private suspend fun currentRecords(): Map<RecordRef, JsonObject> =
        dao.latestRevision()?.let { objects.records(objects.commitAt(it.position).root) }.orEmpty()

    suspend fun update(description: String, transform: (LedgerState) -> LedgerState) {
        updateWithReceipt(description, transform)
    }

    internal suspend fun updateWithReceipt(description: String, transform: (LedgerState) -> LedgerState): RevisionReceipt? =
        updateWithReceipt(description, null, transform)

    internal suspend fun updateWithReceipt(
        description: String,
        reviewCredentials: (suspend (Set<String>) -> Boolean)?,
        transform: (LedgerState) -> LedgerState,
    ): RevisionReceipt? {
        if (eventStore != null) return eventStore.updateWithReceipt(description, reviewCredentials, transform)
        require(description.isNotBlank()) { "版本说明不能为空" }
        var receipt: RevisionReceipt? = null
        val prepared = database.withTransaction {
            val before = currentRecords().toState()
            val next = Billing.retainReceiptFacts(transform(before))
            Billing.validate(next)
            Billing.validateEdits(before, next)
            val oldRecords = before.toRecords()
            val changes = recordChanges(oldRecords, next.toRecords())
            if (changes.isEmpty()) return@withTransaction null
            val locations = credentialLocations(changes, oldRecords, next.availableFieldTemplates())
            if (locations.isEmpty()) {
                receipt = commitUpdate(description, changes)
                return@withTransaction null
            }
            PreparedUpdate(dao.latestRevision()?.id, dao.metadata()?.datasetId, changes, locations)
        } ?: return receipt
        val review = requireNotNull(reviewCredentials) { "发现疑似敏感信息，请通过编辑界面再次确认" }
        if (!review(prepared.credentialLocations)) throw CancellationException("用户返回修改疑似敏感信息")
        return database.withTransaction {
            checkPreview(prepared.head, prepared.datasetId)
            commitUpdate(description, prepared.changes)
        }
    }

    private suspend fun commitUpdate(description: String, changes: List<RecordedChange>): RevisionReceipt {
        val applied = appendRevision(description, changes)
        return RevisionReceipt(applied, checkNotNull(dao.metadata()).datasetId)
    }

    internal suspend fun undoRevision(receipt: RevisionReceipt, reviewCredentials: (suspend (Set<String>) -> Boolean)? = null): Boolean {
        if (eventStore != null) return eventStore.undoRevision(receipt, reviewCredentials)
        val preview = database.withTransaction {
            if (dao.latestRevision()?.id != receipt.appliedHead || dao.metadata()?.datasetId != receipt.datasetId) null
            else previewRevert(receipt.appliedHead).takeIf(RevertPreview::canApply)
        } ?: return false
        if (preview.credentialLocations.isNotEmpty()) {
            val review = requireNotNull(reviewCredentials) { "请再次确认历史记录中的疑似敏感信息" }
            if (!review(preview.credentialLocations)) throw CancellationException("用户取消恢复疑似敏感信息")
        }
        return try {
            revert(preview, credentialsConfirmed = true)
            true
        } catch (_: StalePreviewException) {
            false
        }
    }

    internal suspend fun currencyRequest(): CurrencyRequest = eventStore?.currencyRequest() ?: database.withTransaction {
        val ledger = currentRecords().toState()
        val head = dao.latestRevision()
        CurrencyRequest(dao.metadata()?.datasetId, head?.id, head?.position ?: 0, ledger.fx, ledger.rates.filterValues { it.automatic })
    }

    internal suspend fun applyCurrencyQuotes(request: CurrencyRequest, quotes: Map<String, BigDecimal>): Set<String> =
        eventStore?.applyCurrencyQuotes(request, quotes) ?: database.withTransaction {
            if (dao.metadata()?.datasetId != request.datasetId || dao.revisionIdAt(request.position) != request.head)
                return@withTransaction emptySet()
            val touched = commitsAfter(request.position).flatMap { revision -> revision.changes.map { it.record } }.toSet()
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
        eventStore?.previewRestore(revisionId, record) ?: database.withTransaction {
            val selected = objects.history(listOf(commitAt(revisionId))).single()
            val revision = if (record != null && selected.changes.any { it.record == record && it.kind == ChangeKind.DELETED }) {
                val beforeDeletion = selected.parents.single()
                objects.history(listOf(commitAt(beforeDeletion))).single()
            } else selected
            val current = currentRecords()
            val historical = recordsAt(revision.id)
            val target = restoreTarget(revision.id, record, current, historical, ::recordsAt, ::recordedRevisions)
            val writes = recordChanges(current, target)
            val targetState = target.toState()
            val locations = credentialLocations(writes, current, targetState.availableFieldTemplates()) +
                if (record != null) credentialLocations(writes, current, historical.toState().availableFieldTemplates()) else emptySet()
            RestorePreview(revision, record, writes.diffs(current), dao.latestRevision()?.id, dao.metadata()?.datasetId,
                planCostChanges(current.toState(), targetState), locations)
        }

    suspend fun restore(preview: RestorePreview, credentialsConfirmed: Boolean = false) {
        if (eventStore != null) return eventStore.restore(preview, credentialsConfirmed)
        require(preview.credentialLocations.isEmpty() || credentialsConfirmed) { "请再次确认历史记录中的疑似敏感信息" }
        database.withTransaction {
            checkPreview(preview.expectedHead, preview.expectedDataset)
            val current = currentRecords()
            val revisionId = preview.revision.id
            val target = restoreTarget(revisionId, preview.record, current, recordsAt(revisionId), ::recordsAt, ::recordedRevisions)
            appendRevision("恢复历史版本", recordChanges(current, target), revisionId, RevisionAction.RESTORE)
        }
    }

    internal suspend fun previewRevert(
        revisionId: String,
        resolutions: Map<String, UpgradeRevertChoice> = emptyMap(),
    ): RevertPreview = eventStore?.previewRevert(revisionId, resolutions) ?: database.withTransaction {
        val position = requireNotNull(dao.positionOf(revisionId)) { "找不到所选历史版本" }
        val commit = objects.commitAt(position)
        val head = checkNotNull(dao.latestRevision())
        val after = objects.records(commit.root)
        val current = if (head.id == revisionId) after else currentRecords()
        val affected = commit.changes.mapTo(mutableSetOf(), SnapshotChange::record)
        val later = commitsAfter(position).mapNotNull { next ->
            val relevant = next.changes.filter { it.record in affected || it.record.kind == RecordKind.CATEGORY }
            if (relevant.isEmpty()) null else next.copy(changes = relevant)
        }
        previewLedgerRevert(commit.metadata, recordsAt(commit.metadata.parents.singleOrNull()), after,
            current, objects.journal(later), resolutions, head.id, dao.metadata()?.datasetId)
    }

    internal suspend fun revert(preview: RevertPreview, credentialsConfirmed: Boolean = false) = eventStore?.revert(preview, credentialsConfirmed) ?: database.withTransaction {
        checkPreview(preview.expectedHead, preview.expectedDataset)
        require(preview.canApply) { preview.blockedReason ?: "这次操作已无可撤销的更改" }
        require(preview.credentialLocations.isEmpty() || credentialsConfirmed) { "请再次确认历史记录中的疑似敏感信息" }
        appendRevision("撤销：${preview.description}", preview.writes, preview.revisionId, RevisionAction.REVERT)
        Unit
    }

    suspend fun exportBackup(): String = eventStore?.exportBackup() ?: database.withTransaction { encodeCurrentBackup() }

    internal suspend fun exportBackup(resolver: android.content.ContentResolver, uri: android.net.Uri) =
        requireNotNull(eventStore).exportBackup(resolver, uri)

    internal suspend fun readBackup(resolver: android.content.ContentResolver, uri: android.net.Uri): LedgerBackup =
        requireNotNull(eventStore).readBackup(resolver, uri)

    internal suspend fun exportSafetyBackup(preview: ImportPreview, resolver: android.content.ContentResolver, uri: android.net.Uri) =
        requireNotNull(eventStore).exportSafetyBackup(preview, resolver, uri)

    internal fun discardImport(preview: ImportPreview) = requireNotNull(eventStore).discard(preview)

    internal fun discardBackup(backup: LedgerBackup) { backup.eventBackup?.let { requireNotNull(eventStore).discard(it) } }

    internal suspend fun resolveImport(preview: ImportPreview, choices: Map<icu.gxb.subtrace.data.eventlog.LedgerId, icu.gxb.subtrace.data.eventlog.MergeChoice>): ImportPreview =
        requireNotNull(eventStore).previewImport(preview.backup, choices, preview)

    fun parseBackup(text: String): LedgerBackup = eventStore?.parseBackup(text) ?: validateBackup(ledgerJson.decodeFromString(text))

    suspend fun previewImport(backup: LedgerBackup): ImportPreview = eventStore?.previewImport(backup) ?: database.withTransaction {
        val current = recordedRevisions()
        val dataset = dao.metadata()?.datasetId
        val kind = importKind(dataset, current, backup.archive)
        val records = currentRecords()
        ImportPreview(kind, recordChanges(records, backup.records).diffs(records), current.lastOrNull()?.id, dataset, backup)
    }

    suspend fun exportSafetyBackup(preview: ImportPreview): String {
        if (eventStore != null) return eventStore.exportSafetyBackup(preview)
        require(preview.requiresSafetyBackup) { "这份备份可以直接导入" }
        val contents = database.withTransaction {
            checkPreview(preview.expectedHead, preview.expectedDataset)
            encodeCurrentBackup()
        }
        preview.safetyBackupIssued.set(true)
        return contents
    }

    suspend fun applyImport(preview: ImportPreview, safetyBackupSaved: Boolean = false, credentialsConfirmed: Boolean = false) {
        if (eventStore != null) return eventStore.applyImport(preview, safetyBackupSaved, credentialsConfirmed)
        require(preview.credentialLocations.isEmpty() || credentialsConfirmed) { "请再次确认备份中的疑似敏感信息" }
        database.withTransaction {
            checkPreview(preview.expectedHead, preview.expectedDataset)
            val current = recordedRevisions()
            val currentDataset = dao.metadata()?.datasetId
            val backup = preview.backup
            check(importKind(currentDataset, current, backup.archive) == preview.kind)
            when (preview.kind) {
                ImportKind.CURRENT -> Unit
                ImportKind.OLDER -> {
                    val original = currentRecords()
                    appendRevision(
                        "恢复备份中的历史版本",
                        recordChanges(original, backup.records),
                        backup.headId,
                        RevisionAction.RESTORE_BACKUP,
                    )
                }
                ImportKind.NEWER -> {
                    insertCommits(backup.archive.revisions.drop(current.size), dao.latestRevision())
                    dao.setHead(requireNotNull(backup.headId))
                }
                ImportKind.MERGE -> error("合并需要事件账本")
                ImportKind.FRESH -> replaceLedger(backup, rotateActor = false)
                ImportKind.DIFFERENT -> {
                    check(safetyBackupSaved && preview.safetyBackupIssued.get()) { "请先导出当前账本的安全备份" }
                    replaceLedger(backup, rotateActor = true)
                }
            }
        }
    }

    override fun close() { roomDatabase?.close() }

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
            description = if (containsSuspectedCredential(description)) "更新账本" else description,
            restoredFrom = restoredFrom,
            changes = changes,
            action = action,
        )
        insertCommits(listOf(revision), parent)
        dao.setHead(revision.id)
        return revision.id
    }

    private suspend fun insertCommits(revisions: List<RecordedRevision>, previous: RevisionHead?) {
        var position = previous?.position ?: 0L
        var parent = previous?.let { objects.commitAt(it.position) }
        for (revision in revisions) {
            val commit = objects.write(revision, parent)
            position = Math.incrementExact(position)
            dao.insertRevisions(listOf(LedgerRevisionRow(revision.id, position, revision.actorId, revision.sequence,
                ledgerJson.encodeToString(commit))))
            parent = commit
        }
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

    private suspend fun commitsAfter(position: Long): List<SnapshotCommit> =
        dao.revisionPartsAfter(position).groupBy(RevisionPart::position).values.map { parts ->
            val bytes = java.io.ByteArrayOutputStream(parts.sumOf { it.bytes.size })
            for (part in parts) bytes.write(part.bytes)
            ledgerJson.decodeFromString(bytes.toByteArray().decodeToString())
        }

    private suspend fun revisionsAfter(position: Long): List<RecordedRevision> = objects.journal(commitsAfter(position))

    private suspend fun recordedRevisions(): List<RecordedRevision> = revisionsAfter(0)

    private suspend fun localMetadata(): LedgerMetadataRow {
        val installed = identity()
        val metadata = dao.metadata()
        if (metadata?.installationId == installed) return metadata
        val created = LedgerMetadataRow(
            datasetId = metadata?.datasetId ?: newId(),
            installationId = installed,
            writerId = if (metadata == null) installed else newId(),
            headId = metadata?.headId,
        )
        dao.putMetadata(created)
        return created
    }

    private suspend fun replaceLedger(backup: LedgerBackup, rotateActor: Boolean) {
        val installed = identity()
        val actorUsed = backup.archive.revisions.any { it.actorId == installed }
        dao.deleteRevisions()
        database.openHelper.writableDatabase.execSQL("DELETE FROM ledger_snapshot_objects")
        insertCommits(backup.archive.revisions, null)
        dao.putMetadata(
            LedgerMetadataRow(
                datasetId = backup.archive.datasetId,
                installationId = installed,
                writerId = if (rotateActor || actorUsed) newId() else installed,
                headId = backup.headId,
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
            return LedgerStore(null, { getInstallationId(app) }, System::currentTimeMillis, EventLedgerStore.open(app))
        }

        internal fun openJournal(directory: File, writer: String): LedgerStore {
            require(directory.isDirectory || directory.mkdirs()) { "无法创建账本目录" }
            val events = EventLedgerStore.create(File(directory, "ledger.jsonl"), icu.gxb.subtrace.data.eventlog.LedgerId(writer), File(directory, "backups"))
            return LedgerStore(null, { writer }, System::currentTimeMillis, events)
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

private suspend fun restoreTarget(
    revisionId: String,
    ref: RecordRef?,
    current: Map<RecordRef, JsonObject>,
    historical: Map<RecordRef, JsonObject>,
    recordsAt: suspend (String) -> Map<RecordRef, JsonObject>,
    journal: suspend () -> List<RecordedRevision>,
): Map<RecordRef, JsonObject> {
    val result = if (ref == null) historical else {
        val baseline = current.withCategoryIdentities()
        val restored = restoreRecord(journal, recordsAt, revisionId, ref, baseline, historical)
        if (baseline == current) restored else {
            // 旧版本的分类源自订阅名称。单项恢复只写入有业务变化的记录及其引用的分类。
            val changes = recordChanges(baseline, restored)
            current.toMutableMap().apply {
                applyChanges(changes)
                for (change in changes) {
                    if (change.record.kind != RecordKind.SUBSCRIPTION || change.after == null) continue
                    val id = subscriptionRecord(change.after.toString()).categoryId ?: continue
                    val category = RecordRef(RecordKind.CATEGORY, id)
                    putIfAbsent(category, restored.getValue(category))
                }
            }
        }
    }
    val state = result.toState()
    Billing.validate(state)
    if (ref != null) Billing.validateEdits(current.toState(), state, historical.toState())
    return result
}

private suspend fun restoreRecord(
    journal: suspend () -> List<RecordedRevision>,
    recordsAt: suspend (String) -> Map<RecordRef, JsonObject>,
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
                val recovered = coDeletedPayments(journal(), recordsAt, revisionId, ref)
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
            restoreBundleUpgradeLinks(journal, recordsAt, ref.id, result, today, currentIds - previousIds, previousIds - currentIds)
        }
        RecordKind.RATE, RecordKind.FX_SETTINGS, RecordKind.CATEGORY, RecordKind.FIELD_TEMPLATE -> Unit
    }
    restoreLinkedPlans(ref, planSeeds, result, historical, today, earlier)
    if (ref.kind == RecordKind.SUBSCRIPTION || ref.kind == RecordKind.CATEGORY) restoreCategoryRecords(ref, result, historical)
    result.keepReferencedFieldTemplates(if (ref.kind == RecordKind.FIELD_TEMPLATE) current else current + historical)
    val targetState = result.toState()
    val normalized = Billing.retainReceiptFacts(targetState)
    val normalizedChanges = recordChanges(targetState.toRecords(), normalized.toRecords())
    result.applyChanges(normalizedChanges)
    return result
}

private suspend fun restoreBundleUpgradeLinks(
    journal: suspend () -> List<RecordedRevision>,
    recordsAt: suspend (String) -> Map<RecordRef, JsonObject>,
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
    if (pending.isEmpty()) return
    for (revision in journal().asReversed()) {
        if (pending.isEmpty()) break
        val changedPurchase = revision.changes.any { it.record.id == bundleId && it.record.kind in
            setOf(RecordKind.BUNDLE, RecordKind.BUNDLE_RECEIPT) }
        val memberRemovals = revision.changes.filter { it.after == null && it.record.kind == RecordKind.PAYMENT && it.record.id in pending }
            .mapTo(mutableSetOf()) { it.record.id }
        if (memberRemovals.isEmpty()) continue
        pending.removeAll(memberRemovals)
        val before = recordsAt(revision.parents.single()).toState()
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
        if (existing == null) {
            result[owner] = historical.getValue(owner)
            restoreCategoryRecords(owner, result, historical)
        } else if (old.upgrade != null && old.upgrade.sourcePaymentId == null &&
            existing.expiryDay != previousSubscription.expiryDay) {
            val restored = existing.copy(mode = previousSubscription.mode, expiryDay = previousSubscription.expiryDay)
            result[owner] = ledgerJson.encodeToJsonElement(restored).jsonObject
        }
        result[key] = historical.getValue(key)
    }
}

private suspend fun coDeletedPayments(journal: List<RecordedRevision>, recordsAt: suspend (String) -> Map<RecordRef, JsonObject>,
                                      sourceId: String, subscription: RecordRef): Map<RecordRef, JsonObject> {
    val sourceIndex = journal.indexOfFirst { it.id == sourceId }
    val deletion = journal.asSequence().drop(sourceIndex + 1).first { revision ->
        revision.changes.any { it.record == subscription && it.after == null }
    }
    val beforeDelete = recordsAt(deletion.parents.single())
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
