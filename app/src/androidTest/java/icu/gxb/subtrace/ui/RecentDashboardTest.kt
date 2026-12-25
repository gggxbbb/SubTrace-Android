package icu.gxb.subtrace.ui

import android.Manifest
import android.os.Build
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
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
import icu.gxb.subtrace.platform.ReminderDevice
import icu.gxb.subtrace.platform.ReminderTiming
import icu.gxb.subtrace.platform.RenewalReminders
import icu.gxb.subtrace.platform.newId
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

internal fun ComposeTestRule.reviewCapture(name: String) {
    val profile = InstrumentationRegistry.getArguments().getString("reviewScreenshots") ?: return
    require(profile.matches(Regex("[A-Za-z0-9-]+")))
    waitForIdle()
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val file = File(instrumentation.targetContext.cacheDir, "review-$profile-$name.png")
    check(UiDevice.getInstance(instrumentation).takeScreenshot(file))
}

class RecentDashboardTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(30_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun topOfAgenda(count: Int) {
        val viewport = compose.onNodeWithTag("recent-body").getUnclippedBoundsInRoot()
        fun visible(matcher: SemanticsMatcher) {
            val bounds = compose.onNode(matcher).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("控件 $bounds 超出可视区域 $viewport", bounds.top >= viewport.top && bounds.bottom <= viewport.bottom)
        }
        if (count > 0) {
            visible(hasTestTag("pending-header") and hasText("待处理 · $count"))
            val header = compose.onNodeWithTag("pending-header").getUnclippedBoundsInRoot()
            val card = compose.onNodeWithTag("overview").getUnclippedBoundsInRoot()
            assertTrue("待处理入口遮挡概览", header.bottom <= card.top || header.left >= card.right || header.right <= card.left)
        }
        visible(hasText("查看概览"))
        compose.reviewCapture("overview-$count")
        compose.onNodeWithText("查看概览").performClick()
        await(hasTestTag("overview-average"))
        visible(hasTestTag("overview-average"))
        compose.reviewCapture("expanded-$count")
        compose.onNodeWithText("收起概览").performScrollTo().performClick()
    }

    @Test fun overviewAndPendingActionsStayReachableWhileFilteringDates() {
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        LedgerStore.open(context).use { store ->
            val ledger = runBlocking { store.awaitCompiled() }
            val timing = runBlocking { RenewalReminders.timing(context) }
            val today = LocalDate.now(ledger.timezone).toEpochDay()
            val owners = (0..10).map { index ->
                Subscription(newId(), if (index == 0) "年度通行证" else "会员 $index", startDay = today - 27,
                    remindDays = if (index == 0) emptyList() else listOf(7))
            }
            val payments = owners.mapIndexed { index, sub ->
                Payment(newId(), sub.id, today, sub.startDay, today + if (index == 0) 45 else 3,
                    if (index == 10) null else Money("30", "CNY"))
            }
            fun add(range: IntRange) = runBlocking {
                store.update("登记首页验收订阅") { state ->
                    state.copy(subscriptions = state.subscriptions + owners.slice(range).associateBy { it.id },
                        payments = state.payments + payments.slice(range).associateBy { it.id })
                }
                ReminderDevice.rebuild(context, store, 0L)
            }
            try {
                runBlocking { RenewalReminders.setTiming(context, ReminderTiming(LocalTime.MIDNIGHT, false)) }
                add(0..0)
                ActivityScenario.launch(MainActivity::class.java).use {
                    await(hasTestTag("recent-agenda"))
                    compose.onNode(hasText("近期") and hasClickAction()).assertIsSelected()
                    topOfAgenda(0)
                    val agenda = compose.onNodeWithTag("recent-agenda")
                    agenda.performScrollToNode(hasText("下一项"))
                    compose.onNodeWithText("下一项").assertIsDisplayed()
                    compose.onNode(hasText("近期") and hasClickAction()).performClick()
                    add(1..1)
                    await(hasText("待处理 · 1"))
                    topOfAgenda(1)
                    add(2..10)
                    await(hasText("待处理 · 10"))
                    topOfAgenda(10)
                    compose.onNodeWithText("今天").performScrollTo().performClick()
                    val empty = hasText("${dateText(today)} 暂无日程")
                    agenda.performScrollToNode(empty)
                    compose.onNode(empty).assertIsDisplayed()
                    compose.onNodeWithTag("pending-header").assertIsDisplayed()
                    compose.reviewCapture("filtered")
                    compose.onNode(hasText("近期") and hasClickAction()).performClick()
                    await(hasText("稍后提醒"))
                    compose.reviewCapture("pending")
                    compose.onNodeWithTag("pending-header").performClick()
                    agenda.performScrollToNode(empty)
                    compose.onNodeWithText("返回近期").performScrollTo().performClick()
                    compose.onNodeWithContentDescription("下个月").performScrollTo().performClick()
                    val next = LocalDate.ofEpochDay(today).plusMonths(1)
                    agenda.performScrollToNode(hasText("${next.monthValue} 月日程"))
                    compose.reviewCapture("month")
                    compose.onNodeWithText("今天").performScrollTo().performClick()
                    agenda.performScrollToNode(empty)
                    compose.onNode(empty).assertIsDisplayed()
                }
            } finally {
                runBlocking {
                    store.update("移除首页验收订阅") {
                        it.copy(subscriptions = it.subscriptions - owners.map { sub -> sub.id }.toSet(),
                            payments = it.payments - payments.map { payment -> payment.id }.toSet())
                    }
                    RenewalReminders.setTiming(context, timing)
                }
            }
        }
    }

    @Test fun calendarPagingAndMonthChangesKeepTheSelectedDateConsistent() {
        LedgerStore.open(context).use { store ->
            val date = LocalDate.now(runBlocking { store.awaitCompiled() }.timezone)
            val today = date.toEpochDay()
            val due = date.plusMonths(1).withDayOfMonth(6).toEpochDay()
            val item = Subscription(newId(), "跨月会员", startDay = today, remindDays = emptyList())
            val payment = Payment(newId(), item.id, today, today, due, Money("35", "CNY"))
            try {
                runBlocking {
                    store.update("登记跨月日程") {
                        it.copy(subscriptions = it.subscriptions + (item.id to item),
                            payments = it.payments + (payment.id to payment))
                    }
                }
                ActivityScenario.launch(MainActivity::class.java).use {
                    await(hasTestTag("recent-agenda"))
                    val agenda = compose.onNodeWithTag("recent-agenda")
                    val calendar = if (compose.onAllNodes(hasTestTag("recent-calendar-panel")).fetchSemanticsNodes().isEmpty()) {
                        agenda
                    } else compose.onNodeWithTag("recent-calendar-panel")
                    fun button(label: String) {
                        calendar.performScrollToNode(hasContentDescription(label))
                        compose.onNodeWithContentDescription(label).performScrollTo().performClick()
                    }
                    button("下个月")
                    val target = hasContentDescription("${dateText(due)}，1 项日程")
                    val bounds = compose.onNodeWithTag("agenda-calendar").getUnclippedBoundsInRoot()
                    val width = (bounds.right - bounds.left).value
                    if (width < maxOf(48f, 30f * context.resources.configuration.fontScale) * 7) {
                        button("下一页日期")
                        compose.onNode(target).assertExists()
                        button("上一页日期")
                        compose.onNode(target).assertDoesNotExist()
                        button("下一页日期")
                    } else {
                        for (day in "一二三四五六日") compose.onNodeWithText(day.toString()).assertExists()
                        compose.onNodeWithContentDescription("下一页日期").assertDoesNotExist()
                    }
                    compose.onNode(target).performScrollTo().assertIsDisplayed()
                    compose.reviewCapture("calendar")
                    compose.onNode(target).performClick()
                    agenda.performScrollToNode(hasText("跨月会员"))
                    compose.onNodeWithText("当日日程").assertExists()
                    compose.onNodeWithText("返回近期").assertExists()
                    compose.reviewCapture("date-selected")
                    button("上个月")
                    agenda.performScrollToNode(hasText("该月暂无日程"))
                    compose.onNodeWithText("${date.monthValue} 月日程").assertExists()
                    compose.onNodeWithText("当日日程").assertDoesNotExist()
                    compose.reviewCapture("month-back")
                }
            } finally {
                runBlocking {
                    store.update("移除跨月日程") {
                        it.copy(subscriptions = it.subscriptions - item.id, payments = it.payments - payment.id)
                    }
                }
            }
        }
    }

    @Test fun monthShortcutKeepsPreviousReportAndSelectedAgendaDate() {
        LedgerStore.open(context).use { store ->
            val date = LocalDate.now(runBlocking { store.awaitCompiled() }.timezone)
            val start = date.withDayOfMonth(1)
            val prior = start.minusMonths(1)
            val days = prior.lengthOfMonth()
            val item = Subscription(newId(), "预付年卡", startDay = prior.toEpochDay(), remindDays = emptyList())
            val rows = listOf(
                Payment(newId(), item.id, item.startDay, item.startDay, start.toEpochDay(), Money(days.toString(), "CNY")),
                Payment(newId(), item.id, start.toEpochDay(), start.toEpochDay(), start.plusDays(4L * days).toEpochDay(),
                    Money((2 * days).toString(), "CNY")),
            )
            val original = runBlocking { store.awaitState().presentation.reports }
            try {
                runBlocking {
                    store.update("登记同期报表验收订阅") {
                        it.copy(subscriptions = it.subscriptions + (item.id to item),
                            payments = it.payments + rows.associateBy { row -> row.id },
                            presentation = it.presentation.copy(reports = icu.gxb.subtrace.domain.ReportPreferences()))
                    }
                }
                ActivityScenario.launch(MainActivity::class.java).use { activity ->
                    await(hasText("查看本月报表"))
                    compose.onNodeWithText("今天").performScrollTo().performClick()
                    compose.onNode(hasText("报表") and hasClickAction()).performClick()
                    await(hasText("按月"))
                    val priorDays = if (date.dayOfMonth == date.lengthOfMonth()) days else minOf(date.dayOfMonth, days)
                    val expected = (50 * date.dayOfMonth).toBigDecimal()
                        .divide(priorDays.toBigDecimal(), 2, java.math.RoundingMode.HALF_UP) - 100.toBigDecimal()
                    val cost = hasText("${expected.toPlainString()}%") and hasText("较上期同期")
                    val report = compose.onNode(hasScrollAction())
                    report.performScrollToNode(cost)
                    compose.onNode(cost).assertIsDisplayed()
                    compose.reviewCapture("amortized")
                    val paid = hasText("实付") and hasClickAction()
                    report.performScrollToNode(paid)
                    compose.onNode(paid).performClick()
                    val increase = hasText("+100.00%") and hasText("较上期同期")
                    report.performScrollToNode(increase)
                    compose.onNode(increase).assertIsDisplayed()
                    compose.reviewCapture("paid")
                    report.performScrollToNode(hasContentDescription("上一月"))
                    compose.onNodeWithContentDescription("上一月").performClick()
                    val oldMonth = "${prior.year} 年 ${prior.monthValue} 月"
                    await(hasText(oldMonth))
                    compose.onNode(hasText("近期") and hasClickAction()).performClick()
                    await(hasText("查看本月报表"))
                    val shortcut = compose.onNodeWithText("查看本月报表").performScrollTo()
                    val position = shortcut.getUnclippedBoundsInRoot()
                    shortcut.performClick()
                    await(hasText("${dateText(start.toEpochDay())} 至 ${dateText(date.toEpochDay())}"))
                    compose.onNode(hasText("摊销") and hasClickAction()).assertIsSelected()
                    compose.reviewCapture("current-month")
                    compose.onNodeWithContentDescription("返回").performClick()
                    await(hasText("查看本月报表"))
                    assertEquals(position, shortcut.getUnclippedBoundsInRoot())
                    compose.onNodeWithText("返回近期").assertExists()
                    activity.recreate()
                    await(hasText("返回近期"))
                    compose.onNode(hasText("报表") and hasClickAction()).performClick()
                    await(hasText(oldMonth))
                    compose.onNode(paid).assertIsSelected()
                    compose.reviewCapture("previous-month")
                }
            } finally {
                runBlocking {
                    store.update("移除同期报表验收订阅") {
                        it.copy(subscriptions = it.subscriptions - item.id,
                            payments = it.payments - rows.map { row -> row.id }.toSet(),
                            presentation = it.presentation.copy(reports = original))
                    }
                }
            }
        }
    }
}
