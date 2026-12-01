package com.gggxbbb.subtrace.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.printToString
import com.gggxbbb.subtrace.MainActivity
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class SubscriptionFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun savesSubscriptionAndPaymentThenReadsHistoryAfterRecreation() {
        val name = "订阅验收 ${UUID.randomUUID().toString().take(8)}"

        compose.waitUntil(timeoutMillis = 35_000) {
            compose.onAllNodesWithContentDescription("新建订阅").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("新建订阅").performClick()
        enterText("订阅名称", name)
        compose.onNodeWithText("保存").performScrollTo().performClick()
        clickText(name)

        clickText("登记付费")
        enterText("实付金额（可留空）", "18.00")
        enterText("退款金额（人民币）", "2.00")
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
                match = nodes.fetchSemanticsNodes().indices.asSequence()
                    .map { nodes[it] }.firstOrNull { it.isDisplayed() }
                match != null
            }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("等待「$text」超时\n${compose.onRoot(useUnmergedTree = true).printToString()}", error)
        }
        return requireNotNull(match)
    }
}
