package icu.gxb.subtrace.ui

import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.BackupPolicy
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.platform.LinkedAppDirectory
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.regex.Pattern

class WelcomeFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun await(label: String, present: Boolean = true) = compose.waitUntil(20_000) {
        compose.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty() == present
    }

    private fun click(label: String) {
        await(label)
        val button = compose.onNode(hasText(label) and hasClickAction())
        if (!button.isDisplayed()) button.performScrollTo()
        button.assertIsDisplayed().performClick()
    }

    @Test
    fun emptyLedgerOffersCreationAppSelectionAndBackupImport() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        LedgerStore.open(context).use { store ->
            val before = runBlocking { store.snapshot.first() }
            assumeTrue(before.state.subscriptions.isEmpty() && before.state.bundles.isEmpty())
            val app = runBlocking { LinkedAppDirectory(context).available().first() }
            click("添加第一项订阅")
            await("订阅名称")
            compose.onNodeWithContentDescription("返回").performClick()

            await("从已安装应用中选择")
            click("从已安装应用中选择")
            await("选择应用")
            compose.onNodeWithText("搜索应用名或软件包名").performTextReplacement(app.packageName)
            val candidate = hasText(app.packageName) and hasClickAction() and !hasSetTextAction()
            compose.waitUntil(15_000) { compose.onAllNodes(candidate).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(candidate).performClick()
            await("选择应用", false)
            compose.onNode(hasText("订阅名称") and hasSetTextAction()).assert(hasText(app.label))
            await("更换关联应用")
            compose.onNodeWithContentDescription("返回").performClick()
            await("放弃")
            compose.onNodeWithText("放弃").performClick()

            await("从备份恢复")
            click("从备份恢复")
            compose.waitForIdle()
            val toolbar = By.res(Pattern.compile(".*\\.documentsui:id/toolbar"))
            compose.waitUntil(20_000) { device.hasObject(toolbar) }
            assertTrue(device.pressBack())
            await("从备份恢复")
            await("导入备份", false)
            compose.onNode(hasText("近期") and hasClickAction()).assertIsSelected()
            compose.reviewCapture("cancel-recent")
            click("订阅")
            await("全部订阅")
            click("从备份恢复")
            compose.waitUntil(20_000) { device.hasObject(toolbar) }
            assertTrue(device.pressBack())
            await("从备份恢复")
            await("导入备份", false)
            compose.onNodeWithText("全部订阅").assertIsSelected()
            compose.reviewCapture("cancel-directory")
            click("联合会员")
            await("暂无联合会员")
            compose.onNode(createBundleAction).assertIsDisplayed()
            compose.reviewCapture("empty-bundles")
            assertEquals(before, runBlocking { store.snapshot.first() })
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun restoreOpensSavedHomeWithHistoryServiceNoteAndBackupStatus() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val resolver = context.contentResolver
        val day = BeijingCalendar.today()
        val owner = Subscription(newId(), "赠送服务", startDay = day, remindDays = emptyList())
        val service = Payment(newId(), owner.id, null, day, day + 30, note = "BonusMonth")
        val corrected = service.copy(note = "BonusMonth  赠送一个月")
        val backup = runBlocking {
            LedgerStore.openJournal(File(context.cacheDir, "ledger-tests/${newId()}"), newId()).use { source ->
                source.update("登记服务备注") {
                    it.copy(subscriptions = mapOf(owner.id to owner), payments = mapOf(service.id to service))
                }
                source.update("更正服务备注和启动设置") {
                    it.copy(payments = mapOf(corrected.id to corrected), presentation = it.presentation.copy(defaultPage = "REPORTS"),
                        backupPolicy = BackupPolicy(enabled = true, encrypted = true))
                }
                source.exportBackup()
            }
        }
        LedgerStore.open(context).use { store ->
            val initial = runBlocking { store.snapshot.first() }
            assumeTrue(initial.history.size == 1 && initial.state.subscriptions.isEmpty() && initial.state.bundles.isEmpty())
            val name = "Welcome-${owner.id.take(8)}.jsonl"
            val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/x-ndjson")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/")
            }))
            try {
                requireNotNull(resolver.openOutputStream(uri)).bufferedWriter(Charsets.UTF_8).use { it.write(backup) }
                click("从备份恢复")
                val toolbar = By.res(Pattern.compile(".*\\.documentsui:id/toolbar"))
                val picker = requireNotNull(device.wait(Until.findObject(toolbar), 15_000))
                device.openDownloadsInPicker(requireNotNull(picker.applicationPackage))
                requireNotNull(device.wait(Until.findObject(By.text(name)), 15_000)).click()
                await("导入备份的账本和修改历史。")
                compose.reviewCapture("preview")
                click("导入")
                await("按月")
                compose.onNode(hasText("报表") and hasClickAction()).assertIsSelected()
                compose.reviewCapture("restored-reports")
                val result = runBlocking { store.snapshot.first() }
                val previous = result.history.single { it.description == "登记服务备注" }
                val original = runBlocking { store.snapshotAt(previous.id) }
                assertEquals(service.note, original.payments.getValue(service.id).note)
                assertEquals("RECENT", original.presentation.defaultPage)
                assertEquals("REPORTS", result.state.presentation.defaultPage)
                assertEquals(corrected.note, result.state.payments.getValue(service.id).note)
                assertTrue(runBlocking { store.awaitCompiled() }.cash.isEmpty())
                compose.onNodeWithContentDescription("设置").performClick()
                await("等待授权目录")
                await("已导入备份", present = false)
                compose.onNodeWithText("等待授权目录").performScrollTo().assertIsDisplayed()
                compose.reviewCapture("restored-directory")
                compose.onNodeWithContentDescription("返回").performClick()
                click("订阅")
                click(owner.name)
                click("记录")
                click(servicePeriodText(service.startDay, service.endDay))
                await("服务记录详情")
                await(corrected.note)
                compose.reviewCapture("restored-note")
            } finally {
                resolver.delete(uri, null, null)
                runBlocking { store.update("清理恢复验收数据") {
                    it.copy(subscriptions = it.subscriptions - owner.id, payments = it.payments - service.id,
                        presentation = initial.state.presentation, backupPolicy = initial.state.backupPolicy)
                } }
            }
        }
    }
}
