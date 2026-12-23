package icu.gxb.subtrace.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.BusinessSettings
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.platform.RenewalReminders
import icu.gxb.subtrace.platform.newId
import icu.gxb.subtrace.platform.rememberBusinessDay
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

class BusinessDayUiTest {
    @get:Rule val compose = createComposeRule()
    private val december31 = LocalDate.of(2026, 12, 31).toEpochDay()

    @Test
    fun businessTimezoneSelectionPersistsAndUpdatesTheCurrentBusinessDay() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            val original = runBlocking { store.awaitState().businessSettings }
            try {
                runBlocking { store.update("时区验证初始化") { it.copy(businessSettings = BusinessSettings("Pacific/Kiritimati")) } }
                compose.setContent {
                    val state by store.state.collectAsStateWithLifecycle(initialValue = LedgerState())
                    val scope = rememberCoroutineScope()
                    val actions = remember { LedgerActions(store, scope, SnackbarHostState()) {} }
                    androidx.compose.foundation.layout.Column {
                        BusinessTimezoneSetting(state, actions)
                        androidx.compose.material3.Text("今日 ${dateText(rememberBusinessDay(state.businessSettings.zone))}")
                    }
                }
                awaitText("Pacific/Kiritimati")
                compose.onNodeWithText("业务时区").performClick()
                compose.onNodeWithText("搜索时区").performTextInput("America/Adak")
                compose.onNode(hasText("America/Adak") and !hasSetTextAction()).performClick()
                awaitText("今日 ${dateText(LocalDate.now(ZoneId.of("America/Adak")).toEpochDay())}")
                org.junit.Assert.assertEquals(BusinessSettings("America/Adak"), runBlocking { store.awaitState().businessSettings })
            } finally {
                runBlocking { store.update("恢复原业务时区") { it.copy(businessSettings = original) } }
            }
        }
    }

    @Test
    fun directoryAndSummaryUpdateWhileTheSamePageIsOpen() {
        val day = mutableLongStateOf(december31)
        val sub = Subscription(newId(), "视频会员", startDay = december31)
        val payment = Payment(newId(), sub.id, december31, december31, december31 + 1, Money("10", "CNY"))
        val state = LedgerState(subscriptions = mapOf(sub.id to sub), payments = mapOf(payment.id to payment))
        val compiled = compileUiFixture(state)
        compose.setContent { SubscriptionList(compiled, day.longValue) {} }
        fun assertStatus(status: String, summary: String) {
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasTestTag("subscription-row") and hasText("视频会员") and hasText(status))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            val current = recentAgenda(compiled, day.longValue)
            org.junit.Assert.assertEquals(summary, summaryLines(current.overview, day.longValue).first().text)
            org.junit.Assert.assertEquals(sub.id, current.days.getValue(december31 + 1).single().subscription.id)
        }
        assertStatus("1 天后到期 · 2027-01-01", "视频会员明天到期，续费后请登记")
        compose.runOnIdle { day.longValue = december31 + 1 }
        assertStatus("今天已到期", "视频会员今天已到期，续费后请登记")
        compose.runOnIdle { day.longValue = december31 + 2 }
        assertStatus("已到期 · 2027-01-01", "视频会员已于 2027-01-01 到期，续费后请登记")
        compose.onNodeWithText("14 天内到期 0").assertDoesNotExist()
    }

    @Test
    fun dateOnlyReportShowsTheServiceDates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sub = Subscription(newId(), "阅读年卡", startDay = december31 - 20)
        val period = Payment(newId(), sub.id, null, december31 - 20, december31 + 10, onlyExpiry = true)
        val ledger = LedgerState(subscriptions = mapOf(sub.id to sub), payments = mapOf(period.id to period))
        val compiled = compileUiFixture(ledger)
        LedgerStore.open(context).use { store ->
            compose.setContent {
                val scope = rememberCoroutineScope()
                val actions = remember { LedgerActions(store, scope, SnackbarHostState()) { RenewalReminders.scanSoon(context) } }
                ReportScreen(ledger, compiled, actions, december31) {}
            }
            awaitText("未知权益或费用")
            compose.onNodeWithText("已记录实付").assertDoesNotExist()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("金额未知").fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("阅读年卡"))
            compose.onNodeWithText("2027-01-10 到期").assertIsDisplayed()
        }
    }

    @Test
    fun currentReportFollowsTheCalendarAndUserSelectedPeriodStaysSelected() {
        val day = mutableLongStateOf(december31)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            val ledger = runBlocking { store.state.first() }
            val compiled = runBlocking { store.awaitCompiled() }
            compose.setContent {
                val scope = rememberCoroutineScope()
                val actions = remember { LedgerActions(store, scope, SnackbarHostState()) { RenewalReminders.scanSoon(context) } }
                ReportScreen(ledger, compiled, actions, day.longValue) {}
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
