package icu.gxb.subtrace.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.platform.matchesReminder
import icu.gxb.subtrace.platform.newId
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class RecentAgendaTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun selectingDateAndOpeningRenewalLeaveTheLedgerIntact() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            val today = LocalDate.now(runBlocking { store.awaitCompiled() }.timezone).toEpochDay()
            val due = today + 1
            val item = Subscription(newId(), "日历验收 ${newId().take(6)}", startDay = due - 30)
            val payment = Payment(newId(), item.id, item.startDay, item.startDay, due, Money("30", "CNY"))
            runBlocking {
                store.update("登记日历验收会员") {
                    it.copy(subscriptions = it.subscriptions + (item.id to item), payments = it.payments + (payment.id to payment))
                }
            }
            try {
                val ledger = runBlocking { store.awaitCompiled() }
                val events = recentAgenda(ledger, today).days.getValue(due)
                val route = requireNotNull(events.single { it.subscription.id == item.id }.action)
                assertTrue(ledger.matchesReminder(item.id, due, route.renewalProof))
                val snapshot = runBlocking { store.snapshot.first() }
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.waitUntil(20_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNode(hasClickAction() and hasText("近期")).performClick()
                    compose.waitUntil(20_000) { compose.onAllNodesWithTag("recent-agenda").fetchSemanticsNodes().isNotEmpty() }
                    val date = LocalDate.ofEpochDay(today)
                    if (compose.onAllNodesWithContentDescription("下个月").fetchSemanticsNodes().isEmpty()) {
                        compose.onNodeWithText("${date.year} 年 ${date.monthValue} 月").performClick()
                    }
                    if (date.month != LocalDate.ofEpochDay(due).month) {
                        compose.onNodeWithContentDescription("下个月").performClick()
                    }
                    val selectedDate = compose.onNodeWithContentDescription("${dateText(due)}，${events.size} 项日程")
                    selectedDate.performClick()
                    selectedDate.assertIsSelected().assertIsDisplayed()
                    val list = compose.onNodeWithTag("recent-agenda")
                    list.performScrollToNode(hasText(item.name))
                    compose.onNodeWithText(item.name).assertIsDisplayed()
                    compose.onNodeWithText("登记续费").performClick()
                    compose.waitUntil(15_000) { compose.onAllNodesWithText("付款日期").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNode(hasText("服务开始日期") and hasText(dateText(due))).assertExists()
                    compose.onNodeWithContentDescription("返回").performClick()
                    compose.waitUntil(15_000) { compose.onAllNodesWithText("显示全部").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("显示全部").performClick()
                    assertEquals(snapshot, runBlocking { store.snapshot.first() })
                }
            } finally {
                runBlocking { store.update("移除日历验收会员") {
                    it.copy(subscriptions = it.subscriptions - item.id, payments = it.payments - payment.id)
                } }
            }
        }
    }
}
