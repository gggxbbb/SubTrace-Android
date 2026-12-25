package icu.gxb.subtrace.data

import android.content.Context
import android.content.ContentResolver
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import icu.gxb.subtrace.data.eventlog.*
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.MarketQuoteEvidence
import icu.gxb.subtrace.domain.Rate
import icu.gxb.subtrace.domain.UpgradeSource
import icu.gxb.subtrace.platform.newId
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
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
import kotlinx.serialization.json.JsonObject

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
    private var historyState: Map<RecordRef, JsonObject>? = null
    private val historyLock = kotlinx.coroutines.sync.Mutex()
    private val updateLock = Mutex()

    fun open() { if (opened.compareAndSet(false, true)) scope.launch { repository.open() } }

    suspend fun retryLoad() = repository.open()

    suspend fun exportRaw(resolver: ContentResolver, uri: Uri) = repository.exportRaw { source ->
        BackupDocuments.write(resolver, uri, source)
    }

    suspend fun recoverTail() = repository.recoverTail(File(scratch, "recovery-${newId()}.jsonl"))

    private suspend fun ready(): RepositoryState.Ready {
        open()
        val result = status.first { it !is RepositoryState.Loading }
        return result as? RepositoryState.Ready ?: throw IOException("账本需要恢复后才能操作")
    }

    suspend fun awaitState(): LedgerState = withContext(Dispatchers.Default) { screen(ready().ledger) }

    suspend fun awaitCompiled(): CompiledLedger = ready().ledger

    private fun today(ledger: CompiledLedger) = LocalDate.now(ledger.timezone)
    private fun screen(ledger: CompiledLedger) = ScreenLedgerProjection(ledger, today(ledger).toEpochDay()).state()
    suspend fun compiledAt(id: String): CompiledLedger {
        ready()
        return repository.snapshotAt(LedgerId(id))
    }
    suspend fun snapshotAt(id: String): LedgerState = screen(compiledAt(id))

    fun currentCompiled(): CompiledLedger? = (status.value as? RepositoryState.Ready)?.ledger

    suspend fun updateWithReceipt(description: String, review: (suspend (Set<String>) -> Boolean)?, transform: (LedgerState) -> LedgerState): RevisionReceipt? =
        updateLock.withLock { updateScreen(ready(), description, review, transform) }

    private suspend fun updateScreen(current: RepositoryState.Ready, description: String,
        review: (suspend (Set<String>) -> Boolean)?, transform: (LedgerState) -> LedgerState): RevisionReceipt? {
        val prepared = prepareScreen(current, description, transform) ?: return null
        return commitScreen(prepared, review)
    }

    suspend fun prepareScreen(description: String, transform: (LedgerState) -> LedgerState): PreparedScreenChange? =
        prepareScreen(ready(), description, transform)

    suspend fun prepareScreen(description: String, validate: (CompiledLedger) -> Unit, transform: (LedgerState) -> LedgerState): PreparedScreenChange? {
        val current = ready()
        validate(current.ledger)
        return prepareScreen(current, description, transform)
    }

    suspend fun preparePlanPrice(plan: LedgerId, term: BillingPeriod, effectiveDay: Long, original: RecordedAmount, value: Money?): PreparedScreenChange? {
        val current = ready()
        val date = today(current.ledger)
        val events = withContext(Dispatchers.Default) {
            ScreenEventPlanner(current.ledger, date, OffsetDateTime.now()).planPriceChange(plan, effectiveDay, term, original, value)
        }
        val preview = repository.preview("登记套餐标准价", date, events, current.ledger.facts.head) ?: return null
        return PreparedScreenChange(current.ledger, preview)
    }

    suspend fun prepareCommand(description: String, expectedHead: String, command: LedgerCommand): PreparedScreenChange? {
        val current = ready()
        require(current.inspection.head == expectedHead) { "账本已更新，请重新预览" }
        val date = today(current.ledger)
        val events = withContext(Dispatchers.Default) { ScreenEventPlanner(current.ledger, date, OffsetDateTime.now()).command(command) }
        val preview = repository.preview(description, date, events, current.ledger.facts.head) ?: return null
        return PreparedScreenChange(current.ledger, preview)
    }

    private suspend fun prepareScreen(current: RepositoryState.Ready, description: String,
        transform: (LedgerState) -> LedgerState): PreparedScreenChange? {
        val date = today(current.ledger)
        val events = withContext(Dispatchers.Default) {
            val before = ScreenLedgerProjection(current.ledger, date.toEpochDay()).state()
            val next = transform(before)
            ScreenEventPlanner(current.ledger, date, OffsetDateTime.now()).plan(next)
        }
        val preview = repository.preview(description, date, events, current.ledger.facts.head) ?: return null
        return PreparedScreenChange(current.ledger, preview)
    }

    suspend fun commitPrepared(prepared: PreparedScreenChange, review: (suspend (Set<String>) -> Boolean)?, warningsConfirmed: Boolean = false): RevisionReceipt =
        updateLock.withLock { commitScreen(prepared, review, warningsConfirmed) }

    private suspend fun commitScreen(prepared: PreparedScreenChange, review: (suspend (Set<String>) -> Boolean)?, warningsConfirmed: Boolean = false): RevisionReceipt {
        val preview = prepared.preview
        if (preview.credentials.isNotEmpty() && !(review ?: error("请确认疑似敏感信息"))(preview.credentials)) throw CancellationException("用户取消保存")
        require(preview.warnings.isEmpty() || warningsConfirmed) { preview.warnings.joinToString("\n") { it.message } }
        val head = repository.commit(preview, credentialsConfirmed = true, warningsConfirmed = warningsConfirmed)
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

    suspend fun applyCurrencyQuotes(request: CurrencyRequest, quotes: Map<String, java.math.BigDecimal>,
        evidence: MarketQuoteEvidence? = null): Set<String> = updateLock.withLock {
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
            state.copy(rates = state.rates + quotes.filterKeys { it in eligible }.mapValues { (code, amount) -> request.settings.rate(code, amount, true, true, evidence) })
        }
        eligible
    }

    suspend fun prepareCurrencyQuote(request: CurrencyRequest, code: String, previous: Rate?, next: Rate): PreparedScreenChange? {
        val current = ready()
        val view = screen(current.ledger)
        val versions = currencySettingVersions(current.ledger)
        require(request.datasetId == current.inspection.header.ledgerId && request.settings == view.fx && view.rates[code] == previous &&
            current.inspection.revisions.any { it.header.id == request.head } &&
            listOf("fx.source", "fx.switch", "fx.rate.${code.lowercase()}", "fx.auto.${code.lowercase()}").all { request.settingVersions[it] == versions[it] }) {
            "汇率设置已经变更，请重新获取报价"
        }
        return prepareScreen(current, "保存 $code 汇率") { it.copy(rates = it.rates + (code to next)) }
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
        val facts = record?.let { LedgerRestoreSelection(current.ledger, historical).select(it) }
        val preview = repository.previewRestore(LedgerId(target.id), today(current.ledger), facts)
        val before = screen(current.ledger)
        val after = preview?.result?.let(::screen) ?: before
        return RestorePreview(target, record, recordDiffs(records(current.ledger, before), records(preview?.result ?: current.ledger, after)), current.inspection.head, current.inspection.header.ledgerId,
            planCostChanges(before, after), preview?.credentials.orEmpty(), preview)
    }

    suspend fun restore(preview: RestorePreview, credentialsConfirmed: Boolean) {
        checkPreview(preview.expectedHead, preview.expectedDataset)
        val prepared = preview.journalPreview ?: return
        repository.commit(prepared, credentialsConfirmed, warningsConfirmed = true)
    }

    suspend fun previewRevert(revisionId: String, resolutions: Map<String, UpgradeRevertChoice>): RevertPreview {
        val current = ready()
        val selected = history().first { it.id == revisionId }
        val before = screen(current.ledger)
        val preview: LedgerPreview?
        try {
            val choices = resolutions.mapKeys { LedgerId(it.key) }.mapValues { (_, choice) -> when (choice) {
                UpgradeRevertChoice.KeepPayment -> ReversalChoice.KeepPayment
                UpgradeRevertChoice.RemovePayment -> ReversalChoice.RemovePayment
                is UpgradeRevertChoice.UseSource -> ReversalChoice.UseSource(LedgerId(requireNotNull(choice.paymentId) { "请选择已有权益" }))
            } }
            preview = repository.previewRevert(LedgerId(revisionId), today(current.ledger), choices)
        } catch (error: IllegalArgumentException) {
            return RevertPreview(revisionId, selected.description, current.inspection.head, current.inspection.header.ledgerId, emptyList(), emptyList(),
                emptyList(), emptyList(), error.message)
        }
        val after = preview?.result?.let(::screen) ?: before
        val dependencies = preview?.revertDependencies.orEmpty().mapNotNull { dependency ->
            before.payments[dependency.target.value]?.let { payment ->
                RevertUpgradeDependency(payment, dependency.sources.map { id ->
                    val timeline = current.ledger.entitlements.getValue(id)
                    UpgradeSource(id.value, current.ledger.plans.getValue(timeline.definition.plan).name,
                        timeline.definition.start, requireNotNull(timeline.plannedEnd))
                })
            }
        }
        return RevertPreview(revisionId, selected.description, current.inspection.head, current.inspection.header.ledgerId,
            recordDiffs(records(current.ledger, before), records(preview?.result ?: current.ledger, after)), preview?.preserved.orEmpty(), dependencies, planCostChanges(before, after), null,
            credentialLocations = preview?.credentials.orEmpty(), journalPreview = preview)
    }

    suspend fun revert(preview: RevertPreview, credentialsConfirmed: Boolean) {
        checkPreview(preview.expectedHead, preview.expectedDataset)
        repository.commit(requireNotNull(preview.journalPreview) { "没有可撤销的事实" }, credentialsConfirmed, warningsConfirmed = true)
    }

    private suspend fun checkPreview(head: String?, ledger: String?) {
        val current = ready()
        if (current.inspection.head != head || current.inspection.header.ledgerId != ledger) throw StalePreviewException()
    }

    private suspend fun exportCurrentBackup(): EventBackup {
        ready()
        return repository.exportBackup(File(scratch, "${newId()}.jsonl"))
    }

    suspend fun exportBackup(): String = withContext(Dispatchers.IO) {
        val backup = exportCurrentBackup()
        try { backup.file.readText() } finally { discard(backup) }
    }

    suspend fun stageBackup(passphrase: String? = null): StagedBackup = withContext(Dispatchers.IO) {
        val backup = exportCurrentBackup()
        var content = backup.file
        try {
            val inspection = backup.inspection
            if (passphrase != null) content = AgeBackupFiles.encrypt(backup.file, passphrase, scratch)
            val staged = StagedBackup(BackupVersion(inspection.header.ledgerId, requireNotNull(inspection.head), inspection.lastCommittedHash,
                BackupDocuments.proof(content), encrypted = passphrase != null), content)
            if (content != backup.file) discard(backup)
            staged
        } catch (error: Exception) {
            if (content != backup.file) content.delete()
            discard(backup)
            throw error
        }
    }

    suspend fun writeBackup(staged: StagedBackup, resolver: ContentResolver, uri: Uri): BackupVersion = withContext(Dispatchers.IO) {
        BackupDocuments.write(resolver, uri, staged.content, staged.version.proof)
        staged.version
    }

    suspend fun exportBackup(resolver: ContentResolver, uri: Uri): BackupVersion {
        val staged = stageBackup()
        return try { writeBackup(staged, resolver, uri) } finally { discard(staged) }
    }

    fun discard(staged: StagedBackup) {
        staged.content.delete()
        File(staged.content.parentFile, ".${staged.content.name}.lock").delete()
    }

    suspend fun readBackup(resolver: ContentResolver, uri: Uri, passphrase: String? = null): LedgerBackup = withContext(Dispatchers.IO) {
        val backup = requireNotNull(resolver.openInputStream(uri)) { "无法读取备份文件" }.buffered().use { input ->
            if (!AgeBackupFiles.isEncrypted(input)) {
                require(passphrase == null) { "备份文件已发生变化，请重新选择" }
                repository.readBackup(input, scratch)
            }
            else {
                val decrypted = AgeBackupFiles.decrypt(input, passphrase, scratch)
                try { LedgerBackupFiles.inspect(decrypted) }
                catch (error: Exception) {
                    decrypted.delete()
                    File(scratch, ".${decrypted.name}.lock").delete()
                    throw error
                }
            }
        }
        LedgerBackup(backup)
    }

    fun parseBackup(text: String): LedgerBackup {
        val backup = LedgerBackupFiles.stage(text.byteInputStream(), scratch)
        return LedgerBackup(backup)
    }

    suspend fun previewImport(backup: LedgerBackup, choices: Map<LedgerId, MergeChoice> = emptyMap(), previous: ImportPreview? = null): ImportPreview {
        val base = ready()
        if (previous != null && (base.inspection.head != previous.expectedHead || base.inspection.header.ledgerId != previous.expectedDataset)) throw StalePreviewException()
        val preview = repository.previewImport(backup.eventBackup, today(base.ledger), choices)
        val kind = when (preview.kind) {
            LedgerImportKind.FRESH -> ImportKind.FRESH
            LedgerImportKind.CURRENT -> ImportKind.CURRENT
            LedgerImportKind.OLDER -> ImportKind.OLDER
            LedgerImportKind.FORWARD -> ImportKind.NEWER
            LedgerImportKind.DIVERGED -> ImportKind.MERGE
            LedgerImportKind.DIFFERENT -> ImportKind.DIFFERENT
        }
        val expected = if (preview.conflicts.isNotEmpty()) base.ledger else preview.prepared?.result ?: preview.backup.compiled
        return ImportPreview(kind, recordDiffs(records(base.ledger), records(expected)), base.inspection.head, base.inspection.header.ledgerId,
            backup, preview)
    }

    suspend fun exportSafetyBackup(preview: ImportPreview): String {
        checkPreview(preview.expectedHead, preview.expectedDataset)
        val validated = repository.safetyBackup(preview.journalPreview, File(scratch, "safety-${newId()}.jsonl"))
        preview.journalPreview = validated
        return requireNotNull(validated.safetyBackup).file.readText()
    }

    suspend fun exportSafetyBackup(preview: ImportPreview, resolver: ContentResolver, uri: Uri, passphrase: String? = null) = withContext(Dispatchers.IO) {
        checkPreview(preview.expectedHead, preview.expectedDataset)
        val validated = repository.safetyBackup(preview.journalPreview, File(scratch, "safety-${newId()}.jsonl"))
        val backup = requireNotNull(validated.safetyBackup)
        var content = backup.file
        try {
            if (passphrase != null) content = AgeBackupFiles.encrypt(backup.file, passphrase, scratch)
            BackupDocuments.write(resolver, uri, content)
        } catch (error: Exception) {
            discard(backup)
            throw error
        } finally {
            if (content != backup.file) content.delete()
        }
        preview.journalPreview.safetyBackup?.let(::discard)
        preview.journalPreview = validated
    }

    fun discard(backup: EventBackup) = LedgerBackupFiles.discard(backup)

    fun discard(preview: ImportPreview) {
        discard(preview.backup.eventBackup)
        preview.journalPreview.safetyBackup?.let(::discard)
    }

    suspend fun applyImport(preview: ImportPreview, safetySaved: Boolean, credentialsConfirmed: Boolean) {
        checkPreview(preview.expectedHead, preview.expectedDataset)
        require(!preview.requiresSafetyBackup || safetySaved) { "请先保存安全备份" }
        repository.applyImport(preview.journalPreview, credentialsConfirmed, warningsConfirmed = true)
    }

    private suspend fun history(): List<Revision> = historyLock.withLock {
        val current = ready()
        if (historyHead == current.inspection.head) return@withLock historyRecords
        val newest = current.inspection.revisions.last().header
        val now = records(current.ledger)
        val prior = historyState
        if (prior != null && newest.parents.singleOrNull() == historyHead && current.inspection.revisions.size == historyRecords.size + 1) {
            historyRecords = listOf(revision(newest, prior, now)) + historyRecords
        } else {
            historyRecords = repository.historyRevisions { inspection, revisions ->
                val states = mutableMapOf<String, Pair<CompiledLedger, PersistentMap<RecordRef, JsonObject>>>()
                val remaining = inspection.revisions.flatMap { it.header.replayDependencies() }.groupingBy { it }.eachCount().toMutableMap()
                val result = mutableListOf<Revision>()
                for (entry in revisions) {
                    val parent = entry.header.parents.firstOrNull()?.let(states::getValue)
                    val secondary = entry.header.parents.getOrNull(1)?.let(states::getValue)
                    val historical = entry.header.source?.takeIf { entry.header.action == JournalAction.RESTORE }?.let(states::getValue)
                    val applied = if (parent == null) LedgerCompiledRevision(LedgerCompiler.compile(FactCompiler.apply(CompiledFacts(current.ledger.facts.ledgerId), entry)))
                        else LedgerCompiler.applyWithDelta(parent.first, entry, secondary?.first, historical?.first)
                    val previous = parent?.second ?: persistentMapOf(applied.ledger.initialPresentationRecord())
                    val additions = applied.added?.let { added ->
                        // 独立订阅的增量只含本次新增的事实，账本设置沿用上一个版本。
                        buildMap {
                            putSubscriptionRecords(screen(added))
                            putAll(added.priceHistoryRecords())
                            putAll(added.serviceFactRecords())
                        }
                    }
                    val projected = if (additions == null) records(applied.ledger).toPersistentMap() else previous.putAll(additions)
                    val changes = if (additions == null) recordDiffs(previous, projected) else recordDiffs(emptyMap(), additions)
                    result.add(revision(entry.header, changes))
                    if (remaining.getOrDefault(entry.header.id, 0) > 0) states[entry.header.id] = applied.ledger to projected
                    for (id in entry.header.replayDependencies()) {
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

    private fun revision(header: RevisionHeader, before: Map<RecordRef, JsonObject>, after: Map<RecordRef, JsonObject>) = revision(header, recordDiffs(before, after))

    private fun revision(header: RevisionHeader, changes: List<RecordDiff>) = Revision(header.id, header.description,
        OffsetDateTime.parse(header.recordedAt).toInstant().toEpochMilli(), header.writerId, header.sequence, header.parents, header.source,
        changes, when (header.action) {
            JournalAction.UPDATE -> RevisionAction.UPDATE
            JournalAction.MERGE -> RevisionAction.MERGE
            JournalAction.RESTORE -> RevisionAction.RESTORE
            JournalAction.REVERT -> RevisionAction.REVERT
        })

    private fun records(ledger: CompiledLedger, visible: LedgerState = screen(ledger)): Map<RecordRef, JsonObject> =
        visible.toRecords() + ledger.priceHistoryRecords() + ledger.serviceFactRecords()

    companion object {
        private val instances = mutableMapOf<String, EventLedgerStore>()

        fun create(file: File, writer: LedgerId, scratch: File, writing: (Boolean) -> Unit = {}): EventLedgerStore =
            EventLedgerStore(LedgerRepository(file, writer, newJournal = ::initializeAndroidJournal, syncDirectory = { directory ->
                val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
                try { Os.fsync(descriptor) } finally { Os.close(descriptor) }
            }, writing = writing), scratch).also { it.open() }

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
                create(file, writer, File(app.cacheDir, "ledger-backups").apply { mkdirs() }) { started ->
                    icu.gxb.subtrace.platform.ReminderDevice.ledgerWriting(app, started)
                }
            }
        }
    }
}
