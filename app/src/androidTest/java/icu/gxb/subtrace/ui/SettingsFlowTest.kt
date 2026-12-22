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
    fun manualBackupFilenameAndReadbackIdentifyTheVersionPreparedBeforeThePicker() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val subscription = Subscription(newId(), "并发备份验收", startDay = BeijingCalendar.today())
        var destination: Uri? = null
        LedgerStore.open(context).use { store ->
            val original = runBlocking { store.awaitCompiled() }
            val head = requireNotNull(original.facts.head).value
            try {
                openSettings()
                compose.onNode(hasText("导出备份") and hasClickAction()).performScrollTo().assertIsEnabled().performClick()
                compose.waitUntil(30_000) { device.hasObject(By.clazz("android.widget.EditText")) }
                val input = requireNotNull(device.findObject(By.clazz("android.widget.EditText")))
                val filename = requireNotNull(input.text)
                assertTrue(filename.contains(original.facts.ledgerId.value.take(8)))
                assertTrue(filename.contains(head.take(8)))
                runBlocking { store.update("登记并发备份验收订阅") { it.copy(subscriptions = it.subscriptions + (subscription.id to subscription)) } }
                val save = By.text(Pattern.compile("(?iu)^(save|保存)$")).enabled(true).clickable(true)
                requireNotNull(device.wait(Until.findObject(save), 10_000)).click()
                compose.waitUntil(30_000) { AutomaticBackups.state(context).value.lastSuccess?.version?.head == head }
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
                destination?.let { DocumentsContract.deleteDocument(context.contentResolver, it) }
                runBlocking { store.update("清理并发备份验收订阅") { it.copy(subscriptions = it.subscriptions - subscription.id) } }
            }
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
                runBlocking { store.update("设置备份验收间隔") { it.copy(backupPolicy = BackupPolicy(intervalDays = 3, retention = 1)) } }
                openSettings()
                compose.onNode(hasText("备份目录") and hasClickAction()).performScrollTo().performClick()
                val selector = By.res(Pattern.compile(".*\\.documentsui:id/toolbar"))
                val picker = requireNotNull(device.wait(Until.findObject(selector), 15_000))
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
                runBlocking { store.update("登记自动备份测试订阅") { it.copy(subscriptions = it.subscriptions + (subscription.id to subscription),
                    backupPolicy = it.backupPolicy.copy(enabled = true)) } }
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
                resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                val failure = runBlocking { AutomaticBackups.run(context, store, immediate = true) }
                assertEquals(BackupRun.Failed(BackupFailure.DIRECTORY), failure)
                assertEquals(latest, AutomaticBackups.state(context).value.lastSuccess)
                runBlocking { AutomaticBackups.revokeDirectory(context) }
                assertEquals(null, AutomaticBackups.state(context).value.directory)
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
