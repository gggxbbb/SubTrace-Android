package icu.gxb.subtrace.ui

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("设置").performClick()
            val back = compose.onNodeWithContentDescription("返回")
            back.assertIsDisplayed()
            edgeGesture(cancel = true)
            device.waitForIdle()
            back.assertIsDisplayed()
            edgeGesture(cancel = false)
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("subscription-directory").assertIsDisplayed()
            back.assertDoesNotExist()
        }
    }
}
