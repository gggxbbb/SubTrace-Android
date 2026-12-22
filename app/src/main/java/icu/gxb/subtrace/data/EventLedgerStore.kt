package icu.gxb.subtrace.data

import android.content.Context
import android.content.ContentResolver
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import icu.gxb.subtrace.data.eventlog.*
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.platform.newId
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** 应用的事件账本入口。原有界面通过编译所得视图操作同一个仓库。 */
internal class EventLedgerStore private constructor(private val repository: LedgerRepository, private val scratch: File) {
    private val opened = AtomicBoolean()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val status = repository.state
    val state = status.filterIsInstance<RepositoryState.Ready>().map { screen(it.ledger) }.flowOn(Dispatchers.Default)
    val history = status.filterIsInstance<RepositoryState.Ready>().map { history() }.flowOn(Dispatchers.Default)
    val snapshot = status.filterIsInstance<RepositoryState.Ready>().map { LedgerSnapshot(screen(it.ledger), history()) }.flowOn(Dispatchers.Default)
    private var historyHead: String? = null
    private var historyRecords: List<Revision> = emptyList()
    private var historyState: LedgerState? = null
    private val historyLock = kotlinx.coroutines.sync.Mutex()
    private val updateLock = Mutex()

    fun open() { if (opened.compareAndSet(false, true)) scope.launch { repository.open() } }

    suspend fun retryLoad() = repository.open()

    suspend fun exportRaw(resolver: ContentResolver, uri: Uri) = repository.exportRaw { source ->
        writeVerifiedDocument(resolver, uri, source)
    }

    suspend fun recoverTail() = repository.recoverTail(File(scratch, "recovery-${newId()}.jsonl"))

    private suspend fun ready(): RepositoryState.Ready {
        open()
        val result = status.first { it !is RepositoryState.Loading }
        return result as? RepositoryState.Ready ?: throw IOException("账本需要恢复后才能操作")
    }

    suspend fun awaitState(): LedgerState = withContext(Dispatchers.Default) { screen(ready().ledger) }

    private fun today(ledger: CompiledLedger) = LocalDate.now(ledger.timezone)
    private fun screen(ledger: CompiledLedger) = ScreenLedgerProjection(ledger, today(ledger).toEpochDay()).state()
    suspend fun snapshotAt(id: String): LedgerState = screen(repository.snapshotAt(LedgerId(id)))

    fun currentCompiled(): CompiledLedger? = (status.value as? RepositoryState.Ready)?.ledger

    suspend fun updateWithReceipt(description: String, review: (suspend (Set<String>) -> Boolean)?, transform: (LedgerState) -> LedgerState): RevisionReceipt? =
        updateLock.withLock { updateScreen(ready(), description, review, transform) }

    private suspend fun updateScreen(current: RepositoryState.Ready, description: String,
        review: (suspend (Set<String>) -> Boolean)?, transform: (LedgerState) -> LedgerState): RevisionReceipt? {
        val events = withContext(Dispatchers.Default) {
            val before = screen(current.ledger)
            val next = transform(before)
            ScreenEventPlanner(current.ledger, today(current.ledger), OffsetDateTime.now()).plan(next)
        }
        val preview = repository.preview(description, today(current.ledger), events, current.ledger.facts.head) ?: return null
        if (preview.credentials.isNotEmpty() && !(review ?: error("请确认疑似敏感信息"))(preview.credentials)) throw CancellationException("用户取消保存")
        require(preview.warnings.isEmpty()) { preview.warnings.joinToString("\n") { it.message } }
        val head = repository.commit(preview, credentialsConfirmed = true)
        return RevisionReceipt(head.value, preview.ledgerId.value)
    }

    suspend fun undoRevision(receipt: RevisionReceipt, review: (suspend (Set<String>) -> Boolean)?): Boolean {
        val current = ready()
        if (current.inspection.head != receipt.appliedHead || current.inspection.header.ledgerId != receipt.datasetId) return false
        val preview = repository.previewRevert(LedgerId(receipt.appliedHead), today(current.ledger)) ?: return false
        if (preview.credentials.isNotEmpty() && !(review ?: error("请确认疑似敏感信息"))(preview.credentials)) throw CancellationException("用户取消撤销")
        repository.commit(preview, credentialsConfirmed = true, warningsConfirmed = true)
        return true
    }

    suspend fun currencyRequest(): CurrencyRequest {
        val current = ready()
        val view = screen(current.ledger)
        return CurrencyRequest(current.inspection.header.ledgerId, current.inspection.head, current.inspection.revisions.size.toLong(), view.fx,
            view.rates.filterValues { it.automatic }, currencySettingVersions(current.ledger))
    }

    suspend fun applyCurrencyQuotes(request: CurrencyRequest, quotes: Map<String, java.math.BigDecimal>): Set<String> = updateLock.withLock {
        val current = ready()
        val view = screen(current.ledger)
        val versions = currencySettingVersions(current.ledger)
        if (request.datasetId != current.inspection.header.ledgerId || request.settings != view.fx ||
            request.settingVersions["fx.source"] != versions["fx.source"] || request.settingVersions["fx.switch"] != versions["fx.switch"] ||
            current.inspection.revisions.none { it.header.id == request.head }) return@withLock emptySet()
        val eligible = request.rates.filter { (code, rate) ->
            view.rates[code] == rate && listOf("fx.rate.${code.lowercase()}", "fx.auto.${code.lowercase()}").all { key ->
                request.settingVersions[key] == versions[key]
            }
        }.keys
        if (eligible.isNotEmpty()) updateScreen(current, "刷新自动汇率", null) { state ->
            state.copy(rates = state.rates + quotes.filterKeys { it in eligible }.mapValues { (code, amount) -> request.settings.rate(code, amount, true, true) })
        }
        eligible
    }

    private fun currencySettingVersions(ledger: CompiledLedger): Map<String, String> = buildMap {
        for (fact in ledger.facts.activeFacts) when (val payload = fact.payload) {
            is SettingSet -> if (payload.key.startsWith("fx.")) put(payload.key, fact.version.value)
            is LedgerEventPayload.FxSwitch -> put("fx.switch", fact.version.value)
            else -> Unit
        }
    }

    suspend fun previewRestore(revisionId: String, record: RecordRef?): RestorePreview {
        val current = ready()
        val selected = history().first { it.id == revisionId }
        val target = if (record != null && selected.changes.any { it.record == record && it.kind == ChangeKind.DELETED })
            history().first { it.id == selected.parents.first() } else selected
        val historical = repository.snapshotAt(LedgerId(target.id))
        val facts = record?.let { relevantFacts(it, current.ledger, historical) }
        val preview = repository.previewRestore(LedgerId(target.id), today(current.ledger), facts)
        val before = screen(current.ledger)
        val after = preview?.result?.let(::screen) ?: before
        return RestorePreview(target, record, difference(before, after), current.inspection.head, current.inspection.header.ledgerId,
            planCostChanges(before, after), preview?.credentials.orEmpty(), preview)
    }

    suspend fun restore(preview: RestorePreview, credentialsConfirmed: Boolean) {
        val prepared = preview.journalPreview ?: return
        repository.commit(prepared, credentialsConfirmed, warningsConfirmed = true)
    }

    suspend fun previewRevert(revisionId: String, resolutions: Map<String, UpgradeRevertChoice>): RevertPreview {
        val current = ready()
        val selected = history().first { it.id == revisionId }
        val before = screen(current.ledger)
        val preview: LedgerPreview?
        try {
            preview = repository.previewRevert(LedgerId(revisionId), today(current.ledger))
        } catch (error: IllegalArgumentException) {
            return RevertPreview(revisionId, selected.description, current.inspection.head, current.inspection.header.ledgerId, emptyList(), emptyList(),
                emptyList(), emptyList(), error.message, emptyList())
        }
        val after = preview?.result?.let(::screen) ?: before
        return RevertPreview(revisionId, selected.description, current.inspection.head, current.inspection.header.ledgerId,
            difference(before, after), emptyList(), emptyList(), planCostChanges(before, after), null, emptyList(),
            credentialLocations = preview?.credentials.orEmpty(), journalPreview = preview)
    }

    suspend fun revert(preview: RevertPreview, credentialsConfirmed: Boolean) {
        repository.commit(requireNotNull(preview.journalPreview) { "没有可撤销的事实" }, credentialsConfirmed, warningsConfirmed = true)
    }

    suspend fun exportBackup(): String = repository.exportBackup(File(scratch, "${newId()}.jsonl")).file.readText()

    suspend fun exportBackup(resolver: ContentResolver, uri: Uri) = withContext(Dispatchers.IO) {
        val backup = repository.exportBackup(File(scratch, "${newId()}.jsonl"))
        try { writeVerifiedDocument(resolver, uri, backup.file) } finally { discard(backup) }
    }

    suspend fun readBackup(resolver: ContentResolver, uri: Uri): LedgerBackup = withContext(Dispatchers.IO) {
        val backup = requireNotNull(resolver.openInputStream(uri)) { "无法读取备份文件" }.use {
            repository.readBackup(it, scratch)
        }
        LedgerBackup(null, screen(backup.compiled).toRecords(), backup)
    }

    fun parseBackup(text: String): LedgerBackup {
        val backup = LedgerBackupFiles.stage(text.byteInputStream(), scratch)
        return LedgerBackup(null, screen(backup.compiled).toRecords(), backup)
    }

    suspend fun previewImport(backup: LedgerBackup, choices: Map<LedgerId, MergeChoice> = emptyMap(), previous: ImportPreview? = null): ImportPreview {
        val base = ready()
        if (previous != null && (base.inspection.head != previous.expectedHead || base.inspection.header.ledgerId != previous.expectedDataset)) throw StalePreviewException()
        val preview = repository.previewImport(requireNotNull(backup.eventBackup) { "请选择新版 JSONL 备份" }, today(base.ledger), choices)
        val kind = when (preview.kind) {
            LedgerImportKind.FRESH -> ImportKind.FRESH
            LedgerImportKind.CURRENT -> ImportKind.CURRENT
            LedgerImportKind.OLDER -> ImportKind.OLDER
            LedgerImportKind.FORWARD -> ImportKind.NEWER
            LedgerImportKind.DIVERGED -> ImportKind.MERGE
            LedgerImportKind.DIFFERENT -> ImportKind.DIFFERENT
        }
        val expected = if (preview.conflicts.isNotEmpty()) base.ledger else preview.prepared?.result ?: preview.backup.compiled
        return ImportPreview(kind, difference(screen(base.ledger), screen(expected)), base.inspection.head, base.inspection.header.ledgerId,
            backup, preview)
    }

    suspend fun exportSafetyBackup(preview: ImportPreview): String {
        val validated = repository.safetyBackup(requireNotNull(preview.journalPreview), File(scratch, "safety-${newId()}.jsonl"))
        preview.journalPreview = validated
        preview.safetyBackupIssued.set(true)
        return requireNotNull(validated.safetyBackup).file.readText()
    }

    suspend fun exportSafetyBackup(preview: ImportPreview, resolver: ContentResolver, uri: Uri) = withContext(Dispatchers.IO) {
        val validated = repository.safetyBackup(requireNotNull(preview.journalPreview), File(scratch, "safety-${newId()}.jsonl"))
        val backup = requireNotNull(validated.safetyBackup)
        try {
            writeVerifiedDocument(resolver, uri, backup.file)
        } catch (error: Exception) {
            discard(backup)
            throw error
        }
        preview.journalPreview?.safetyBackup?.let(::discard)
        preview.journalPreview = validated
        preview.safetyBackupIssued.set(true)
    }

    private fun writeVerifiedDocument(resolver: ContentResolver, uri: Uri, source: File) {
        val size = source.length()
        val expected = source.inputStream().use { digest(it, size) }
        val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("无法打开所选文件")
        output.use { sink -> source.inputStream().use { it.copyTo(sink) } }
        val actual = resolver.openInputStream(uri)?.use { digest(it, size) } ?: throw IOException("无法读回所选文件")
        require(expected.contentEquals(actual)) { "备份文件读回校验失败" }
    }

    private fun digest(input: InputStream, expectedSize: Long): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var size = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            size += count
            require(size <= expectedSize) { "备份文件长度校验失败" }
            digest.update(buffer, 0, count)
        }
        require(size == expectedSize) { "备份文件长度校验失败" }
        return digest.digest()
    }

    fun discard(backup: EventBackup) = LedgerBackupFiles.discard(backup)

    fun discard(preview: ImportPreview) {
        preview.backup.eventBackup?.let(::discard)
        preview.journalPreview?.safetyBackup?.let(::discard)
    }

    suspend fun applyImport(preview: ImportPreview, safetySaved: Boolean, credentialsConfirmed: Boolean) {
        require(!preview.requiresSafetyBackup || safetySaved) { "请先保存安全备份" }
        repository.applyImport(requireNotNull(preview.journalPreview), credentialsConfirmed, warningsConfirmed = true)
    }

    private suspend fun history(): List<Revision> = historyLock.withLock {
        val current = ready()
        if (historyHead == current.inspection.head) return@withLock historyRecords
        val newest = current.inspection.revisions.last().header
        val now = screen(current.ledger)
        val prior = historyState
        if (prior != null && newest.parents.singleOrNull() == historyHead && current.inspection.revisions.size == historyRecords.size + 1) {
            historyRecords = listOf(revision(newest, prior, now)) + historyRecords
        } else {
            historyRecords = repository.historyRevisions { inspection, revisions ->
                val states = mutableMapOf<String, Pair<CompiledFacts, LedgerState>>()
                val remaining = inspection.revisions.flatMap { it.header.parents }.groupingBy { it }.eachCount().toMutableMap()
                val result = mutableListOf<Revision>()
                for (entry in revisions) {
                    val parent = entry.header.parents.firstOrNull()?.let(states::getValue)
                    val secondary = entry.header.parents.getOrNull(1)?.let(states::getValue)
                    val facts = FactCompiler.apply(parent?.first ?: CompiledFacts(current.ledger.facts.ledgerId), entry, secondary?.first)
                    val compiled = LedgerCompiler.compile(facts)
                    val projected = screen(compiled)
                    result.add(revision(entry.header, parent?.second ?: LedgerState(), projected))
                    if (remaining.getOrDefault(entry.header.id, 0) > 0) states[entry.header.id] = facts to projected
                    for (id in entry.header.parents) {
                        val count = remaining.getValue(id) - 1
                        if (count == 0) { remaining.remove(id); states.remove(id) } else remaining[id] = count
                    }
                }
                result.asReversed()
            }
        }
        historyHead = current.inspection.head
        historyState = now
        historyRecords
    }

    private fun revision(header: RevisionHeader, before: LedgerState, after: LedgerState) = Revision(header.id, header.description,
        OffsetDateTime.parse(header.recordedAt).toInstant().toEpochMilli(), header.writerId, header.sequence, header.parents, header.source,
        difference(before, after), when (header.action) {
            JournalAction.UPDATE, JournalAction.MERGE -> RevisionAction.UPDATE
            JournalAction.RESTORE -> RevisionAction.RESTORE
            JournalAction.REVERT -> RevisionAction.REVERT
        })

    private fun difference(before: LedgerState, after: LedgerState): List<RecordDiff> {
        val previous = before.toRecords()
        return recordChanges(previous, after.toRecords()).diffs(previous)
    }

    private fun relevantFacts(record: RecordRef, current: CompiledLedger, historical: CompiledLedger): Set<LedgerId> = buildSet {
        for (ledger in listOf(current, historical)) {
            when (record.kind) {
                RecordKind.SUBSCRIPTION -> {
                    val id = LedgerId(record.id)
                    for (fact in ledger.facts.facts.values) if (when (val payload = fact.payload) {
                            is SubscriptionCreate -> payload.subscription == id
                            is SubscriptionEdit -> payload.subscription == id
                            is SubscriptionArchive -> payload.subscription == id
                            is SubscriptionUnarchive -> payload.subscription == id
                            is SubscriptionRemove -> payload.subscription == id
                            is TemplateSelect -> payload.subscription == id
                            is FieldValue -> payload.subscription == id
                            is IconSelect -> payload.subscription == id
                            else -> false
                        }) add(fact.id)
                }
                RecordKind.PAYMENT -> {
                    val id = LedgerId(record.id)
                    add(id)
                    for (fact in ledger.facts.facts.values) if (when (val payload = fact.payload) {
                            is LedgerEventPayload.AllocationAssign -> if (payload.destination.reference == id) { add(payload.cash); true } else false
                            is LedgerEventPayload.CashRefund -> payload.entitlement == id
                            is LedgerEventPayload.EntitlementChange -> payload.target == id || id in payload.sources
                            else -> false
                        }) add(fact.id)
                }
                RecordKind.CATEGORY -> for (fact in ledger.facts.facts.values) if (when (val payload = fact.payload) {
                        is CategoryCreate -> payload.category.value == record.id
                        is CategoryRename -> payload.category.value == record.id
                        is CategoryRemove -> payload.category.value == record.id
                        else -> false
                    }) add(fact.id)
                RecordKind.FIELD_TEMPLATE -> for (fact in ledger.facts.facts.values) if (when (val payload = fact.payload) {
                        is TemplateDefine -> payload.template.id == record.id
                        is TemplateEdit -> payload.template.id == record.id
                        else -> false
                    }) add(fact.id)
                else -> Unit
            }
        }
    }

    companion object {
        private val instances = mutableMapOf<String, EventLedgerStore>()

        fun create(file: File, writer: LedgerId, scratch: File): EventLedgerStore =
            EventLedgerStore(LedgerRepository(file, writer, newJournal = ::initializeAndroidJournal, syncDirectory = { directory ->
                val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
                try { Os.fsync(descriptor) } finally { Os.close(descriptor) }
            }), scratch).also { it.open() }

        fun open(context: Context): EventLedgerStore = synchronized(instances) {
            val app = context.applicationContext
            val file = File(app.noBackupFilesDir, "ledger.jsonl")
            instances.getOrPut(file.canonicalPath) {
                val identity = AtomicFile(File(app.noBackupFilesDir, "event-ledger-writer"))
                val writer = if (identity.baseFile.exists()) LedgerId(identity.readFully().decodeToString()) else LedgerId(newId()).also { id ->
                    val output = identity.startWrite()
                    try { output.write(id.value.encodeToByteArray()); identity.finishWrite(output) }
                    catch (error: Exception) { identity.failWrite(output); throw error }
                }
                create(file, writer, File(app.cacheDir, "ledger-backups").apply { mkdirs() })
            }
        }
    }
}
