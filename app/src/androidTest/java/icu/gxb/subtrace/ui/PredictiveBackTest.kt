package icu.gxb.subtrace.ui

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.BackEventCompat
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import icu.gxb.subtrace.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class PredictiveBackTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun appBackDispatcherCancelsAndCompletesPredictiveNavigation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.openLibrary()
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("新建订阅").performClick()
            val back = compose.onNodeWithContentDescription("返回")
            back.assertIsDisplayed()
            fun dispatch(cancel: Boolean) {
                scenario.onActivity { activity ->
                    val dispatcher = activity.onBackPressedDispatcher
                    dispatcher.dispatchOnBackStarted(BackEventCompat(1f, 400f, 0f, BackEventCompat.EDGE_LEFT))
                    dispatcher.dispatchOnBackProgressed(BackEventCompat(180f, 400f, 0.65f, BackEventCompat.EDGE_LEFT))
                    if (cancel) dispatcher.dispatchOnBackCancelled() else dispatcher.onBackPressed()
                }
            }
            dispatch(cancel = true)
            back.assertIsDisplayed()
            dispatch(cancel = false)
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("返回").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag("subscription-directory").assertIsDisplayed()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 34)
    fun cancellingAndCompletingEdgeBackPreservesTheExpectedPage() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("edgeBackCheck") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        assertEquals("2", device.executeShellCommand("settings get secure navigation_mode").trim())
        val automation = instrumentation.uiAutomation
        fun edgeGesture(cancel: Boolean) {
            val start = SystemClock.uptimeMillis()
            val y = device.displayHeight * .48f
            fun send(action: Int, x: Float) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try {
                    assertTrue(automation.injectInputEvent(event, true))
                } finally {
                    event.recycle()
                }
            }
            send(MotionEvent.ACTION_DOWN, 1f)
            val distance = device.displayWidth * .4f
            for (step in 1..12) {
                SystemClock.sleep(16)
                send(MotionEvent.ACTION_MOVE, distance * step / 12)
            }
            send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, distance)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.openLibrary()
            val directory = compose.onNodeWithTag("subscription-directory")
            val back = compose.onNodeWithContentDescription("返回")
            val discardTitle = "放弃未保存的更改？"
            val discardWarning = compose.onNodeWithText(discardTitle)
            fun waitForNode(matcher: SemanticsMatcher) {
                compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
            }
            fun waitForDirectory() {
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
                directory.assertIsDisplayed()
            }
            fun waitForDiscardWarning() {
                compose.waitUntil(5_000) { compose.onAllNodesWithText(discardTitle).fetchSemanticsNodes().isNotEmpty() }
                discardWarning.assertIsDisplayed()
            }
            fun editField(label: String, value: String) {
                val input = hasText(label) and hasSetTextAction()
                waitForNode(input)
                compose.onNode(input).performScrollTo().performTextInput(value)
                scenario.onActivity { activity ->
                    WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                        .hide(WindowInsetsCompat.Type.ime())
                }
                compose.waitUntil(5_000) {
                    var keyboardVisible = false
                    scenario.onActivity { activity ->
                        keyboardVisible = ViewCompat.getRootWindowInsets(activity.window.decorView)
                            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
                    }
                    !keyboardVisible
                }
            }
            fun assertDirtyFormGuardsEdgeGesture(label: String, value: String) {
                editField(label, value)
                val field = compose.onNode(hasText(value) and hasSetTextAction())
                field.performScrollTo().assertIsDisplayed()
                edgeGesture(cancel = true)
                device.waitForIdle()
                discardWarning.assertDoesNotExist()
                edgeGesture(cancel = false)
                waitForDiscardWarning()
                compose.onNodeWithText("继续编辑").performClick()
                field.performScrollTo().assertIsDisplayed()
                device.waitForIdle()
                device.executeShellCommand("input keyevent KEYCODE_BACK")
                waitForDiscardWarning()
                compose.onNodeWithText("放弃").assertIsDisplayed().performClick()
                discardWarning.assertDoesNotExist()
            }

            waitForDirectory()
            compose.onNodeWithContentDescription("设置").performClick()
            back.assertIsDisplayed()
            edgeGesture(cancel = true)
            device.waitForIdle()
            back.assertIsDisplayed()
            edgeGesture(cancel = false)
            waitForDirectory()
            back.assertDoesNotExist()

            val newSubscription = compose.onNodeWithContentDescription("新建订阅")
            newSubscription.performClick()
            edgeGesture(cancel = true)
            device.waitForIdle()
            back.assertIsDisplayed()
            edgeGesture(cancel = false)
            waitForDirectory()
            discardWarning.assertDoesNotExist()

            newSubscription.performClick()
            assertDirtyFormGuardsEdgeGesture("订阅名称", "未保存的订阅")
            waitForDirectory()

            val subscriptionName = "边缘手势验收 ${SystemClock.uptimeMillis()}"
            newSubscription.performClick()
            editField("订阅名称", subscriptionName)
            compose.onNodeWithText("一个月").performScrollTo().performClick()
            compose.onNodeWithText("保存").assertIsDisplayed().performClick()
            waitForDirectory()
            val subscription = hasText(subscriptionName) and hasClickAction()
            directory.performScrollToNode(subscription)
            compose.onNode(subscription).performClick()
            val paymentButton = hasText("记一笔") and hasClickAction()
            val amountLabel = "本次实付（可留空）"
            val addPayment = compose.onNode(paymentButton)
            addPayment.performScrollTo().performClick()
            waitForNode(hasText(amountLabel) and hasSetTextAction())
            edgeGesture(cancel = false)
            waitForNode(paymentButton)
            addPayment.performScrollTo().assertIsDisplayed()
            discardWarning.assertDoesNotExist()
            addPayment.performClick()
            assertDirtyFormGuardsEdgeGesture(amountLabel, "12.34")
            waitForNode(paymentButton)
            addPayment.performScrollTo().assertIsDisplayed()
            edgeGesture(cancel = false)
            compose.waitUntil(15_000) { compose.onAllNodes(paymentButton).fetchSemanticsNodes().isEmpty() }
            waitForDirectory()

            compose.onNode(hasText("联合会员") and hasClickAction()).performClick()
            val newBundle = compose.onNode(createBundleAction)
            newBundle.performClick()
            waitForNode(hasText("联合会员名称") and hasSetTextAction())
            edgeGesture(cancel = false)
            device.waitForIdle()
            newBundle.assertIsDisplayed()
            discardWarning.assertDoesNotExist()
            newBundle.performClick()
            assertDirtyFormGuardsEdgeGesture("联合会员名称", "未保存的联合会员")
            newBundle.assertIsDisplayed()
        }
    }
}
