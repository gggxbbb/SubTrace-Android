package icu.gxb.subtrace.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.data.RevisionAction
import icu.gxb.subtrace.domain.FieldDefinition
import icu.gxb.subtrace.domain.FieldTemplate
import icu.gxb.subtrace.domain.FieldType
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PlanUpgrade
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.moveCategoryMembers
import icu.gxb.subtrace.domain.saveFieldTemplate
import icu.gxb.subtrace.domain.saveSubscription
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class HistoryBrowserFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun searchesHistoricalCategoryViewsSnapshotReportAndRevertsJustTheMove() {
        val suffix = newId().take(8)
        val old = SubscriptionCategory(newId(), "学习 $suffix")
        val work = SubscriptionCategory(newId(), "工作 $suffix")
        val today = BeijingCalendar.today()
        val sub = Subscription(newId(), "会员 $suffix", old.name, today, categoryId = old.id)
        val payment = Payment(newId(), sub.id, today, today, today + 30, Money("150", "CNY"))
        val created = "开通会员 $suffix"
        val moved = "调整归类 $suffix"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            runBlocking {
                store.update(created) { it.copy(categories = it.categories + listOf(old.id to old, work.id to work),
                    subscriptions = it.subscriptions + (sub.id to sub), payments = it.payments + (payment.id to payment)) }
                store.update(moved) { it.moveCategoryMembers(old, work, setOf(sub.id)) }
            }
            try {
                ActivityScenario.launch(MainActivity::class.java).use {
                    searchHistory(old.name)
                    awaitText(created)
                    compose.onNodeWithText(created).performClick()
                    compose.onNodeWithText("查看当时账本").performClick()
                    awaitText("账目")
                    compose.onNodeWithText("报表").performClick()
                    compose.onNode(hasScrollAction()).performScrollToNode(hasText(old.name, substring = true))
                    compose.onAllNodes(hasText(old.name, substring = true)).fetchSemanticsNodes().also { check(it.isNotEmpty()) }
                    compose.onNodeWithContentDescription("返回").performClick()
                    awaitText(moved)
                    compose.onNodeWithText(moved).performClick()
                    compose.onNodeWithText("撤销此次操作").performClick()
                    awaitText("确认撤销")
                    compose.onNodeWithText("确认撤销").assertIsDisplayed().performClick()
                    val state = runBlocking { withTimeout(15_000) { store.snapshot.first { ledger ->
                        ledger.newestRevision?.action == RevisionAction.REVERT && ledger.state.subscriptions[sub.id]?.categoryId == old.id
                    }.state } }
                    assertEquals(payment, state.payments[payment.id])
                }
            } finally {
                runBlocking { store.update("清理历史查询测试 $suffix") { it.copy(subscriptions = it.subscriptions - sub.id,
                    payments = it.payments - payment.id, categories = it.categories - old.id - work.id) } }
            }
        }
    }

    @Test
    fun searchesAndShowsEachCustomFieldByItsNameAtTheHistoricalVersion() {
        val suffix = newId().take(8)
        val region = FieldDefinition(newId(), "注册区域", FieldType.TEXT)
        val contact = FieldDefinition(newId(), "管辖机构", FieldType.TEXT)
        val template = FieldTemplate(newId(), "服务资料", listOf(region, contact))
        val renamed = template.copy(fields = listOf(region.copy(name = "所属区域"), contact))
        val sub = Subscription(newId(), "服务 $suffix", startDay = BeijingCalendar.today(), templateId = template.id,
            fieldValues = mapOf(template.id to mapOf(region.id to "华南", contact.id to "登记中心")))
        val created = "创建服务 $suffix"
        LedgerStore.open(InstrumentationRegistry.getInstrumentation().targetContext).use { store ->
            runBlocking {
                store.update(created) { it.saveFieldTemplate(template, null).saveSubscription(sub, null, null) }
                store.update("重命名登记区域") { it.saveFieldTemplate(renamed, template) }
            }
            try {
                ActivityScenario.launch(MainActivity::class.java).use {
                    searchHistory("注册区域 $suffix")
                    awaitText(created)
                    compose.onNode(hasText(created) and hasClickAction()).performClick()
                    val regionLine = hasText("服务资料 · 注册区域") and hasText("华南")
                    val contactLine = hasText("服务资料 · 管辖机构") and hasText("登记中心")
                    compose.onNode(hasScrollAction()).performScrollToNode(regionLine)
                    compose.onNode(regionLine).assertIsDisplayed()
                    compose.onNode(hasScrollAction()).performScrollToNode(contactLine)
                    compose.onNode(contactLine).assertIsDisplayed()
                }
            } finally {
                runBlocking { store.update("清理自定义字段历史测试 $suffix") { it.copy(subscriptions = it.subscriptions - sub.id,
                    fieldTemplates = it.fieldTemplates - template.id) } }
            }
        }
    }

    @Test
    fun correctsTheSourceOfALaterUpgradeWithoutLosingItsPayment() {
        val suffix = newId().take(8)
        val day = BeijingCalendar.today() - 250
        val sub = Subscription(newId(), "会员 $suffix", startDay = day)
        val lite = Payment(newId(), sub.id, day, day, day + 365, Money("100", "CNY"), planName = "Lite")
        val standard = Payment(newId(), sub.id, day + 183, day + 183, day + 548, Money("150", "CNY"),
            planName = "Standard", upgrade = PlanUpgrade(lite.id, "Lite", Money("50", "CNY")))
        val pro = Payment(newId(), sub.id, day + 250, day + 250, day + 615, Money("80", "CNY"),
            planName = "Pro", upgrade = PlanUpgrade(standard.id, "Standard", Money("10", "CNY")))
        val operation = "升级到 Standard $suffix"
        LedgerStore.open(InstrumentationRegistry.getInstrumentation().targetContext).use { store ->
            runBlocking {
                store.update("开通 Lite $suffix") { it.copy(subscriptions = it.subscriptions + (sub.id to sub),
                    payments = it.payments + (lite.id to lite)) }
                store.update(operation) { it.copy(payments = it.payments + (standard.id to standard)) }
                store.update("升级到 Pro $suffix") { it.copy(payments = it.payments + (pro.id to pro)) }
            }
            try {
                ActivityScenario.launch(MainActivity::class.java).use {
                    searchHistory(suffix)
                    awaitText(operation)
                    compose.onNode(hasText(operation) and hasClickAction()).performClick()
                    compose.onNodeWithText("撤销此次操作").performClick()
                    awaitText("后续升级的抵扣关系")
                    compose.onNodeWithText("后续升级的抵扣关系").performScrollTo().performClick()
                    compose.onNode(hasText("使用 Lite 抵扣", substring = true) and hasAnyAncestor(isPopup())).performClick()
                    awaitText("确认撤销")
                    compose.onNodeWithText("确认撤销").performClick()
                    val result = runBlocking { withTimeout(15_000) { store.state.first { standard.id !in it.payments } } }
                    assertEquals(pro.copy(upgrade = PlanUpgrade(lite.id, "Lite", pro.upgrade?.merchantCredit)), result.payments[pro.id])
                }
            } finally {
                runBlocking { store.update("清理升级测试 $suffix") { it.copy(subscriptions = it.subscriptions - sub.id,
                    payments = it.payments.filterValues { payment -> payment.subscriptionId != sub.id }) } }
            }
        }
    }

    private fun searchHistory(query: String) {
        compose.waitUntil(20_000) { compose.onAllNodesWithContentDescription("设置").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("设置").performClick()
        compose.onNode(hasText("修改历史") and hasClickAction()).performScrollTo().performClick()
        awaitText("搜索修改历史")
        compose.onNode(hasSetTextAction()).performTextReplacement(query)
    }

    private fun awaitText(label: String) {
        compose.waitUntil(20_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }
}
