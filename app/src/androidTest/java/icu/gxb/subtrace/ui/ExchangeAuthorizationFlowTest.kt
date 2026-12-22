package icu.gxb.subtrace.ui

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.platform.ExchangeAuthorization
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class ExchangeAuthorizationFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun explicitAuthorizationAndSourceChangeUseLocalTokenStorage() {
        val context = compose.activity.applicationContext
        val token = "local-ui-exchange-token"
        LedgerStore.open(context).use { store ->
            val original = runBlocking { store.awaitState() }
            try {
                runBlocking {
                    ExchangeAuthorization.revoke(context)
                    store.update("初始化汇率联网授权验收") { current ->
                        current.copy(fx = current.fx.copy(apiTemplate = "https://example.com/rates/{base}?key={token}"),
                            rates = current.rates.mapValues { it.value.copy(automatic = false) })
                    }
                }
                compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("设置").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithContentDescription("设置").performClick()
                val permission = hasText("联网授权") and hasClickAction()
                compose.waitUntil(10_000) { compose.onAllNodes(permission).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(permission).performScrollTo().assert(hasText("未授权")).performClick()
                compose.onNode(hasText("接口令牌") and hasSetTextAction()).performTextInput(token)
                compose.onNodeWithText("授权联网").performClick()
                compose.waitUntil(10_000) { compose.onAllNodes(permission and hasText("已授权")).fetchSemanticsNodes().isNotEmpty() }
                val grant = requireNotNull(runBlocking { ExchangeAuthorization.grantFor(context, store.currencyRequest()) })
                assertEquals(token, runBlocking { ExchangeAuthorization.token(context, grant) })
                assertFalse(runBlocking { store.exportBackup() }.contains(token))
                runBlocking { store.update("修改汇率接口验收来源") {
                    it.copy(fx = it.fx.copy(apiTemplate = "https://example.org/rates/{base}"))
                } }
                compose.waitUntil(10_000) { compose.onAllNodes(permission and hasText("未授权")).fetchSemanticsNodes().isNotEmpty() }
                assertNull(runBlocking { ExchangeAuthorization.grantFor(context, store.currencyRequest()) })
                compose.onNode(permission).performClick()
                compose.onNodeWithText("撤销授权").performClick()
                compose.waitUntil(10_000) { ExchangeAuthorization.state(context).value == null }
            } finally {
                runBlocking {
                    ExchangeAuthorization.revoke(context)
                    store.update("恢复汇率验收设置") { it.copy(fx = original.fx, rates = original.rates) }
                }
            }
        }
    }
}
