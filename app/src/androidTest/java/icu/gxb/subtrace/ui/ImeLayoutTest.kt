package icu.gxb.subtrace.ui

import android.util.Log
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.window.layout.WindowMetricsCalculator
import icu.gxb.subtrace.MainActivity
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ImeLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @org.junit.Before fun openSubscriptions() = compose.openLibrary()

    @Test
    fun expandedFormFollowsTheKeyboardAndKeepsItsToolbarVisible() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val previous = device.executeShellCommand("settings get secure show_ime_with_hard_keyboard").trim()
        try {
            device.executeShellCommand("settings put secure show_ime_with_hard_keyboard 1")
            val create = (hasContentDescription("新建订阅") or hasText("新建订阅")) and androidx.compose.ui.test.hasClickAction()
            compose.waitUntil(15_000) { compose.onAllNodes(create).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(create).assertIsDisplayed().performClick()
            compose.waitUntil(15_000) { compose.onAllNodes(hasText("更多信息")).fetchSemanticsNodes().isNotEmpty() }
            val name = hasText("订阅名称") and hasSetTextAction()
            compose.waitUntil(15_000) { compose.onAllNodes(name and androidx.compose.ui.test.isFocused()).fetchSemanticsNodes().isNotEmpty() }
            val decor = compose.activity.window.decorView
            compose.waitUntil(15_000) { ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
            device.executeShellCommand("input keyevent KEYCODE_BACK")
            compose.waitUntil(15_000) { ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
            val more = compose.onNodeWithText("更多信息")
            more.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已收起")).performScrollTo().performClick()
            more.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已展开"))
            val plan = hasText("套餐名称（可留空）") and hasSetTextAction()
            val field = compose.onNode(plan)
            val viewport = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and
                hasAnyDescendant(plan))
            val save = compose.onNodeWithText("保存")
            fun checkEdges(keyboardVisible: Boolean) {
                val activity = compose.activity
                val decor = activity.window.decorView
                compose.waitUntil(15_000) {
                    val insets = ViewCompat.getRootWindowInsets(decor) ?: return@waitUntil false
                    insets.isVisible(WindowInsetsCompat.Type.ime()) == keyboardVisible
                }
                compose.waitForIdle()
                val insets = checkNotNull(ViewCompat.getRootWindowInsets(decor))
                val windowHeight = WindowMetricsCalculator.getOrCreate().computeCurrentWindowMetrics(activity).bounds.height()
                val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                val navigation = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                val status = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
                val expectedBottom = windowHeight - maxOf(ime, navigation)
                val bottom = viewport.fetchSemanticsNode().boundsInWindow.bottom
                val title = save.assertIsDisplayed().fetchSemanticsNode().boundsInWindow
                Log.i("SubTraceImeTest", "显示键盘=$keyboardVisible，窗口=$windowHeight，键盘=$ime，导航栏=$navigation，表单下边界=$bottom，保存按钮=$title")
                assertEquals("表单应紧邻键盘或系统导航栏", expectedBottom.toFloat(), bottom, 2f)
                assertTrue("顶栏保存按钮应在状态栏下方", title.top >= status - 2f)
            }
            field.performScrollTo()
            checkEdges(false)
            field.performClick()
            checkEdges(true)
            val input = field.assertIsFocused().assertIsDisplayed().fetchSemanticsNode()
            assertTrue("输入框应完整显示", abs(input.boundsInWindow.height - input.size.height) <= 2f)
            field.performTextInput("Standard")
            compose.waitUntil(5_000) {
                field.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text == "Standard"
            }
            device.executeShellCommand("input keyevent KEYCODE_BACK")
            checkEdges(false)
            assertEquals("Standard", field.assertIsDisplayed().fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
                compose.activity.window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST)
        } finally {
            if (previous == "null") device.executeShellCommand("settings delete secure show_ime_with_hard_keyboard")
            else device.executeShellCommand("settings put secure show_ime_with_hard_keyboard $previous")
        }
    }
}
