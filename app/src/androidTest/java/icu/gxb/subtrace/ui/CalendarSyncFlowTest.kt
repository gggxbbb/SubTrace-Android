package icu.gxb.subtrace.ui

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.platform.SubscriptionCalendar
import icu.gxb.subtrace.platform.newId
import icu.gxb.subtrace.platform.saveOpenedReminderCalendarDates
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test

class CalendarSyncFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun enablesChangesRemindersAndDisablesSystemCalendarThroughSettings() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeFalse("设备已启用 SubTrace 日历", SubscriptionCalendar.status(context).enabled)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.READ_CALENDAR)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.WRITE_CALENDAR)
        val original = SubscriptionCalendar.status(context)
        assertTrue(original.permitted && original.available)

        LedgerStore.open(context).use { store ->
            val ledger = runBlocking { store.awaitCompiled() }
            val ledgerId = ledger.facts.ledgerId.value
            val due = LocalDate.now(ledger.timezone).toEpochDay() + 4
            val item = Subscription(newId(), "日历同步验收 ${newId().take(6)}", startDay = due - 30, remindDays = emptyList())
            val payment = Payment(newId(), item.id, item.startDay, item.startDay, due, Money("30", "CNY"))
            try {
                runBlocking {
                    SubscriptionCalendar.setMinutes(context, setOf(0, 1440))
                    store.update("登记日历同步验收订阅") {
                        it.copy(subscriptions = it.subscriptions + (item.id to item), payments = it.payments + (payment.id to payment))
                    }
                }
                saveOpenedReminderCalendarDates(context, ledgerId, item.id, setOf(due - 10))
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.openLibrary()
                    openCalendarSettings()
                    val toggle = compose.onNodeWithText("同步到系统日历")
                    toggle.assertIsOff().performClick()
                    compose.onNodeWithText("开启日历同步").assertIsDisplayed()
                    compose.onNodeWithText("日程包含订阅名称、事项类型和时间", substring = true).assertIsDisplayed()
                    compose.onNodeWithText("其他拥有日历读取权限的应用可能读取这些信息", substring = true).assertIsDisplayed()
                    capture("calendar-sync-disclosure")
                    assertFalse(SubscriptionCalendar.status(context).enabled)
                    compose.onNodeWithText("取消").performClick()
                    toggle.assertIsOff().performClick()
                    compose.onNodeWithText("开启").performClick()
                    compose.waitUntil(20_000) {
                        SubscriptionCalendar.status(context).let { it.enabled && it.problem == null } && !processing()
                    }
                    toggle.assertIsOn()
                    capture("calendar-sync-settings")

                    compose.onNodeWithText("日历提醒").performClick()
                    compose.onNodeWithText("当时").assertIsOn().performClick()
                    compose.onNodeWithText("提前 1 天").assertIsOn()
                    compose.onNodeWithText("提前 3 天").assertIsOff().performClick()
                    compose.onNodeWithText("提前 7 天").assertIsOff().performClick()
                    capture("calendar-sync-reminders")
                    compose.onNodeWithText("保存").performClick()
                    compose.waitUntil(20_000) {
                        SubscriptionCalendar.status(context).let { it.minutes == setOf(1440, 4320, 10080) && it.problem == null } && !processing()
                    }
                    compose.onNodeWithText("提前 1 天、提前 3 天、提前 7 天").assertIsDisplayed()
                    compose.onNodeWithText("完成").performClick()
                    compose.onNodeWithContentDescription("返回").performClick()

                    compose.onNodeWithTag("subscription-directory").performScrollToNode(hasText(item.name) and hasClickAction())
                    compose.onNodeWithText(item.name).performClick()
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("系统日历同步").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("系统日历同步").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("添加到系统日历").assertDoesNotExist()
                    compose.onNodeWithText("检查旧日程").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithContentDescription("返回").performClick()

                    openCalendarSettings()
                    toggle.assertIsOn().performClick()
                    compose.onNodeWithText("关闭日历同步").assertIsDisplayed()
                    capture("calendar-sync-disable")
                    assertTrue(SubscriptionCalendar.status(context).enabled)
                    compose.onNodeWithText("取消").performClick()
                    toggle.assertIsOn().performClick()
                    compose.onNodeWithText("关闭并删除").performClick()
                    compose.waitUntil(20_000) { !SubscriptionCalendar.status(context).enabled && !processing() }
                    toggle.assertIsOff()
                    compose.onNodeWithText("完成").performClick()
                    compose.onNodeWithContentDescription("返回").performClick()
                    compose.onNodeWithTag("subscription-directory").performScrollToNode(hasText(item.name) and hasClickAction())
                    compose.onNodeWithText(item.name).performClick()
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("添加到系统日历").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("添加到系统日历").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("检查旧日程").performScrollTo().assertIsDisplayed()
                }
            } finally {
                saveOpenedReminderCalendarDates(context, ledgerId, item.id, emptySet())
                runBlocking {
                    SubscriptionCalendar.disable(context)
                    store.update("移除日历同步验收订阅") {
                        it.copy(subscriptions = it.subscriptions - item.id, payments = it.payments - payment.id)
                    }
                    SubscriptionCalendar.setMinutes(context, original.minutes)
                }
            }
        }
    }

    private fun openCalendarSettings() {
        compose.waitUntil(20_000) { compose.onAllNodesWithContentDescription("设置").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("设置").performClick()
        compose.onNodeWithText("系统日历").performScrollTo().performClick()
    }

    private fun processing() = compose.onAllNodesWithText("正在处理…").fetchSemanticsNodes().isNotEmpty()

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("calendarScreenshots") != "true") return
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(instrumentation.targetContext.cacheDir, "$name.png")
        check(UiDevice.getInstance(instrumentation).takeScreenshot(file))
    }
}
