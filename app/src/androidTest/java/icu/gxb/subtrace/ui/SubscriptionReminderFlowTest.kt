package icu.gxb.subtrace.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.CalendarContract
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.platform.ReminderDevice
import icu.gxb.subtrace.platform.ReminderTiming
import icu.gxb.subtrace.platform.RenewalReminders
import icu.gxb.subtrace.platform.importantReminderMoments
import icu.gxb.subtrace.platform.newId
import icu.gxb.subtrace.platform.openedReminderCalendarDates
import icu.gxb.subtrace.platform.reminderCalendarIntent
import icu.gxb.subtrace.platform.reminderMoment
import icu.gxb.subtrace.platform.saveOpenedReminderCalendarDates
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import androidx.test.uiautomator.UiDevice

class SubscriptionReminderFlowTest {
    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("reminderScreenshots") != "true") return
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(instrumentation.targetContext.cacheDir, "$name.png")
        check(UiDevice.getInstance(instrumentation).takeScreenshot(file))
    }

    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun importantReminderRequiresConfirmationAndCalendarUsesGenericTitle() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        LedgerStore.open(context).use { store ->
            val ledger = runBlocking { store.awaitCompiled() }
            val ledgerId = ledger.facts.ledgerId.value
            val today = LocalDate.now(ledger.timezone).toEpochDay()
            val due = today + 4
            val item = Subscription(newId(), "重要提醒验收 ${newId().take(6)}", startDay = due - 30, remindDays = emptyList())
            val payment = Payment(newId(), item.id, item.startDay, item.startDay, due, Money("30", "CNY"))
            runBlocking {
                store.update("登记提醒验收订阅") {
                    it.copy(subscriptions = it.subscriptions + (item.id to item), payments = it.payments + (payment.id to payment))
                }
            }
            try {
                saveOpenedReminderCalendarDates(context, ledgerId, item.id, setOf(due - 10))
                val state = runBlocking { store.awaitState() }
                val morning = ReminderTiming.from(state.reminderPolicy).time
                val options = ReminderDevice.options(context)
                val moments = importantReminderMoments(due, morning, options, ledger.timezone)
                val start = reminderMoment(due - 1, morning, ledger.timezone)
                val intent = reminderCalendarIntent(start.toInstant())
                assertEquals(Intent.ACTION_INSERT, intent.action)
                assertEquals(CalendarContract.Events.CONTENT_URI, intent.data)
                assertEquals("核对订阅", intent.getStringExtra(CalendarContract.Events.TITLE))
                assertEquals(start.toInstant().toEpochMilli(), intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L))
                assertFalse(intent.getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true))
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.waitUntil(20_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag("subscription-directory").performScrollToNode(hasText(item.name) and hasClickAction())
                    compose.onNodeWithText(item.name).performClick()
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("重要提醒").fetchSemanticsNodes().isNotEmpty() }
                    val important = compose.onNodeWithText("重要提醒")
                    important.performScrollTo().assertIsOff().performClick()
                    compose.onNodeWithText("开启重要提醒").assertIsDisplayed()
                    for (moment in moments) compose.onNode(hasAnyAncestor(isDialog()) and
                        hasText(reminderMomentText(moment), substring = true)).assertIsDisplayed()
                    capture("important")
                    assertFalse(ReminderDevice.isImportant(context, ledgerId, item.id))
                    compose.onNodeWithText("取消").performClick()
                    important.assertIsOff().performClick()
                    compose.onNodeWithText("开启").performClick()
                    compose.waitUntil(10_000) { ReminderDevice.isImportant(context, ledgerId, item.id) }
                    important.assertIsOn()
                    val calendar = compose.onNodeWithText("添加到系统日历")
                    calendar.performScrollTo().performClick()
                    compose.onNodeWithText("核对订阅", substring = true).assertIsDisplayed()
                    compose.onNodeWithText("打开日历").assertIsDisplayed()
                    capture("calendar")
                    compose.onNodeWithText("取消").performClick()
                    compose.onNodeWithText("检查旧日程").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("曾为以下事项日期打开过系统日历：${dateText(due - 10)}", substring = true).performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("已检查").performScrollTo().performClick()
                    assertTrue(openedReminderCalendarDates(context, ledgerId, item.id).isEmpty())
                    important.performScrollTo().performClick()
                    compose.waitUntil(10_000) { !ReminderDevice.isImportant(context, ledgerId, item.id) }
                    important.assertIsOff()
                    assertEquals(state, runBlocking { store.awaitState() })
                }
            } finally {
                saveOpenedReminderCalendarDates(context, ledgerId, item.id, emptySet())
                ReminderDevice.setImportant(context, ledgerId, item.id, false)
                runBlocking { store.update("移除提醒验收订阅") {
                    it.copy(subscriptions = it.subscriptions - item.id, payments = it.payments - payment.id)
                } }
            }
        }
    }

    @Test
    fun pendingRemindersCanBeSnoozedAndClosedWithoutEditingTheLedger() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        LedgerStore.open(context).use { store ->
            val ledger = runBlocking { store.awaitCompiled() }
            val ledgerId = ledger.facts.ledgerId.value
            val originalTiming = runBlocking { RenewalReminders.timing(context) }
            val today = LocalDate.now(ledger.timezone).toEpochDay()
            val due = today + 3
            val first = Subscription(newId(), "稍后提醒验收", startDay = due - 30, remindDays = listOf(7))
            val second = Subscription(newId(), "本期关闭验收", startDay = due - 30, remindDays = listOf(7))
            val ids = setOf(first.id, second.id)
            val payments = listOf(first, second).map { item -> Payment(newId(), item.id, item.startDay, item.startDay, due, Money("30", "CNY")) }
            runBlocking {
                RenewalReminders.setTiming(context, ReminderTiming(LocalTime.MIDNIGHT, false))
                store.update("登记待处理提醒验收订阅") {
                    it.copy(subscriptions = it.subscriptions + listOf(first, second).associateBy(Subscription::id),
                        payments = it.payments + payments.associateBy(Payment::id))
                }
            }
            try {
                val state = runBlocking { store.awaitState() }
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.waitUntil(20_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNode(hasClickAction() and hasText("近期")).performClick()
                    compose.waitUntil(30_000) {
                        ReminderDevice.pending(context, ledgerId).map { it.subscriptionId }.containsAll(ids)
                    }
                    compose.waitUntil(15_000) { compose.onAllNodesWithTag("recent-agenda").fetchSemanticsNodes().isNotEmpty() }
                    compose.waitUntil(15_000) { compose.onAllNodesWithText("待处理").fetchSemanticsNodes().isNotEmpty() }
                    val cards = ReminderDevice.pending(context, ledgerId).filter { it.subscriptionId in ids }.associateBy { it.subscriptionId }
                    val firstTag = "reminder-pending-${cards.getValue(first.id).key}"
                    val secondTag = "reminder-pending-${cards.getValue(second.id).key}"
                    val list = compose.onNodeWithTag("recent-agenda")
                    list.performScrollToNode(hasTestTag(firstTag))
                    capture("pending")
                    compose.onNode(hasText("稍后提醒") and hasAnyAncestor(hasTestTag(firstTag))).performClick()
                    capture("snooze")
                    compose.onNodeWithText("30 分钟后").performClick()
                    compose.waitUntil(10_000) { ReminderDevice.pending(context, ledgerId).none { it.subscriptionId == first.id } }
                    list.performScrollToNode(hasTestTag(secondTag))
                    compose.onNode(hasText("本期不再提醒") and hasAnyAncestor(hasTestTag(secondTag))).performClick()
                    compose.onNodeWithText("确认关闭").performClick()
                    compose.waitUntil(10_000) { ReminderDevice.pending(context, ledgerId).none { it.subscriptionId in ids } }
                    assertEquals(state, runBlocking { store.awaitState() })
                }
            } finally {
                runBlocking {
                    store.update("移除待处理提醒验收订阅") {
                        it.copy(subscriptions = it.subscriptions - ids, payments = it.payments - payments.map(Payment::id).toSet())
                    }
                    RenewalReminders.setTiming(context, originalTiming)
                }
            }
        }
    }
}
