package icu.gxb.subtrace.ui

import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.os.Environment
import android.os.Build
import android.net.Uri
import android.provider.DocumentsContract
import android.os.PatternMatcher
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.BackupPolicy
import icu.gxb.subtrace.platform.AutomaticBackups
import icu.gxb.subtrace.platform.AutomaticBackupWorker
import icu.gxb.subtrace.platform.BackupFailure
import icu.gxb.subtrace.platform.BackupRun
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.regex.Pattern
import java.io.File

class SettingsFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun showsVersionLedgerOverviewAndPrivacy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val version = requireNotNull(info.versionName)
        openSettings()
        val versionRow = compose.onNode(hasText("应用版本") and hasText(version) and hasClickAction())
        versionRow.performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("SubTrace").assertIsDisplayed()
        compose.onNode(hasText("构建号") and hasText(androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info).toString())).assertIsDisplayed()
        compose.onNodeWithText(context.packageName).assertIsDisplayed()
        compose.onNodeWithText("关闭").performClick()
        val github = compose.onNode(hasText("GitHub 项目") and hasText("https://github.com/gggxbbb/SubTrace-Android") and hasClickAction())
        github.performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("账本概况") and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithText("付费记录").assertIsDisplayed()
        compose.onNodeWithText("关闭").performClick()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val policy = IntentFilter(Intent.ACTION_VIEW).apply {
            addDataScheme("https")
            addDataAuthority("github.com", null)
            addDataPath("/gggxbbb/SubTrace-Android/blob/main/PRIVACY.md", PatternMatcher.PATTERN_LITERAL)
        }
        val monitor = instrumentation.addMonitor(policy, null, false)
        try {
            compose.onNode(hasText("隐私协议") and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(5_000) { monitor.hits == 1 }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun backupImportPreviewSurvivesRecreatingActivity() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        val fixture = Subscription(newId(), "备份验收订阅", startDay = BeijingCalendar.today())
        val backup = runBlocking {
            LedgerStore.openJournal(File(context.cacheDir, "ledger-tests/${newId()}"), newId()).use { store ->
                store.update("登记备份验收订阅") { it.copy(subscriptions = mapOf(fixture.id to fixture)) }
                store.exportBackup()
            }
        }
        val filename = "SubTrace-import-test-${fixture.id.take(8)}.jsonl"
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/x-ndjson")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/")
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri)).bufferedWriter(Charsets.UTF_8).use { it.write(backup) }
            openSettings()
            val before = runBlocking { LedgerStore.open(context).use { it.snapshot.first() } }
            compose.onNode(hasText("导入备份") and hasClickAction()).performScrollTo().performClick()
            val toolbar = By.res(Pattern.compile(".*\\.documentsui:id/toolbar"))
            val picker = requireNotNull(device.wait(Until.findObject(toolbar), 15_000))
            device.openDownloadsInPicker(requireNotNull(picker.applicationPackage))
            requireNotNull(device.wait(Until.findObject(By.text(filename)), 15_000)).click()
            val count = "2 个历史版本"
            val preview = hasText(count, substring = true)
            compose.waitUntil(15_000) { compose.onAllNodes(preview).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(preview).assertIsDisplayed()
            compose.activityRule.scenario.recreate()
            compose.waitUntil(15_000) { compose.onAllNodes(preview).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(preview).assertIsDisplayed()
            compose.onNodeWithText("取消").performClick()
            assertEquals(before, runBlocking { LedgerStore.open(context).use { it.snapshot.first() } })
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun encryptedBackupImportChecksPassphraseBeforeShowingPreview() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        val password = "document picker age validation"
        val fixture = Subscription(newId(), "加密导入验收订阅", startDay = BeijingCalendar.today())
        val filename = "SubTrace-encrypted-import-${fixture.id.takeLast(8)}.jsonl.age"
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/")
        }))
        try {
            runBlocking {
                LedgerStore.openJournal(File(context.cacheDir, "ledger-tests/${newId()}"), newId()).use { store ->
                    store.update("登记加密导入验收订阅") { it.copy(subscriptions = mapOf(fixture.id to fixture)) }
                    val staged = store.stageBackup(password)
                    try { store.writeBackup(staged, resolver, uri) } finally { store.discardBackup(staged) }
                }
            }
            openSettings()
            compose.onNode(hasText("导入备份") and hasClickAction()).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            val toolbar = By.res(Pattern.compile(".*\\.documentsui:id/toolbar"))
            compose.waitUntil(15_000) { device.hasObject(toolbar) }
            val picker = requireNotNull(device.findObject(toolbar))
            device.openDownloadsInPicker(requireNotNull(picker.applicationPackage))
            requireNotNull(device.wait(Until.findObject(By.text(filename)), 15_000)).click()
            val field = hasText("备份口令") and hasSetTextAction()
            compose.waitUntil(15_000) { compose.onAllNodes(field).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(field).performTextReplacement("incorrect")
            compose.onNodeWithText("解密").performClick()
            val error = hasText("无法解密备份，请检查口令与文件完整性")
            compose.waitUntil(20_000) { compose.onAllNodes(error).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(field).performTextReplacement(password)
            compose.onNodeWithText("解密").performClick()
            val preview = hasText("2 个历史版本", substring = true)
            compose.waitUntil(20_000) { compose.onAllNodes(preview).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(preview).assertIsDisplayed()
            compose.onNodeWithText("取消").performClick()
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun manualBackupFilenameAndReadbackIdentifyTheVersionPreparedBeforeThePicker() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val subscription = Subscription(newId(), "并发备份验收", startDay = BeijingCalendar.today())
        val previous = AutomaticBackups.state(context).value.lastSuccess
        var destination: Uri? = null
        LedgerStore.open(context).use { store ->
            val original = runBlocking { store.awaitCompiled() }
            val head = requireNotNull(original.facts.head).value
            try {
                openSettings()
                compose.onNode(hasText("导出备份") and hasClickAction()).performScrollTo().assertIsEnabled().performClick()
                val toolbar = By.res(Pattern.compile(".*\\.documentsui:id/toolbar"))
                compose.waitUntil(30_000) { device.hasObject(toolbar) }
                val picker = requireNotNull(device.findObject(toolbar))
                device.openDownloadsInPicker(requireNotNull(picker.applicationPackage))
                compose.waitUntil(15_000) { device.hasObject(By.clazz("android.widget.EditText")) }
                val input = requireNotNull(device.findObject(By.clazz("android.widget.EditText")))
                val filename = requireNotNull(input.text)
                assertTrue(filename.contains(original.facts.ledgerId.value.take(8)))
                assertTrue(filename.contains(head.take(8)))
                runBlocking { store.update("登记并发备份验收订阅") { it.copy(subscriptions = it.subscriptions + (subscription.id to subscription)) } }
                val save = By.text(Pattern.compile("(?iu)^(save|保存)$")).enabled(true).clickable(true)
                requireNotNull(device.wait(Until.findObject(save), 10_000)).click()
                compose.waitUntil(30_000) { AutomaticBackups.state(context).value.lastSuccess?.let { receipt ->
                    receipt != previous && receipt.tree == null && !receipt.version.encrypted && receipt.version.head == head
                } == true }
                val receipt = requireNotNull(AutomaticBackups.state(context).value.lastSuccess)
                val uri = Uri.parse(receipt.uri)
                destination = uri
                assertEquals(null, receipt.tree)
                val backup = runBlocking { store.readBackup(context.contentResolver, uri) }
                try {
                    assertEquals(head, backup.headId)
                    assertEquals(original.facts.facts, backup.eventBackup.compiled.facts.facts)
                    assertTrue(runBlocking { store.awaitCompiled().facts.head?.value } != head)
                } finally { store.discardBackup(backup) }
                compose.onNodeWithText("有内容尚未备份").performScrollTo().assertIsDisplayed()
            } finally {
                try { destination?.let { DocumentsContract.deleteDocument(context.contentResolver, it) } }
                finally { runBlocking { store.update("清理并发备份验收订阅") { it.copy(subscriptions = it.subscriptions - subscription.id) } } }
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun manuallyExportedEncryptedBackupRequiresItsPassphrase() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val password = "manual document backup passphrase"
        val original = runBlocking { LedgerStore.open(context).use { it.awaitCompiled() } }
        val previous = AutomaticBackups.state(context).value.lastSuccess
        var destination: Uri? = null
        try {
            openSettings()
            compose.onNode(hasText("导出加密备份") and hasClickAction()).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            compose.onNode(hasText("备份口令") and hasSetTextAction()).performTextReplacement(password)
            compose.onNode(hasText("确认口令") and hasSetTextAction()).performTextReplacement(password)
            compose.onNodeWithText("确认").performClick()
            val toolbar = By.res(Pattern.compile(".*\\.documentsui:id/toolbar"))
            compose.waitUntil(30_000) { device.hasObject(toolbar) }
            val picker = requireNotNull(device.findObject(toolbar))
            device.openDownloadsInPicker(requireNotNull(picker.applicationPackage))
            val filenameField = By.clazz("android.widget.EditText").pkg(Pattern.compile(".*\\.documentsui"))
            compose.waitUntil(30_000) { device.hasObject(filenameField) }
            val filename = requireNotNull(device.findObject(filenameField)?.text)
            assertTrue(filename.endsWith(".jsonl.age"))
            val save = By.text(Pattern.compile("(?iu)^(save|保存)$")).enabled(true).clickable(true)
            requireNotNull(device.wait(Until.findObject(save), 15_000)).click()
            compose.waitUntil(30_000) { AutomaticBackups.state(context).value.lastSuccess?.let { it != previous && it.version.encrypted && it.tree == null } == true }
            val receipt = requireNotNull(AutomaticBackups.state(context).value.lastSuccess)
            assertEquals(original.facts.head?.value, receipt.version.head)
            val uri = Uri.parse(receipt.uri)
            destination = uri
            runBlocking {
                LedgerStore.open(context).use { store ->
                    val backup = store.readBackup(context.contentResolver, uri, password)
                    try { assertEquals(original.facts.facts, backup.eventBackup.compiled.facts.facts) }
                    finally { store.discardBackup(backup) }
                }
            }
        } finally {
            destination?.let { DocumentsContract.deleteDocument(context.contentResolver, it) }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun automaticBackupUsesRealDirectoryAndVerifiesRetentionAndPermissionLoss() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        val phase = InstrumentationRegistry.getArguments().getString("backupRebootPhase")
        val fixture = context.getSharedPreferences("backup-reboot-test", android.content.Context.MODE_PRIVATE)
        if (phase == "verify") {
            val folder = requireNotNull(fixture.getString("folder", null))
            val subscriptionId = requireNotNull(fixture.getString("subscription", null))
            val initial = Json.decodeFromString<BackupPolicy>(requireNotNull(fixture.getString("initial", null)))
            LedgerStore.open(context).use { store ->
                try {
                    val compiled = runBlocking { store.awaitCompiled() }
                    val state = AutomaticBackups.state(context).value
                    val directory = requireNotNull(state.directory)
                    val receipt = requireNotNull(state.lastSuccess)
                    assertEquals(folder, directory.name)
                    assertEquals(fixture.getString("head", null), receipt.version.head)
                    assertEquals(fixture.getString("uri", null), receipt.uri)
                    assertEquals(compiled.facts.head?.value, receipt.version.head)
                    assertTrue(AutomaticBackups.hasPermission(context, directory, compiled.facts.ledgerId.value))
                    val manager = WorkManager.getInstance(context)
                    val workId = requireNotNull(fixture.getString("work", null))
                    assertTrue(manager.getWorkInfosForUniqueWork(AutomaticBackups.WORK).get().any { it.id.toString() == workId && !it.state.isFinished })
                    val backup = runBlocking { store.readBackup(resolver, Uri.parse(receipt.uri)) }
                    try { assertEquals(compiled.facts.facts, backup.eventBackup.compiled.facts.facts) }
                    finally { store.discardBackup(backup) }
                    assertEquals(BackupRun.Unchanged, runBlocking { AutomaticBackups.run(context, store, immediate = true) })
                    val tree = Uri.parse(directory.uri)
                    resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    assertEquals(BackupRun.Failed(BackupFailure.DIRECTORY), runBlocking { AutomaticBackups.run(context, store, immediate = true) })
                    assertEquals(receipt, AutomaticBackups.state(context).value.lastSuccess)
                } finally {
                    runBlocking {
                        AutomaticBackups.revokeDirectory(context)
                        store.update("清理重启备份验收订阅") { it.copy(subscriptions = it.subscriptions - subscriptionId, backupPolicy = initial) }
                    }
                    device.executeShellCommand("rm -r -- /sdcard/Documents/$folder")
                    check(fixture.edit().clear().commit())
                }
            }
            return
        }
        val folder = "SubTraceBackupTest-${newId().take(8)}"
        val path = "/sdcard/Documents/$folder"
        device.executeShellCommand("mkdir -p $path")
        LedgerStore.open(context).use { store ->
            val initial = runBlocking { store.state.first().backupPolicy }
            val subscription = Subscription(newId(), "自动备份验收 ${newId().take(8)}", startDay = BeijingCalendar.today())
            var preserveForReboot = false
            try {
                runBlocking { store.update("设置备份验收间隔") { it.copy(backupPolicy = BackupPolicy(enabled = true, intervalDays = 3, retention = 1)) } }
                openSettings()
                compose.onNodeWithText("等待授权目录").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("授权目录").assertExists()
                compose.onNode(hasText("备份目录") and hasClickAction()).performScrollTo().assertIsDisplayed()
                compose.reviewCapture("directory-needed")
                // 目录授权后系统可立即执行定时任务。先单独核对手动备份生成的文件。
                compose.onNodeWithText("定时自动备份").performScrollTo().performClick()
                compose.waitUntil(10_000) { !runBlocking { store.awaitState().backupPolicy.enabled } }
                compose.onNode(hasText("备份目录") and hasClickAction()).performScrollTo().performClick()
                val selector = By.res(Pattern.compile(".*\\.documentsui:id/toolbar"))
                compose.waitUntil(15_000) { device.hasObject(selector) }
                val picker = requireNotNull(device.findObject(selector))
                val pickerPackage = requireNotNull(picker.applicationPackage)
                device.openPickerRoot(pickerPackage, Pattern.compile("(?iu)^(?:${Pattern.quote(Build.MODEL)}|Internal storage|内部存储空间|內部儲存空間)$"))
                val documents = Pattern.compile("(?iu)^Documents$")
                check(device.wait(Until.hasObject(By.res("android", "title").text(documents)), 10_000))
                clickPickerTitle(documents)
                val selected = Pattern.compile(Pattern.quote(folder))
                check(device.wait(Until.hasObject(By.res("android", "title").text(selected)), 10_000))
                clickPickerTitle(selected)
                val useFolder = By.text(Pattern.compile("(?iu)^(use this folder|使用此文件夹|使用这个文件夹|使用此資料夾)$"))
                requireNotNull(device.wait(Until.findObject(useFolder), 15_000)).click()
                val allow = By.text(Pattern.compile("(?iu)^(allow|允许|允許)$"))
                requireNotNull(device.wait(Until.findObject(allow), 10_000)).click()
                compose.waitUntil(15_000) { AutomaticBackups.state(context).value.directory?.name == folder }
                val directory = requireNotNull(AutomaticBackups.state(context).value.directory)
                val tree = Uri.parse(directory.uri)
                val ledgerId = runBlocking { store.awaitCompiled().facts.ledgerId.value }
                assertTrue(AutomaticBackups.hasPermission(context, directory, ledgerId))
                assertTrue(!AutomaticBackups.hasPermission(context, directory, newId()))
                val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(root))
                fun documentsCount() = requireNotNull(resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)).use { it.count }
                assertEquals(0, documentsCount())
                val backupAction = hasText("立即备份") and hasClickAction() and isEnabled()
                compose.waitUntil(20_000) { compose.onAllNodes(backupAction).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(backupAction).performScrollTo().assertIsDisplayed()
                    .performSemanticsAction(SemanticsActions.OnClick)
                try {
                    compose.waitUntil(30_000) { AutomaticBackups.state(context).value.let { it.lastSuccess?.tree == directory.uri || it.failure != null } }
                } catch (error: ComposeTimeoutException) {
                    throw AssertionError(compose.onRoot().printToString(), error)
                }
                val backupState = AutomaticBackups.state(context).value
                assertEquals("立即备份失败原因：${backupState.failure}", null, backupState.failure)
                val first = requireNotNull(backupState.lastSuccess)
                assertEquals(1, documentsCount())
                val firstName = requireNotNull(resolver.query(Uri.parse(first.uri), arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)).use {
                    assertTrue(it.moveToFirst())
                    it.getString(0)
                }
                assertTrue(firstName.endsWith(".jsonl"))
                assertTrue(!firstName.contains(".pending"))
                assertEquals(BackupRun.Unchanged, runBlocking { AutomaticBackups.run(context, store, immediate = true) })
                assertEquals(1, documentsCount())
                runBlocking { store.update("登记自动备份测试订阅") { it.copy(subscriptions = it.subscriptions + (subscription.id to subscription)) } }
                compose.onNodeWithText("定时自动备份").performScrollTo().performClick()
                compose.waitUntil(10_000) { compose.onAllNodes(hasText("由系统定时调度")).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("由系统定时调度").performScrollTo().assertIsDisplayed()
                compose.reviewCapture("directory-authorized")
                val manager = WorkManager.getInstance(context)
                val request = OneTimeWorkRequestBuilder<AutomaticBackupWorker>().build()
                manager.enqueue(request)
                val outcome = runBlocking { withTimeout(45_000) { manager.getWorkInfoByIdFlow(request.id).first { it?.state?.isFinished == true } } }
                assertEquals(WorkInfo.State.SUCCEEDED, outcome?.state)
                val latest = requireNotNull(AutomaticBackups.state(context).value.lastSuccess)
                assertEquals(runBlocking { store.awaitCompiled().facts.head?.value }, latest.version.head)
                assertEquals(1, documentsCount())
                assertTrue(first.uri != latest.uri)
                val backup = runBlocking { store.readBackup(resolver, Uri.parse(latest.uri)) }
                try {
                    assertEquals(latest.version.head, backup.headId)
                    assertEquals(runBlocking { store.awaitCompiled().facts.facts }, backup.eventBackup.compiled.facts.facts)
                } finally { store.discardBackup(backup) }
                compose.activityRule.scenario.recreate()
                compose.waitUntil(15_000) { AutomaticBackups.hasPermission(context, AutomaticBackups.state(context).value.directory, ledgerId) }
                if (phase == "prepare") {
                    compose.waitUntil(15_000) { manager.getWorkInfosForUniqueWork(AutomaticBackups.WORK).get().any { !it.state.isFinished } }
                    val workId = manager.getWorkInfosForUniqueWork(AutomaticBackups.WORK).get().single { !it.state.isFinished }.id
                    check(fixture.edit().putString("folder", folder).putString("subscription", subscription.id)
                        .putString("initial", Json.encodeToString(initial)).putString("head", latest.version.head)
                        .putString("uri", latest.uri).putString("work", workId.toString()).commit())
                    preserveForReboot = true
                    return
                }
                val encryptionRow = hasText("备份加密") and hasClickAction()
                compose.waitUntil(15_000) { compose.onAllNodes(encryptionRow).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(encryptionRow).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
                compose.onNodeWithText("设置口令").performClick()
                val passphrase = "directory encryption validation 2026"
                compose.onNode(hasText("备份口令") and hasSetTextAction()).performTextReplacement(passphrase)
                compose.onNode(hasText("确认口令") and hasSetTextAction()).performTextReplacement(passphrase)
                compose.onNodeWithText("确认").performClick()
                compose.waitUntil(15_000) { AutomaticBackups.state(context).value.passphrase?.ledgerId == ledgerId &&
                    runBlocking { store.awaitState().backupPolicy.encrypted } }
                val encryptedRequest = OneTimeWorkRequestBuilder<AutomaticBackupWorker>().build()
                manager.enqueue(encryptedRequest)
                assertEquals(WorkInfo.State.SUCCEEDED, runBlocking {
                    withTimeout(45_000) { manager.getWorkInfoByIdFlow(encryptedRequest.id).first { it?.state?.isFinished == true } }
                }?.state)
                val encrypted = requireNotNull(AutomaticBackups.state(context).value.lastSuccess)
                assertTrue(encrypted.version.encrypted)
                assertEquals(1, documentsCount())
                assertTrue(!runBlocking { store.exportBackup() }.contains(passphrase))
                assertTrue(!context.getSharedPreferences("ledger-backup-device", android.content.Context.MODE_PRIVATE).getString("state", "").orEmpty().contains(passphrase))
                val encryptedBackup = runBlocking { store.readBackup(resolver, Uri.parse(encrypted.uri), passphrase) }
                try { assertEquals(runBlocking { store.awaitCompiled().facts.facts }, encryptedBackup.eventBackup.compiled.facts.facts) }
                finally { store.discardBackup(encryptedBackup) }
                val replacementPassphrase = "replacement backup encryption phrase"
                runBlocking { AutomaticBackups.setPassphrase(context, ledgerId, replacementPassphrase) }
                val rotation = runBlocking { AutomaticBackups.run(context, store, immediate = true) }
                assertTrue(rotation is BackupRun.Saved || rotation == BackupRun.Unchanged)
                val rotated = requireNotNull(AutomaticBackups.state(context).value.lastSuccess)
                assertEquals(encrypted.version.head, rotated.version.head)
                assertTrue(encrypted.credentialId != rotated.credentialId)
                assertEquals(1, documentsCount())
                val rotatedBackup = runBlocking { store.readBackup(resolver, Uri.parse(rotated.uri), replacementPassphrase) }
                try { assertEquals(rotated.version.head, rotatedBackup.headId) }
                finally { store.discardBackup(rotatedBackup) }
                compose.waitUntil(15_000) { compose.onAllNodes(hasText("已设置自动备份口令")).fetchSemanticsNodes().isEmpty() }
                runBlocking { AutomaticBackups.forgetPassphrase(context) }
                compose.waitUntil(15_000) { compose.onAllNodes(hasText("等待设置本机口令")).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("等待设置本机口令").performScrollTo().assertIsDisplayed()
                compose.onNode(hasText("设置本机口令") and hasClickAction()).performScrollTo().assertIsDisplayed()
                compose.reviewCapture("passphrase-needed")
                compose.waitUntil(15_000) { manager.getWorkInfosForUniqueWork(AutomaticBackups.WORK).get().none { !it.state.isFinished } }
                assertEquals(BackupRun.Failed(BackupFailure.CREDENTIAL), runBlocking { AutomaticBackups.run(context, store, immediate = true) })
                assertEquals(rotated, AutomaticBackups.state(context).value.lastSuccess)
                resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                val failure = runBlocking { AutomaticBackups.run(context, store, immediate = true) }
                assertEquals(BackupRun.Failed(BackupFailure.DIRECTORY), failure)
                assertEquals(rotated, AutomaticBackups.state(context).value.lastSuccess)
                compose.waitUntil(15_000) { compose.onAllNodes(hasText("等待授权目录")).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("等待授权目录").performScrollTo().assertIsDisplayed()
                compose.onNode(hasText("授权目录") and hasClickAction()).assertIsDisplayed()
                compose.reviewCapture("directory-revoked")
                runBlocking { AutomaticBackups.revokeDirectory(context) }
                assertEquals(null, AutomaticBackups.state(context).value.directory)
                compose.onNodeWithText("等待授权目录").performScrollTo().assertIsDisplayed()
            } finally {
                if (!preserveForReboot) {
                    runBlocking {
                        AutomaticBackups.revokeDirectory(context)
                        store.update("清理自动备份验收订阅") { it.copy(subscriptions = it.subscriptions - subscription.id, backupPolicy = initial) }
                    }
                    device.executeShellCommand("rm -r -- $path")
                }
            }
        }
    }

    private fun openSettings() {
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("设置").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("设置").performClick()
    }
}
