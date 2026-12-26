package icu.gxb.subtrace.ui

import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@OptIn(ExperimentalTestApi::class)
@RunWith(Parameterized::class)
class PaymentNavigationWidthTest(private val animationScale: Float) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "导航动画倍率 {0}")
        fun animationScales() = listOf(1f, 0f)
    }

    @get:Rule val compose = createAndroidComposeRule<MainActivity>(effectContext = object : MotionDurationScale {
        override val scaleFactor = animationScale
    })

    @Test
    fun paymentUpgradeAndDiscardKeepContentAlignedWithTheDirectory() {
        val context = compose.activity
        assumeTrue(context.resources.configuration.screenWidthDp < 600)
        compose.openLibrary()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val imeSetting = device.executeShellCommand("settings get secure show_ime_with_hard_keyboard").trim()
        val today = BeijingCalendar.today()
        val id = newId()
        val sub = Subscription(id, "宽度验收 ${id.take(8)}", startDay = today - 180, mode = TrackingMode.MANUAL)
        val lite = Payment(newId(), id, sub.startDay, sub.startDay, today + 185, Money("100", "CNY"), planName = "Lite")
        LedgerStore.open(context).use { store ->
            runBlocking { store.update("登记有效的 Lite 年度订阅") {
                it.copy(subscriptions = it.subscriptions + (id to sub), payments = it.payments + (lite.id to lite))
            } }
            try {
                device.executeShellCommand("settings put secure show_ime_with_hard_keyboard 1")
                val directory = compose.onNodeWithTag("subscription-directory")
                compose.waitUntil(15_000) { compose.onAllNodes(hasText("搜索订阅")).fetchSemanticsNodes().isNotEmpty() }
                val page = directory.getUnclippedBoundsInRoot()
                val row = hasText(sub.name) and hasClickAction()
                directory.performScrollToNode(row)
                navigate(row) { compose.onNode(row).performClick() }

                val scroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
                fun checkEdges(label: String, inner: SemanticsMatcher) {
                    val viewport = compose.onNode(scroll and hasAnyDescendant(inner)).getUnclippedBoundsInRoot()
                    val content = compose.onNode(inner).getUnclippedBoundsInRoot()
                    assertEquals("$label 页面左边界", page.left.value, viewport.left.value, 1f)
                    assertEquals("$label 页面右边界", page.right.value, viewport.right.value, 1f)
                    // 手机页面和卡片各有 16 dp 内边距。
                    assertEquals("$label 内容左边距", 32f, (content.left - page.left).value, 1f)
                    assertEquals("$label 内容右边距", 32f, (page.right - content.right).value, 1f)
                }
                val status = hasText("今日有效")
                checkEdges("订阅详情", status)
                compose.onNodeWithTag("subscription-date-progress").assert(
                    SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(180f / 365f, 0f..1f))
                )
                navigate(status) { compose.onNodeWithText("记一笔").performClick() }
                checkEdges("登记服务", hasText("到期日") and hasClickAction())
                compose.onNodeWithText("折算升级").performClick()
                val plan = hasText("新套餐名称") and hasSetTextAction()
                checkEdges("折算升级", plan)
                compose.onNode(plan).performClick()
                fun waitForIme(visible: Boolean) {
                    compose.waitUntil(15_000) {
                        ViewCompat.getRootWindowInsets(context.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == visible
                    }
                    compose.waitForIdle()
                }
                waitForIme(true)
                checkEdges("键盘展开", plan)
                compose.onNode(plan).performTextInput("Standard")
                assertTrue(device.pressBack())
                waitForIme(false)
                checkEdges("键盘收起", plan)
                compose.onNodeWithContentDescription("返回").performClick()
                val discard = hasText("放弃") and hasClickAction()
                compose.waitUntil(10_000) { compose.onAllNodes(discard).fetchSemanticsNodes().isNotEmpty() }
                val confirm = compose.onNode(discard).assertIsDisplayed()
                navigate(plan, closingDialog = discard) { confirm.performClick() }
                compose.waitUntil(10_000) { compose.onAllNodes(status).fetchSemanticsNodes().isNotEmpty() }
                checkEdges("返回详情", status)
            } finally {
                if (imeSetting == "null") device.executeShellCommand("settings delete secure show_ime_with_hard_keyboard")
                else device.executeShellCommand("settings put secure show_ime_with_hard_keyboard $imeSetting")
                runBlocking { store.update("清理宽度验收记录") {
                    it.copy(subscriptions = it.subscriptions - id, payments = it.payments - lite.id)
                } }
            }
        }
    }

    private fun navigate(outgoing: SemanticsMatcher, closingDialog: SemanticsMatcher? = null, action: () -> Unit) {
        compose.mainClock.autoAdvance = false
        try {
            val origin = if (animationScale == 0f) compose.onNode(outgoing).getUnclippedBoundsInRoot().left else null
            fun advanceFrame() {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                if (origin != null && compose.onAllNodes(outgoing).fetchSemanticsNodes().isNotEmpty()) {
                    assertEquals("关闭动画时退出页面应保持原位", origin, compose.onNode(outgoing).getUnclippedBoundsInRoot().left)
                }
            }
            action()
            // 确认框关闭后，应用会在恢复交互时处理返回请求。
            if (closingDialog != null && origin != null) {
                advanceFrame()
                compose.onNode(closingDialog).assertDoesNotExist()
            }
            repeat(3) { advanceFrame() }
            if (animationScale == 0f) compose.onNode(outgoing).assertDoesNotExist()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()
    }
}
