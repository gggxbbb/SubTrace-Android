package icu.gxb.subtrace.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.platform.RenewalReminders
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

class BusinessDayUiTest {
    @get:Rule val compose = createComposeRule()
    private val december31 = LocalDate.of(2026, 12, 31).toEpochDay()

    @Test
    fun directoryAndSummaryUpdateWhileTheSamePageIsOpen() {
        val day = mutableLongStateOf(december31)
        val sub = Subscription("video", "视频会员", startDay = december31)
        val payment = Payment("paid", sub.id, december31, december31, december31 + 1, Money("10", "CNY"))
        val state = LedgerState(subscriptions = mapOf(sub.id to sub), payments = mapOf(payment.id to payment))
        compose.setContent { SubscriptionList(state, day.longValue) {} }
        awaitText("视频会员明天到期，续费后请登记")
        compose.runOnIdle { day.longValue = december31 + 1 }
        awaitText("视频会员今天已到期，续费后请登记")
        compose.runOnIdle { day.longValue = december31 + 2 }
        awaitText("视频会员已于 2027-01-01 到期，续费后请登记")
        compose.onNodeWithText("14 天内到期 0").assertDoesNotExist()
    }

    @Test
    fun dateOnlyReportShowsTheServiceDates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sub = Subscription("reading", "阅读年卡", startDay = december31 - 20)
        val period = Payment("period", sub.id, december31 - 20, december31 - 20, december31 + 10)
        val ledger = LedgerState(subscriptions = mapOf(sub.id to sub), payments = mapOf(period.id to period))
        LedgerStore.open(context).use { store ->
            compose.setContent {
                val scope = rememberCoroutineScope()
                val actions = remember { LedgerActions(store, scope, SnackbarHostState()) { RenewalReminders.scanSoon(context) } }
                ReportScreen(ledger, actions, december31) {}
            }
            awaitText("本期间没有已记录的支出")
            compose.onNodeWithText("已记录实付").assertDoesNotExist()
            compose.onNodeWithText("¥0.00", substring = true).assertDoesNotExist()
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("阅读年卡"))
            compose.onNodeWithText("2026-12-11 至 2027-01-10").assertIsDisplayed()
        }
    }

    @Test
    fun currentReportFollowsTheCalendarAndUserSelectedPeriodStaysSelected() {
        val day = mutableLongStateOf(december31)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            val ledger = runBlocking { store.state.first() }
            compose.setContent {
                val scope = rememberCoroutineScope()
                val actions = remember { LedgerActions(store, scope, SnackbarHostState()) { RenewalReminders.scanSoon(context) } }
                ReportScreen(ledger, actions, day.longValue) {}
            }
            awaitText("2026 年 12 月")
            compose.runOnIdle { day.longValue = december31 + 1 }
            awaitText("2027 年 1 月")
            compose.onNodeWithText("按年").performClick()
            awaitText("2027 年")
            compose.runOnIdle { day.longValue = LocalDate.of(2028, 1, 1).toEpochDay() }
            awaitText("2028 年")
            compose.onNodeWithContentDescription("上一年").performClick()
            compose.runOnIdle { day.longValue = LocalDate.of(2029, 1, 1).toEpochDay() }
            awaitText("2027 年")
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).assertIsDisplayed()
    }
}
