package icu.gxb.subtrace.ui

import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.printToString
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.platform.newId
import icu.gxb.subtrace.platform.BrandIcons
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.roundToInt

class WideLayoutTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun resizingKeepsSelectedSubscriptionAcrossPanesAndTabs() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("resizeCheck") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val originalSize = device.executeShellCommand("wm size").trim()
        require(Regex("(?m)^Physical size: [0-9]+x[0-9]+$").containsMatchIn(originalSize))
        val originalOverride = Regex("(?m)^Override size: ([0-9]+x[0-9]+)$").find(originalSize)?.groupValues?.get(1)
        val density = context.resources.displayMetrics.density
        fun setSize(value: String) {
            val reply = device.executeShellCommand("wm size $value").trim()
            check(reply.isEmpty()) { reply }
        }
        fun resize(widthDp: Int, heightDp: Int) {
            setSize("${(widthDp * density).roundToInt()}x${(heightDp * density).roundToInt()}")
        }
        val id = newId()
        val sub = Subscription(id, "窗口切换 ${id.take(8)}", startDay = BeijingCalendar.today())
        val tag = "subscription-directory"
        val directory = compose.onNodeWithTag(tag)
        val row = hasText(sub.name) and hasClickAction() and hasAnyAncestor(hasTestTag(tag))
        val detailTitle = hasText(sub.name) and !hasAnyAncestor(hasTestTag(tag))
        fun assertDetail(wide: Boolean) {
            try {
                compose.waitUntil(20_000) {
                    compose.onAllNodes(detailTitle).fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() == wide
                }
            } catch (timeout: ComposeTimeoutException) {
                val configuration = context.resources.configuration
                throw AssertionError("双栏期望=$wide，窗口 ${configuration.screenWidthDp}×${configuration.screenHeightDp} dp，" +
                    "密度 ${configuration.densityDpi}\n" + compose.onRoot().printToString(maxDepth = 5), timeout)
            }
            compose.onNode(detailTitle).assertIsDisplayed()
            if (wide) {
                directory.performScrollToNode(row)
                compose.onNode(row).assertIsDisplayed().assertIsSelected()
            }
        }
        LedgerStore.open(context).use { store ->
            try {
                resize(430, 560)
                runBlocking { store.update("登记窗口切换验收订阅") { it.copy(subscriptions = it.subscriptions + (id to sub)) } }
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.openLibrary()
                    compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                    directory.performScrollToNode(row)
                    compose.onNode(row).performClick()
                    assertDetail(wide = false)
                    resize(1000, 900)
                    assertDetail(wide = true)
                    val reports = compose.onNode(hasText("报表") and hasClickAction())
                    reports.performClick()
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("按月").fetchSemanticsNodes().isNotEmpty() }
                    reports.assertIsSelected()
                    compose.onNode(hasText("订阅") and hasClickAction()).performClick()
                    assertDetail(wide = true)
                    resize(430, 560)
                    assertDetail(wide = false)
                }
            } finally {
                try {
                    setSize(originalOverride ?: "reset")
                    assertEquals(originalSize, device.executeShellCommand("wm size").trim())
                } finally {
                    runBlocking { store.update("移除窗口切换验收订阅") { it.copy(subscriptions = it.subscriptions - id) } }
                }
            }
        }
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun listAndDetailsRemainUsableSideBySide() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.resources.configuration.screenWidthDp >= 840)
        val subscription = Subscription(id = newId(), name = "网易云音乐双栏验收", startDay = BeijingCalendar.today())
        val another = Subscription(id = newId(), name = "阅读双栏验收", startDay = subscription.startDay)
        val samples = listOf(subscription, another).associateBy(Subscription::id)
        LedgerStore.open(context).use { store ->
            runBlocking {
                store.update("登记双栏验收订阅") { it.copy(subscriptions = it.subscriptions + samples) }
            }
            try {
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    compose.openLibrary()
                    try {
                        compose.waitUntil(10_000) {
                            compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() &&
                                compose.onAllNodesWithText("选择订阅以查看详情").fetchSemanticsNodes().isNotEmpty()
                        }
                    } catch (timeout: ComposeTimeoutException) {
                        val window = context.resources.configuration
                        throw AssertionError("期望显示清单与空详情，窗口 " + window.screenWidthDp + "×" +
                            window.screenHeightDp + " dp，密度 " + window.densityDpi + "\n" +
                            compose.onRoot().printToString(maxDepth = 8), timeout)
                    }
                    compose.onNodeWithText("选择订阅以查看详情").assertIsDisplayed()
                    val list = compose.onNodeWithTag("subscription-directory")
                    val collapsedLeft = list.fetchSemanticsNode().boundsInRoot.left
                    compose.onNodeWithContentDescription("展开导航栏").performClick()
                    compose.onNodeWithContentDescription("收起导航栏").assertIsDisplayed()
                    assertTrue(list.fetchSemanticsNode().boundsInRoot.left > collapsedLeft)
                    scenario.recreate()
                    compose.onNodeWithContentDescription("收起导航栏").assertIsDisplayed()
                    compose.onNodeWithContentDescription("收起导航栏").performClick()
                    compose.onNodeWithContentDescription("展开导航栏").assertIsDisplayed()
                    assertEquals(collapsedLeft, list.fetchSemanticsNode().boundsInRoot.left, 1f)
                    list.performScrollToNode(hasText(subscription.name))
                    compose.onNodeWithText(subscription.name).performClick()
                    compose.waitUntil(10_000) { compose.onAllNodesWithText("记一笔").fetchSemanticsNodes().isNotEmpty() }
                    list.assertIsDisplayed()
                    compose.onNodeWithText("记一笔").assertIsDisplayed()
                    val brand = requireNotNull(BrandIcons.match(subscription.name))
                    assertEquals("neteasecloudmusic", brand)
                    assertTrue(BrandIcons.image(context, brand).width > 0)
                    val inList = hasAnyAncestor(hasTestTag("subscription-directory"))
                    for (selected in listOf(another, subscription)) {
                        val row = hasText(selected.name) and inList and hasClickAction()
                        list.performScrollToNode(row)
                        compose.onNode(row).performClick().assertIsSelected()
                        compose.onNode(hasText(selected.name) and !inList).assertIsDisplayed()
                    }
                    compose.onNodeWithContentDescription("关闭详情").performClick()
                    compose.onNodeWithText("选择订阅以查看详情").assertIsDisplayed()
                    val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
                    check(device.pressKeyCode(KeyEvent.KEYCODE_N, KeyEvent.META_CTRL_ON))
                    val editor = compose.onNode(hasText("订阅名称") and hasSetTextAction())
                    editor.performTextReplacement("未保存的修改")
                    fun hideSoftwareKeyboard() {
                        scenario.onActivity {
                            WindowCompat.getInsetsController(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.ime())
                        }
                        compose.waitUntil(10_000) {
                            var hidden = false
                            scenario.onActivity {
                                hidden = ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == false
                            }
                            hidden
                        }
                    }
                    hideSoftwareKeyboard()
                    editor.performKeyInput { pressKey(Key.Escape) }
                    compose.waitUntil(10_000) { compose.onAllNodesWithText("继续编辑").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("继续编辑").assertIsDisplayed().performClick()
                    hideSoftwareKeyboard()
                    editor.performKeyInput { pressKey(Key.Escape) }
                    compose.waitUntil(10_000) { compose.onAllNodesWithText("放弃").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("放弃").performClick()
                    compose.onNodeWithText("选择订阅以查看详情").assertIsDisplayed()
                }
            } finally {
                runBlocking { store.update("移除双栏验收订阅") { it.copy(subscriptions = it.subscriptions - samples.keys) } }
            }
        }
    }
}
