package icu.gxb.subtrace.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.platform.newId
import icu.gxb.subtrace.platform.BrandIcons
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class WideLayoutTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun listAndDetailsRemainUsableSideBySide() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.resources.configuration.screenWidthDp >= 840)
        val subscription = Subscription(id = newId(), name = "网易云音乐双栏验收", startDay = BeijingCalendar.today())
        LedgerStore.open(context).use { store ->
            runBlocking {
                store.update("登记双栏验收订阅") { it.copy(subscriptions = it.subscriptions + (subscription.id to subscription)) }
            }
            try {
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.waitUntil(10_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("选择订阅以查看详情").assertIsDisplayed()
                    val list = compose.onNodeWithTag("subscription-directory")
                    list.performScrollToNode(hasText(subscription.name))
                    compose.onNodeWithText(subscription.name).performClick()
                    compose.waitUntil(10_000) { compose.onAllNodesWithText("累计实付净额").fetchSemanticsNodes().isNotEmpty() }
                    list.assertIsDisplayed()
                    compose.onNodeWithText("累计实付净额").assertIsDisplayed()
                    val brand = requireNotNull(BrandIcons.match(subscription.name))
                    assertEquals("neteasecloudmusic", brand)
                    assertTrue(BrandIcons.image(context, brand).width > 0)
                }
            } finally {
                runBlocking { store.update("移除双栏验收订阅") { it.copy(subscriptions = it.subscriptions - subscription.id) } }
            }
        }
    }
}
