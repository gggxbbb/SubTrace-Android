package icu.gxb.subtrace.ui

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.platform.LinkedAppDirectory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.regex.Pattern

class WelcomeFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun emptyLedgerOffersCreationAppSelectionAndBackupImport() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        LedgerStore.open(context).use { store ->
            val before = runBlocking { store.snapshot.first() }
            assumeTrue(before.state.subscriptions.isEmpty() && before.state.bundles.isEmpty())
            val app = runBlocking { LinkedAppDirectory(context).available().first() }
            fun await(label: String, present: Boolean = true) = compose.waitUntil(15_000) {
                compose.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty() == present
            }
            fun click(label: String) = compose.onNodeWithText(label).performScrollTo().performClick()

            await("添加第一项订阅")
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
            await("导入备份")
            assertEquals(before, runBlocking { store.snapshot.first() })
        }
    }
}
