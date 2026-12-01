package icu.gxb.subtrace.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.printToString
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.PaymentSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class SubscriptionFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun firstPaymentUsesStandardPriceAndListRemembersChosenLayout() {
        val name = "首笔验收 ${UUID.randomUUID().toString().take(8)}"
        compose.waitUntil(timeoutMillis = 35_000) {
            compose.onAllNodesWithContentDescription("新建订阅").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("新建订阅").performClick()
        enterText("订阅名称", name)
        enterText("标准价（可留空）", "29.00")
        clickText("同时登记首笔付费")
        waitFor("采用标准价")
        clickText("付款来源")
        clickText("活动价")
        compose.onNodeWithText("保存").performScrollTo().performClick()
        val directory = compose.onNodeWithTag("subscription-directory")
        compose.waitUntil(timeoutMillis = 35_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
        directory.performScrollToNode(hasText("搜索订阅"))
        compose.onNodeWithText("搜索订阅").performTextInput(name)
        val toCards = compose.onAllNodes(hasText("切换为卡片")).fetchSemanticsNodes().isNotEmpty()
        clickText(if (toCards) "切换为卡片" else "切换为清单")
        compose.activityRule.scenario.recreate()
        val reverse = if (toCards) "切换为清单" else "切换为卡片"
        directory.performScrollToNode(hasText(reverse))
        waitFor(reverse)
        val subscriptionResult = hasText(name) and hasClickAction() and !hasSetTextAction()
        directory.performScrollToNode(subscriptionResult)
        visibleNode(name, subscriptionResult).performClick()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        runBlocking {
            LedgerStore.open(context).use { store ->
                val ledger = store.state.first()
                val subscription = ledger.subscriptions.values.single { it.name == name }
                val first = ledger.payments.values.single { it.subscriptionId == subscription.id }
                assertEquals(subscription.standardPrice, first.amount)
                assertEquals(PaymentSource.PROMO, first.source)
            }
        }
        clickText("筛选付费记录")
        enterText("搜索备注", "无此备注")
        waitFor("没有符合条件的付费记录")
        clickText("清除付费筛选")
        waitFor("¥29.00")
    }

    @Test
    fun savesSubscriptionAndPaymentThenReadsHistoryAfterRecreation() {
        val name = "订阅验收 ${UUID.randomUUID().toString().take(8)}"

        compose.waitUntil(timeoutMillis = 35_000) {
            compose.onAllNodesWithContentDescription("新建订阅").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("新建订阅").performClick()
        enterText("订阅名称", name)
        compose.onNodeWithText("保存").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 35_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("subscription-directory").performScrollToNode(hasText(name) and hasClickAction())
        clickText(name)

        clickText("登记付费")
        enterText("实付金额（可留空）", "18.00")
        enterText("退款金额", "2.00")
        compose.onNodeWithText("保存").performScrollTo().performClick()
        waitFor("¥18.00")

        compose.activityRule.scenario.recreate()
        clickText("¥18.00")
        waitFor("¥2.00")
        clickText("修改历史")
        waitFor("登记付费 · $name")
        goBack()
        waitFor("¥18.00")
        goBack()

        clickText("编辑")
        compose.onNodeWithText("订阅名称").performTextReplacement("改名 $name")
        compose.onNodeWithText("保存").performScrollTo().performClick()
        waitFor("改名 $name")
        clickText("修改历史")
        clickText("新建订阅 $name")
        clickText("恢复此版本")
        clickText("恢复")
        waitFor("恢复历史版本")
        goBack()
        waitFor(name)
        waitFor("¥18.00")
    }

    private fun enterText(label: String, value: String) {
        compose.onNodeWithText(label).performScrollTo().performTextInput(value)
    }

    private fun clickText(text: String) {
        visibleNode(text, hasText(text) and hasClickAction()).performClick()
    }

    private fun goBack() = compose.onNodeWithContentDescription("返回").performClick()

    private fun waitFor(text: String) {
        visibleNode(text, hasText(text)).assertIsDisplayed()
    }

    private fun visibleNode(text: String, matcher: SemanticsMatcher): SemanticsNodeInteraction {
        var match: SemanticsNodeInteraction? = null
        try {
            compose.waitUntil(timeoutMillis = 35_000) {
                val nodes = compose.onAllNodes(matcher)
                val available = nodes.fetchSemanticsNodes().indices.map { nodes[it] }
                match = available.firstOrNull { it.isDisplayed() }
                if (match == null) {
                    val scrollable = compose.onAllNodes(matcher and hasAnyAncestor(hasScrollAction()))
                    if (scrollable.fetchSemanticsNodes().isNotEmpty()) {
                        val node = scrollable[0].performScrollTo()
                        if (node.isDisplayed()) match = node
                    }
                }
                match != null
            }
        } catch (error: ComposeTimeoutException) {
            val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true)
            val tree = roots.fetchSemanticsNodes().indices.joinToString("\n") { roots[it].printToString() }
            throw AssertionError("等待「$text」超时\n$tree", error)
        }
        return requireNotNull(match)
    }
}
