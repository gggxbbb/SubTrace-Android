package icu.gxb.subtrace.ui

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.IconBrand
import icu.gxb.subtrace.domain.IconSymbol
import icu.gxb.subtrace.domain.IconTone
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionIcon
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.platform.LinkedAppDirectory
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SubscriptionIconFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @org.junit.Before fun openSubscriptions() = compose.openLibrary()

    @Test
    fun choosingSymbolBrandAndAutomaticKeepsLinkedApp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = runBlocking { LinkedAppDirectory(context).available().first() }
        val subscription = Subscription(newId(), "个人会员 ${newId().take(6)}", startDay = BeijingCalendar.today(),
            linkedPackage = app.packageName)
        LedgerStore.open(context).use { store ->
            runBlocking { store.update("关联应用") { it.copy(subscriptions = it.subscriptions + (subscription.id to subscription)) } }
            try {
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty()
                }
                val row = hasText(subscription.name) and hasClickAction()
                compose.onNodeWithTag("subscription-directory").performScrollToNode(row)
                compose.onNode(row).performClick()
                fun choose(page: String) {
                    compose.onNodeWithContentDescription("编辑").performScrollTo().performClick()
                    compose.onNodeWithText("订阅图标").performScrollTo().performClick()
                    compose.onNodeWithText(page).performClick()
                }
                fun save(expected: SubscriptionIcon?) {
                    compose.onNodeWithText("使用图标").performClick()
                    compose.onNodeWithText("保存").performClick()
                    compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("编辑").fetchSemanticsNodes().isNotEmpty() }
                    assertEquals(subscription.copy(icon = expected), runBlocking { store.state.first().subscriptions[subscription.id] })
                }
                choose("图形")
                compose.onNodeWithText("音乐").performClick()
                compose.onNodeWithContentDescription("强调色").performScrollTo().assertIsDisplayed().performClick()
                save(SubscriptionIcon.Symbol(IconSymbol.MUSIC, IconTone.TERTIARY))
                choose("品牌")
                compose.onNodeWithText("搜索品牌").performTextReplacement("奈飞")
                compose.onNodeWithText("Netflix").performClick()
                save(SubscriptionIcon.Brand(IconBrand.NETFLIX))
                choose("自动")
                save(null)
            } finally {
                runBlocking { store.update("移除测试订阅") { it.copy(subscriptions = it.subscriptions - subscription.id) } }
            }
        }
    }
}
