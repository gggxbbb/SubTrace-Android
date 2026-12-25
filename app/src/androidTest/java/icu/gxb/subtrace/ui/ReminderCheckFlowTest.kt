package icu.gxb.subtrace.ui

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.platform.ReminderDevice
import icu.gxb.subtrace.platform.ReminderDiagnostics
import icu.gxb.subtrace.platform.ReminderTestKind
import icu.gxb.subtrace.platform.RenewalReminders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ReminderCheckFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun reminderCheckPersistsQuietSettingAndPublishesAndConfirmsRealChannelNotification() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val original = ReminderDevice.options(context)
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("设置").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("设置").performClick()
            compose.onNodeWithText("准时提醒").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("第二次提醒时间").performScrollTo().assertIsDisplayed()
            compose.reviewCapture("notification-settings")
            compose.onNodeWithText("静默时间").performScrollTo().performClick()
            compose.waitUntil(5_000) { ReminderDevice.options(context).quiet != original.quiet }
            compose.onNodeWithText("静默时间").performScrollTo().performClick()
            compose.waitUntil(5_000) { ReminderDevice.options(context) == original }
            compose.onNodeWithText("检查提醒").performScrollTo().performClick()
            compose.onNodeWithText("应用通知").assertIsDisplayed()
            compose.onNodeWithText("静默时间").assertDoesNotExist()
            compose.reviewCapture("reminder-diagnostics")

            val channel = RenewalReminders.IMPORTANT_CHANNEL_ID
            compose.onNodeWithTag("reminder_test_channel_$channel").performScrollTo().performClick()
            val previousId = ReminderDiagnostics.result(context, ReminderTestKind.IMMEDIATE)?.id
            compose.onNodeWithText("发送测试通知").performScrollTo().performClick()
            compose.reviewCapture("notification-test")
            compose.waitUntil(5_000) {
                ReminderDiagnostics.result(context, ReminderTestKind.IMMEDIATE)?.let { it.id != previousId && it.publishedAt != null } == true
            }
            val result = requireNotNull(ReminderDiagnostics.result(context, ReminderTestKind.IMMEDIATE))
            assertEquals(channel, result.channelId)
            assertNotNull(result.triggeredAt)
            assertTrue(requireNotNull(result.triggeredAt) >= result.plannedAt)
            assertTrue(requireNotNull(result.publishedAt) >= requireNotNull(result.triggeredAt))
            assertNull(result.confirmedAt)
            val notification = manager.activeNotifications.single {
                it.notification.extras.getCharSequence(Notification.EXTRA_TITLE) == "提醒通知测试"
            }.notification
            assertEquals(channel, notification.channelId)
            notification.actions.single { it.title == "确认已收到" }.actionIntent.send()
            compose.waitUntil(5_000) {
                ReminderDiagnostics.result(context, ReminderTestKind.IMMEDIATE)?.confirmedAt != null
            }
            val confirmed = requireNotNull(ReminderDiagnostics.result(context, ReminderTestKind.IMMEDIATE))
            assertEquals(result.id, confirmed.id)
            assertTrue(requireNotNull(confirmed.confirmedAt) >= requireNotNull(confirmed.publishedAt))
            compose.waitUntil(5_000) {
                manager.activeNotifications.none { it.notification.extras.getCharSequence(Notification.EXTRA_TITLE) == "提醒通知测试" }
            }
        } finally {
            ReminderDevice.updateOptions(context, original)
        }
    }
}
