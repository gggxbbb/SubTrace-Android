package icu.gxb.subtrace.platform

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import icu.gxb.subtrace.data.AgeBackupFiles
import icu.gxb.subtrace.data.BackupDocuments
import icu.gxb.subtrace.data.BackupVerificationException
import icu.gxb.subtrace.data.BackupVersion
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.data.StagedBackup
import icu.gxb.subtrace.data.eventlog.RepositoryState
import icu.gxb.subtrace.data.eventlog.backupPolicy
import icu.gxb.subtrace.domain.BackupPolicy
import java.io.FileNotFoundException
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class BackupDirectory(val uri: String, val name: String, val ledgerId: String)

@Serializable
internal data class BackupReceipt(val version: BackupVersion, val uri: String, val tree: String?, val savedAt: Long, val credentialId: String? = null)

@Serializable
internal enum class BackupFailure(val message: String) {
    DIRECTORY("备份目录未授权或授权已失效"),
    LEDGER("账本尚未加载或需要恢复"),
    WRITE("无法写入备份，请检查目录可用空间和权限"),
    VERIFY("备份读回校验失败"),
    CREDENTIAL("请为当前账本重新设置自动备份口令"),
    RETENTION("备份已保存，部分旧备份未能清理"),
}

@Serializable
internal data class BackupDeviceState(
    val directory: BackupDirectory? = null,
    val lastSuccess: BackupReceipt? = null,
    val managed: List<BackupReceipt> = emptyList(),
    val lastAttemptAt: Long? = null,
    val failure: BackupFailure? = null,
    val passphrase: ProtectedBackupPassphrase? = null,
)

internal sealed interface BackupRun {
    data class Saved(val receipt: BackupReceipt, val cleanupFailed: Boolean) : BackupRun
    data object Unchanged : BackupRun
    data object Disabled : BackupRun
    data class Failed(val failure: BackupFailure) : BackupRun
}

/** 设备授权和写入结果只保存在本机，备份频率与数量来自账本设置。 */
internal object AutomaticBackups {
    const val WORK = "ledger-automatic-backup"
    private const val PREFS = "ledger-backup-device"
    private const val STATE = "state"
    private const val MIME = "application/x-ndjson"
    private const val GRANTS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val lock = Mutex()
    private var device: MutableStateFlow<BackupDeviceState>? = null

    @Synchronized
    fun state(context: Context): StateFlow<BackupDeviceState> = flow(context.applicationContext)

    @Synchronized
    private fun flow(context: Context): MutableStateFlow<BackupDeviceState> {
        device?.let { return it }
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(STATE, null)
        return MutableStateFlow(stored?.let { Json.decodeFromString<BackupDeviceState>(it) } ?: BackupDeviceState()).also { device = it }
    }

    private fun save(context: Context, value: BackupDeviceState) {
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(STATE, Json.encodeToString(value)).commit()) { "无法保存本机备份状态" }
        flow(context).value = value
    }

    fun hasPermission(context: Context, directory: BackupDirectory?, ledgerId: String): Boolean {
        if (directory == null || directory.ledgerId != ledgerId) return false
        val uri = Uri.parse(directory.uri)
        return context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission }
    }

    suspend fun setPassphrase(context: Context, ledgerId: String, passphrase: String) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        lock.withLock {
            val previous = flow(app).value
            val protected = try { BackupPassphrases.protect(ledgerId, passphrase) }
            catch (error: GeneralSecurityException) { throw IOException("无法在本机安全保存备份口令", error) }
            catch (error: ProviderException) { throw IOException("无法在本机安全保存备份口令", error) }
            try { save(app, previous.copy(passphrase = protected, failure = null)) }
            catch (error: Exception) { forgetKey(protected); throw error }
            previous.passphrase?.let(::forgetKey)
        }
    }

    suspend fun forgetPassphrase(context: Context) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        lock.withLock {
            val current = flow(app).value
            if (current.passphrase != null) {
                save(app, current.copy(passphrase = null))
                forgetKey(current.passphrase)
            }
        }
    }

    suspend fun selectDirectory(context: Context, uri: Uri, ledgerId: String) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        lock.withLock {
            require(DocumentsContract.isTreeUri(uri)) { "请选择备份目录" }
            val resolver = app.contentResolver
            val previous = flow(app).value
            val alreadyGranted = resolver.persistedUriPermissions.any { it.uri == uri }
            var saved = false
            try {
                resolver.takePersistableUriPermission(uri, GRANTS)
                val root = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
                val name = resolver.query(root, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                } ?: throw IOException("无法读取所选目录")
                val directory = BackupDirectory(uri.toString(), name, ledgerId)
                require(hasPermission(app, directory, ledgerId)) { "目录没有持久读写权限" }
                save(app, previous.copy(directory = directory, failure = null))
                saved = true
                previous.directory?.takeUnless { it.uri == directory.uri }?.let { release(app, it) }
            } finally {
                if (!saved && !alreadyGranted) release(app, BackupDirectory(uri.toString(), "", ledgerId))
            }
        }
    }

    suspend fun revokeDirectory(context: Context) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        lock.withLock {
            val previous = flow(app).value
            previous.directory?.let { release(app, it) }
            save(app, previous.copy(directory = null, failure = null, passphrase = null))
            previous.passphrase?.let(::forgetKey)
            WorkManager.getInstance(app).cancelUniqueWork(WORK)
        }
    }

    private fun forgetKey(protected: ProtectedBackupPassphrase) {
        try { BackupPassphrases.forget(protected) }
        catch (error: GeneralSecurityException) { throw IOException("无法移除本机备份口令密钥", error) }
        catch (error: ProviderException) { throw IOException("无法移除本机备份口令密钥", error) }
    }

    private fun release(context: Context, directory: BackupDirectory) {
        val uri = Uri.parse(directory.uri)
        val grant = context.contentResolver.persistedUriPermissions.firstOrNull { it.uri == uri } ?: return
        val flags = (if (grant.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
            (if (grant.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        if (flags != 0) context.contentResolver.releasePersistableUriPermission(uri, flags)
    }

    fun schedule(context: Context, policy: BackupPolicy, ledgerId: String) {
        val manager = WorkManager.getInstance(context.applicationContext)
        val device = state(context).value
        if (!policy.enabled || !hasPermission(context, device.directory, ledgerId) ||
            (policy.encrypted && device.passphrase?.ledgerId != ledgerId)) {
            manager.cancelUniqueWork(WORK)
            return
        }
        val request = PeriodicWorkRequestBuilder<AutomaticBackupWorker>(policy.intervalDays.toLong(), TimeUnit.DAYS).build()
        manager.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    suspend fun recordManualBackup(context: Context, version: BackupVersion, uri: Uri) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        lock.withLock {
            val now = System.currentTimeMillis()
            val receipt = BackupReceipt(version, uri.toString(), null, now)
            save(app, flow(app).value.copy(lastSuccess = receipt, lastAttemptAt = now, failure = null))
        }
    }

    suspend fun recordManualFailure(context: Context, failure: BackupFailure) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        lock.withLock { fail(app, failure, System.currentTimeMillis()) }
    }

    suspend fun run(context: Context, store: LedgerStore, immediate: Boolean = false): BackupRun = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        lock.withLock {
            val at = System.currentTimeMillis()
            val state = flow(app).value
            val compiled = try { store.awaitCompiled() } catch (_: IOException) {
                return@withLock fail(app, BackupFailure.LEDGER, at)
            }
            val policy = backupPolicy(compiled.settings)
            if (!policy.enabled && !immediate) return@withLock BackupRun.Disabled
            val directory = state.directory
            if (directory == null || !hasPermission(app, directory, compiled.facts.ledgerId.value)) return@withLock fail(app, BackupFailure.DIRECTORY, at)
            val credential = if (policy.encrypted) state.passphrase?.takeIf { it.ledgerId == directory.ledgerId }
                ?: return@withLock fail(app, BackupFailure.CREDENTIAL, at) else null
            val passphrase = if (credential == null) null else try { BackupPassphrases.reveal(credential, directory.ledgerId) }
            catch (_: GeneralSecurityException) { return@withLock fail(app, BackupFailure.CREDENTIAL, at) }
            catch (_: IOException) { return@withLock fail(app, BackupFailure.CREDENTIAL, at) }
            catch (_: IllegalStateException) { return@withLock fail(app, BackupFailure.CREDENTIAL, at) }
            catch (_: IllegalArgumentException) { return@withLock fail(app, BackupFailure.CREDENTIAL, at) }
            catch (_: ProviderException) { return@withLock fail(app, BackupFailure.CREDENTIAL, at) }
            val matching = state.managed.filter { it.tree == directory.uri && it.version.ledgerId == compiled.facts.ledgerId.value &&
                it.version.head == compiled.facts.head?.value && it.version.encrypted == policy.encrypted &&
                it.credentialId == credential?.id }.maxByOrNull { it.savedAt }
            try {
                if (matching != null && isReadable(app, matching)) {
                    val last = state.lastSuccess?.takeIf { it.version.ledgerId == matching.version.ledgerId &&
                        it.version.head == matching.version.head && it.savedAt >= matching.savedAt } ?: matching
                    save(app, state.copy(lastSuccess = last, lastAttemptAt = at, failure = null))
                    return@withLock BackupRun.Unchanged
                }
                currentCoroutineContext().ensureActive()
                val staged = try { store.stageBackup(passphrase) }
                catch (_: IOException) { return@withLock fail(app, BackupFailure.LEDGER, at) }
                catch (_: IllegalArgumentException) { return@withLock fail(app, BackupFailure.LEDGER, at) }
                catch (_: IllegalStateException) { return@withLock fail(app, BackupFailure.LEDGER, at) }
                try {
                    if (staged.version.ledgerId != directory.ledgerId) return@withLock fail(app, BackupFailure.DIRECTORY, at)
                    currentCoroutineContext().ensureActive()
                    val receipt = writeDirectory(app, store, directory, staged, credential?.id)
                    val previous = flow(app).value
                    val verified = previous.copy(lastSuccess = receipt, managed = previous.managed + receipt, lastAttemptAt = at, failure = null)
                    save(app, verified)
                    val current = (store.repositoryStatus.value as? RepositoryState.Ready)?.ledger
                    if (current == null || current.facts.ledgerId.value != receipt.version.ledgerId) return@withLock BackupRun.Saved(receipt, false)
                    val retained = retain(app, verified, receipt, backupPolicy(current.settings).retention)
                    save(app, retained)
                    BackupRun.Saved(receipt, retained.failure == BackupFailure.RETENTION)
                } finally { store.discardBackup(staged) }
            } catch (_: SecurityException) {
                fail(app, BackupFailure.DIRECTORY, at)
            } catch (_: BackupVerificationException) {
                fail(app, BackupFailure.VERIFY, at)
            } catch (_: IOException) {
                fail(app, BackupFailure.WRITE, at)
            }
        }
    }

    private suspend fun writeDirectory(app: Context, store: LedgerStore, directory: BackupDirectory, staged: StagedBackup, credentialId: String?): BackupReceipt {
        val resolver = app.contentResolver
        val tree = Uri.parse(directory.uri)
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val filename = staged.version.filename(automatic = true)
        // Android 的本机存储提供方采用同目录文件重命名。
        val local = tree.authority == "com.android.externalstorage.documents"
        val mime = if (staged.version.encrypted) AgeBackupFiles.MEDIA_TYPE else MIME
        var uri = DocumentsContract.createDocument(resolver, root, mime, if (local) "$filename.pending" else filename)
            ?: throw IOException("无法创建备份文件")
        var verified = false
        try {
            val version = store.writeBackup(staged, resolver, uri)
            currentCoroutineContext().ensureActive()
            if (local) {
                val flags = resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getInt(0) else 0
                } ?: 0
                if (flags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME == 0) throw IOException("本机存储不支持备份文件重命名")
                uri = DocumentsContract.renameDocument(resolver, uri, filename) ?: throw IOException("无法发布备份文件")
                BackupDocuments.verify(resolver, uri, version.proof)
            }
            verified = true
            return BackupReceipt(version, uri.toString(), directory.uri, System.currentTimeMillis(), credentialId)
        } finally {
            if (!verified) try { DocumentsContract.deleteDocument(resolver, uri) }
            catch (_: FileNotFoundException) { }
            catch (_: SecurityException) { }
        }
    }

    private fun isReadable(app: Context, receipt: BackupReceipt): Boolean = try {
        BackupDocuments.verify(app.contentResolver, Uri.parse(receipt.uri), receipt.version.proof)
        true
    } catch (_: FileNotFoundException) { false }
    catch (_: BackupVerificationException) { false }

    private fun retain(app: Context, state: BackupDeviceState, latest: BackupReceipt, limit: Int): BackupDeviceState {
        val older = state.managed.filter { it != latest && it.tree == latest.tree && it.version.ledgerId == latest.version.ledgerId }
            .sortedByDescending { it.savedAt }.drop(limit - 1)
        val removable = mutableSetOf<BackupReceipt>()
        var failed = false
        for (receipt in older) {
            try {
                if (!isReadable(app, receipt)) {
                    removable.add(receipt)
                    failed = true
                } else if (DocumentsContract.deleteDocument(app.contentResolver, Uri.parse(receipt.uri))) removable.add(receipt)
                else failed = true
            } catch (_: IOException) { failed = true }
            catch (_: SecurityException) { failed = true }
        }
        return state.copy(managed = state.managed - removable, failure = BackupFailure.RETENTION.takeIf { failed })
    }

    private fun fail(app: Context, failure: BackupFailure, at: Long): BackupRun.Failed {
        save(app, flow(app).value.copy(lastAttemptAt = at, failure = failure))
        return BackupRun.Failed(failure)
    }
}

class AutomaticBackupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = LedgerStore.open(applicationContext).use { store ->
        when (val outcome = AutomaticBackups.run(applicationContext, store)) {
            is BackupRun.Failed -> if (outcome.failure !in setOf(BackupFailure.DIRECTORY, BackupFailure.CREDENTIAL) && runAttemptCount < 3) Result.retry() else Result.failure()
            else -> Result.success()
        }
    }
}
