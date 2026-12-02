package icu.gxb.subtrace.ui

import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.os.Environment
import android.os.PatternMatcher
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerDatabase
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.regex.Pattern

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
            val database = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
            LedgerStore(database, newId()).use { store ->
                store.update("登记备份验收订阅") { it.copy(subscriptions = mapOf(fixture.id to fixture)) }
                store.exportBackup()
            }
        }
        val filename = "SubTrace-import-test-${fixture.id.take(8)}.json"
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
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
            val count = if (before.history.isEmpty()) "1 个历史版本 · 新增 1 项" else "1 个历史版本"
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

    private fun openSettings() {
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("设置").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("设置").performClick()
    }
}
