package icu.gxb.subtrace.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundlePart
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Reports
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.platform.BeijingCalendar
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class BundleFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun bundleSearchRestoresScrollAfterNoMatchesAndLimitsLongTitles() {
        val today = BeijingCalendar.today()
        val prefix = "联合会员滚动 ${UUID.randomUUID().toString().take(8)}"
        val entries = (0 until 14).map { index ->
            val id = "$prefix-$index"
            val title = if (index == 13) "$prefix ${"长标题".repeat(32)}" else "$prefix $index"
            val bundle = Bundle(id, title, Money("18.00", "CNY"), today - index, today, today + 14)
            val member = Subscription("$id-member", "影音子订阅 $index", startDay = today)
            bundle to BundlePart(member, today, today + 14)
        }
        val lastTitle = entries.last().first.name
        val bundleIds = entries.map { it.first.id }.toSet()
        val memberIds = entries.map { it.second.subscription.id }.toSet()
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(target).use { store ->
            runBlocking {
                store.update("登记联合会员滚动验收记录") { state ->
                    entries.fold(state) { ledger, (bundle, member) -> Billing.saveBundle(ledger, bundle, listOf(member)) }
                }
            }
            try {
                click("联合会员")
                val search = find(hasText("搜索联合会员或子订阅") and hasSetTextAction())
                search.performTextReplacement(prefix)
                val grid = compose.onNode(hasScrollAction())
                val last = hasText(lastTitle) and hasClickAction()
                grid.performScrollToNode(last)
                compose.onNode(last).assertIsDisplayed()
                val title = compose.onNode(hasText(lastTitle), useUnmergedTree = true)
                title.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read ->
                    val layouts = mutableListOf<TextLayoutResult>()
                    assertTrue(read(layouts))
                    val layout = layouts.single()
                    assertEquals(2, layout.lineCount)
                    assertTrue(layout.isLineEllipsized(1))
                }
                val axis = SemanticsProperties.VerticalScrollAxisRange
                val scroll = grid.fetchSemanticsNode().config[axis].value()
                assertTrue(scroll > 0f)

                search.performTextReplacement("$prefix 无此项目")
                find(hasText("没有符合条件的联合会员")).assertIsDisplayed()
                search.performTextReplacement(prefix)
                compose.waitUntil(5_000) { compose.onNode(last).isDisplayed() }
                assertEquals(scroll, grid.fetchSemanticsNode().config[axis].value(), 0.01f)
            } finally {
                runBlocking {
                    store.update("移除联合会员滚动验收记录") {
                        it.copy(bundles = it.bundles - bundleIds, bundleReceipts = it.bundleReceipts - bundleIds,
                            subscriptions = it.subscriptions - memberIds,
                            payments = it.payments.filterValues { payment -> payment.bundleId !in bundleIds })
                    }
                }
            }
        }
    }

    @Test
    fun searchesArchivedBundleByMemberAndClearsFilters() {
        val suffix = UUID.randomUUID().toString().take(8)
        val today = BeijingCalendar.today()
        val member = Subscription("member-$suffix", "影音子订阅 $suffix", startDay = today)
        val bundle = Bundle("bundle-$suffix", "联合会员 $suffix", Money("18.00", "CNY"), today, today, today + 14, archived = true)
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(target).use { store ->
            runBlocking {
                store.update("登记已归档联合会员") {
                    Billing.saveBundle(it, bundle, listOf(BundlePart(member, today, today + 14)))
                }
            }
            try {
                click("联合会员")
                enter("搜索联合会员或子订阅", member.name)
                find(hasText(bundle.name) and hasClickAction()).assertIsDisplayed()
                click("包含已归档")
                find(hasText("没有符合条件的联合会员")).assertIsDisplayed()
                compose.onNode(hasText(bundle.name) and hasClickAction()).assertDoesNotExist()
                click("清除筛选")
                find(hasText("搜索联合会员或子订阅") and hasSetTextAction()).assertIsDisplayed()
            } finally {
                runBlocking {
                    store.update("移除已归档联合会员验收记录") {
                        it.copy(bundles = it.bundles - bundle.id, subscriptions = it.subscriptions - member.id,
                            payments = it.payments.filterValues { payment -> payment.bundleId != bundle.id })
                    }
                }
            }
        }
    }

    @Test
    fun emptyBundleSubmissionShowsInlineErrorsAndKeepsJournalUnchanged() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(target).use { store ->
            val before = runBlocking { store.history.first() }.firstOrNull()?.id
            click("联合会员")
            find(hasContentDescription("新建联合会员")).performClick()
            click("保存")
            find(hasText("请输入联合会员名称")).assertIsDisplayed()
            find(hasText("请输入实付总额")).assertIsDisplayed()
            enter("联合会员名称", "未通过校验的联合会员")
            enter("实付总额", "25")
            click("新建子订阅")
            val expandedMember = hasText("新建子订阅") and
                SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已展开")
            find(expandedMember).performClick()
            click("保存")
            val memberError = compose.onNode(hasText("请输入子订阅名称"))
            compose.waitUntil(5_000) { memberError.isDisplayed() }
            assertEquals(before, runBlocking { store.history.first() }.firstOrNull()?.id)
            compose.onNode(hasContentDescription("返回")).performClick()
            click("放弃")
        }
    }

    @Test
    fun searchesExistingMembersByCategoryAndRetainsSelectionOnRecreation() {
        val id = UUID.randomUUID().toString()
        val category = "影音验收 ${id.take(8)}"
        val name = "音乐会员 ${id.take(8)}"
        val subscription = Subscription(id, name, category, BeijingCalendar.today(), TrackingMode.MANUAL)
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(target).use { store ->
            runBlocking {
                store.update("添加音乐会员") { it.copy(subscriptions = it.subscriptions + (id to subscription)) }
            }
            try {
                click("联合会员")
                find(hasContentDescription("新建联合会员")).performClick()
                click("关联已有订阅")
                enter("搜索名称或分类", "无此订阅 $id")
                find(hasText("没有匹配的订阅")).assertIsDisplayed()
                enter("搜索名称或分类", category)
                click(name)
                compose.activityRule.scenario.recreate()
                find(hasText(name) and hasClickAction()).assertIsDisplayed()
            } finally {
                runBlocking {
                    store.update("移除音乐会员验收记录") { it.copy(subscriptions = it.subscriptions - id) }
                }
            }
        }
    }

    @Test
    fun createsUnallocatedBundleAndPreviewsAllocationBeforeSaving() {
        val suffix = UUID.randomUUID().toString().take(8)
        val name = "分摊验收 $suffix"
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val currency = runBlocking { LedgerStore.open(target).use { it.state.first().fx.baseCurrency } }
        val total = displayAmount(100.toBigDecimal(), currency)
        val zero = displayAmount(0.toBigDecimal(), currency)

        click("联合会员")
        find(hasContentDescription("新建联合会员")).performClick()
        enter("联合会员名称", name)
        enter("实付总额", "100")
        click("新建子订阅")
        enter("子订阅名称", "音乐 $suffix")
        click("按天数")
        enter("权益天数", "12")
        find(hasText("待确定")).assertIsDisplayed()
        find(hasText(total)).assertIsDisplayed()
        click("保存")
        click(name)
        find(hasText("待分摊")).assertIsDisplayed()
        checkLedger(name, "100", "0")

        click("编辑")
        enter("标准价（$currency）", "40")
        find(hasText("分摊金额")).assertIsDisplayed()
        find(hasText(total)).assertIsDisplayed()
        find(hasText(zero)).assertIsDisplayed()
        checkLedger(name, "100", "0")
        click("保存")
        find(hasText("修改历史") and hasClickAction()).assertIsDisplayed()
        checkLedger(name, "0", "100")
    }

    private fun checkLedger(name: String, pending: String, assigned: String) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            val ledger = store.state.first()
            val bundle = ledger.bundles.values.single { it.name == name }
            val members = ledger.payments.values.filter { it.bundleId == bundle.id }
            val member = members.single()
            assertEquals(12L, member.endDay - member.startDay)
            assertEquals(0, ledger.fx.display(Billing.unallocated(bundle, members)).compareTo(pending.toBigDecimal()))
            val cost = member.amount?.base?.toBigDecimal() ?: 0.toBigDecimal()
            assertEquals(0, ledger.fx.display(cost).compareTo(assigned.toBigDecimal()))
            val report = Reports.calculate(ledger, bundle.paidDay, bundle.paidDay + 1)
            val cash = report.payments.filter { it.name == name || it.name == ledger.subscriptions.getValue(member.subscriptionId).name }
            assertEquals(name, cash.single().name)
            assertEquals(0, cash.single().amountBase.compareTo(100.toBigDecimal()))
        }
    }

    private fun enter(label: String, value: String) =
        find(hasText(label) and hasSetTextAction()).performTextReplacement(value)

    private fun click(label: String) = find(hasText(label) and hasClickAction()).performClick()

    private fun find(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        var found: SemanticsNodeInteraction? = null
        compose.waitUntil(timeoutMillis = 35_000) {
            val matches = compose.onAllNodes(matcher)
            found = matches.fetchSemanticsNodes().indices.map { matches[it] }.firstOrNull { it.isDisplayed() }
            if (found == null) {
                val scrollable = compose.onAllNodes(matcher and hasAnyAncestor(hasScrollAction()))
                if (scrollable.fetchSemanticsNodes().isNotEmpty()) found = scrollable[0].performScrollTo()
            }
            found != null
        }
        return requireNotNull(found)
    }
}
