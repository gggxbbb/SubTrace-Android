package icu.gxb.subtrace.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.BillingPeriod
import icu.gxb.subtrace.data.eventlog.LedgerCommand
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.data.eventlog.LedgerPreview
import icu.gxb.subtrace.data.eventlog.MergeChoice
import icu.gxb.subtrace.domain.FxSettings
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.MarketQuoteEvidence
import icu.gxb.subtrace.domain.Rate
import java.io.File
import java.math.BigDecimal
import kotlinx.coroutines.flow.Flow

internal data class CurrencyRequest(
    val datasetId: String?,
    val head: String?,
    val position: Long,
    val settings: FxSettings,
    val rates: Map<String, Rate>,
    val settingVersions: Map<String, String> = emptyMap(),
)

internal data class RevisionReceipt(val appliedHead: String, val datasetId: String)

internal data class PreparedScreenChange(val before: CompiledLedger, val preview: LedgerPreview)

/** 应用使用的单一账本入口。 */
class LedgerStore private constructor(private val eventStore: EventLedgerStore) : AutoCloseable {
    val state: Flow<LedgerState> = eventStore.state
    val history: Flow<List<Revision>> = eventStore.history
    val snapshot: Flow<LedgerSnapshot> = eventStore.snapshot
    internal val repositoryStatus get() = eventStore.status

    internal suspend fun awaitState(): LedgerState = eventStore.awaitState()

    internal suspend fun awaitCompiled(): CompiledLedger = eventStore.awaitCompiled()
    internal suspend fun retryLoad() = eventStore.retryLoad()
    internal suspend fun exportRaw(resolver: ContentResolver, uri: Uri) = eventStore.exportRaw(resolver, uri)
    internal suspend fun recoverTail() = eventStore.recoverTail()

    suspend fun snapshotAt(revisionId: String): LedgerState = eventStore.snapshotAt(revisionId)

    internal suspend fun compiledAt(revisionId: String): CompiledLedger = eventStore.compiledAt(revisionId)

    suspend fun update(description: String, transform: (LedgerState) -> LedgerState) {
        eventStore.updateWithReceipt(description, null, transform)
    }

    internal suspend fun updateWithReceipt(description: String, transform: (LedgerState) -> LedgerState): RevisionReceipt? =
        eventStore.updateWithReceipt(description, null, transform)

    internal suspend fun updateWithReceipt(description: String, reviewCredentials: (suspend (Set<String>) -> Boolean)?,
        transform: (LedgerState) -> LedgerState): RevisionReceipt? = eventStore.updateWithReceipt(description, reviewCredentials, transform)

    internal suspend fun prepareScreen(description: String, transform: (LedgerState) -> LedgerState): PreparedScreenChange? =
        eventStore.prepareScreen(description, transform)

    internal suspend fun prepareScreen(description: String, validate: (CompiledLedger) -> Unit, transform: (LedgerState) -> LedgerState): PreparedScreenChange? =
        eventStore.prepareScreen(description, validate, transform)

    internal suspend fun preparePlanPrice(plan: LedgerId, term: BillingPeriod, effectiveDay: Long, original: RecordedAmount, value: Money?): PreparedScreenChange? =
        eventStore.preparePlanPrice(plan, term, effectiveDay, original, value)

    internal suspend fun prepareCommand(description: String, expectedHead: String, command: LedgerCommand): PreparedScreenChange? =
        eventStore.prepareCommand(description, expectedHead, command)

    internal suspend fun commitPrepared(prepared: PreparedScreenChange, reviewCredentials: (suspend (Set<String>) -> Boolean)?): RevisionReceipt =
        eventStore.commitPrepared(prepared, reviewCredentials)

    internal suspend fun commitPrepared(prepared: PreparedScreenChange, warningsConfirmed: Boolean, reviewCredentials: (suspend (Set<String>) -> Boolean)?): RevisionReceipt =
        eventStore.commitPrepared(prepared, reviewCredentials, warningsConfirmed)

    internal suspend fun undoRevision(receipt: RevisionReceipt, reviewCredentials: (suspend (Set<String>) -> Boolean)? = null): Boolean =
        eventStore.undoRevision(receipt, reviewCredentials)

    internal suspend fun currencyRequest(): CurrencyRequest = eventStore.currencyRequest()
    internal suspend fun applyCurrencyQuotes(request: CurrencyRequest, quotes: Map<String, BigDecimal>, evidence: MarketQuoteEvidence? = null): Set<String> = eventStore.applyCurrencyQuotes(request, quotes, evidence)
    internal suspend fun prepareCurrencyQuote(request: CurrencyRequest, code: String, previous: Rate?, next: Rate): PreparedScreenChange? =
        eventStore.prepareCurrencyQuote(request, code, previous, next)

    suspend fun previewRestore(revisionId: String, record: RecordRef? = null): RestorePreview = eventStore.previewRestore(revisionId, record)
    suspend fun restore(preview: RestorePreview, credentialsConfirmed: Boolean = false) = eventStore.restore(preview, credentialsConfirmed)

    internal suspend fun previewRevert(revisionId: String, resolutions: Map<String, UpgradeRevertChoice> = emptyMap()): RevertPreview =
        eventStore.previewRevert(revisionId, resolutions)
    internal suspend fun revert(preview: RevertPreview, credentialsConfirmed: Boolean = false) = eventStore.revert(preview, credentialsConfirmed)

    suspend fun exportBackup(): String = eventStore.exportBackup()
    internal suspend fun exportBackup(resolver: ContentResolver, uri: Uri) = eventStore.exportBackup(resolver, uri)
    internal suspend fun stageBackup(passphrase: String? = null): StagedBackup = eventStore.stageBackup(passphrase)
    internal suspend fun writeBackup(staged: StagedBackup, resolver: ContentResolver, uri: Uri): BackupVersion = eventStore.writeBackup(staged, resolver, uri)
    internal fun discardBackup(staged: StagedBackup) = eventStore.discard(staged)
    internal suspend fun readBackup(resolver: ContentResolver, uri: Uri, passphrase: String? = null): LedgerBackup = eventStore.readBackup(resolver, uri, passphrase)
    fun parseBackup(text: String): LedgerBackup = eventStore.parseBackup(text)
    suspend fun previewImport(backup: LedgerBackup): ImportPreview = eventStore.previewImport(backup)
    internal suspend fun resolveImport(preview: ImportPreview, choices: Map<LedgerId, MergeChoice>): ImportPreview =
        eventStore.previewImport(preview.backup, choices, preview)
    suspend fun exportSafetyBackup(preview: ImportPreview): String = eventStore.exportSafetyBackup(preview)
    internal suspend fun exportSafetyBackup(preview: ImportPreview, resolver: ContentResolver, uri: Uri, passphrase: String? = null) = eventStore.exportSafetyBackup(preview, resolver, uri, passphrase)
    suspend fun applyImport(preview: ImportPreview, safetyBackupSaved: Boolean = false, credentialsConfirmed: Boolean = false) =
        eventStore.applyImport(preview, safetyBackupSaved, credentialsConfirmed)
    internal fun discardImport(preview: ImportPreview) = eventStore.discard(preview)
    internal fun discardBackup(backup: LedgerBackup) = eventStore.discard(backup.eventBackup)

    override fun close() = Unit

    companion object {
        fun open(context: Context): LedgerStore = LedgerStore(EventLedgerStore.open(context))

        internal fun openJournal(directory: File, writer: String): LedgerStore {
            require(directory.isDirectory || directory.mkdirs()) { "无法创建账本目录" }
            return LedgerStore(EventLedgerStore.create(File(directory, "ledger.jsonl"), LedgerId(writer), File(directory, "backups")))
        }
    }
}
