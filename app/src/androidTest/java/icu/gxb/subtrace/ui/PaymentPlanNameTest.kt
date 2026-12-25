package icu.gxb.subtrace.ui

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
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
import icu.gxb.subtrace.domain.AllocationRule
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundlePart
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PlanUpgrade
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PaymentPlanNameTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @org.junit.Before fun openSubscriptions() = compose.openLibrary()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val optionalName = "套餐名称（可留空）"

    @Test
    fun subscriptionEditorRenamesOnlyTheActiveUpgrade() {
        val day = BeijingCalendar.today()
        val id = newId()
        val sub = Subscription(id, "当前套餐 ${id.take(8)}", startDay = day - 30, mode = TrackingMode.MANUAL)
        val lite = Payment(newId(), id, day - 30, day - 30, day + 30, Money("100", "CNY"), planName = "Lite")
        val current = Payment(newId(), id, day, day, day + 365, Money("150", "CNY"), planName = "Standard",
            upgrade = PlanUpgrade(lite.id, "Lite", Money("50", "CNY")))
        val future = Payment(newId(), id, day, day + 365, day + 730, Money("188", "CNY"), planName = "年度预购")
        val entries = listOf(lite, current, future).associateBy(Payment::id)
        LedgerStore.open(context).use { store ->
            runBlocking { store.update("登记过去、当前与未来的套餐") {
                it.copy(subscriptions = it.subscriptions + (id to sub), payments = it.payments + entries)
            } }
            try {
                openSubscription(sub.name)
                compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("编辑").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithContentDescription("编辑").performScrollTo().performClick()
                val field = compose.onNode(hasText("套餐名称") and hasSetTextAction())
                field.performScrollTo().assert(hasText("Standard")).performTextReplacement("高级年费")
                compose.onNodeWithText("保存").performClick()
                awaitText("核对服务变更")
                compose.onNodeWithText("确认保存").performClick()
                awaitText("高级年费")
                val saved = runBlocking { store.state.first() }
                assertEquals(entries + (current.id to current.copy(planName = "高级年费")),
                    saved.payments.filterValues { it.subscriptionId == id })
                assertEquals(sub, saved.subscriptions.getValue(id))
            } finally {
                runBlocking { store.update("清理当前套餐测试记录") {
                    it.copy(subscriptions = it.subscriptions - id, payments = it.payments - entries.keys)
                } }
            }
        }
    }

    @Test
    fun clearsDateOnlySourceAliasAndRenamesUpgradeAfterConfirmation() {
        val today = BeijingCalendar.today()
        val id = newId()
        val sub = Subscription(id, "历史套餐 ${id.take(8)}", startDay = today - 20, mode = TrackingMode.MANUAL)
        val source = Payment(newId(), sub.id, null, today - 20, today + 10, onlyExpiry = true)
        val upgrade = Payment(newId(), sub.id, today, today, today + 365, Money("150", "CNY"), planName = "Standard",
            upgrade = PlanUpgrade(source.id, "Lite"))
        val entries = listOf(source, upgrade).associateBy(Payment::id)
        LedgerStore.open(context).use { store ->
            runBlocking { store.update("登记套餐名称历史") {
                it.copy(subscriptions = it.subscriptions + (sub.id to sub), payments = it.payments + entries)
            } }
            try {
                openSubscription(sub.name)
                editRecord("Lite")
                val field = compose.onNode(hasText(optionalName) and hasSetTextAction())
                field.assert(hasText("Lite")).performTextReplacement("")
                compose.onNodeWithContentDescription("返回").performClick()
                compose.onNodeWithText("继续编辑").performClick()
                compose.activityRule.scenario.recreate()
                awaitText(optionalName)
                compose.onNodeWithText("保存").performClick()
                awaitText("核对服务变更")
                assertEquals(upgrade, runBlocking { store.state.first().payments.getValue(upgrade.id) })
                compose.onNodeWithText("确认保存").performClick()
                awaitText("编辑记录")
                val after = runBlocking { store.state.first() }
                assertEquals(source, after.payments.getValue(source.id))
                val withSourceName = upgrade.copy(upgrade = PlanUpgrade(source.id, sub.name))
                assertEquals(withSourceName, after.payments.getValue(upgrade.id))

                compose.onNodeWithContentDescription("返回").performClick()
                editRecord("${sub.name} → Standard")
                val target = compose.onNode(hasText("新套餐名称") and hasSetTextAction())
                target.performTextReplacement("")
                compose.onNodeWithText("保存").performClick()
                awaitText("请输入新套餐名称")
                target.performTextReplacement("Standard Plus")
                compose.onNodeWithText("保存").performClick()
                compose.onNodeWithText("确认保存").performClick()
                awaitText("编辑记录")
                assertEquals(withSourceName.copy(planName = "Standard Plus"),
                    runBlocking { store.state.first().payments.getValue(upgrade.id) })
            } finally {
                runBlocking { store.update("清理套餐名称测试记录") {
                    it.copy(subscriptions = it.subscriptions - sub.id, payments = it.payments - entries.keys)
                } }
            }
        }
    }

    @Test
    fun editsBundleMemberNameAndPreservesAllocation() {
        val today = BeijingCalendar.today()
        val id = newId()
        val sub = Subscription(id, "成员套餐 ${id.take(8)}", startDay = today)
        val bundle = Bundle(newId(), "影音联合会员", Money("23", "CNY"), today, today, today + 30,
            allocationRule = AllocationRule.EQUAL)
        LedgerStore.open(context).use { store ->
            val member = runBlocking {
                store.update("登记成员套餐") { Billing.saveBundle(it, bundle, listOf(BundlePart(sub, today, today + 30))) }
                store.state.first().payments.values.single { it.bundleId == bundle.id }
            }
            try {
                openSubscription(sub.name)
                editRecord(paymentAmountText(member))
                compose.onNode(hasText(optionalName) and hasSetTextAction()).performTextReplacement("家庭套餐")
                compose.onNodeWithText("保存").performClick()
                awaitText("编辑记录")
                assertEquals(member.copy(planName = "家庭套餐"), runBlocking { store.state.first().payments.getValue(member.id) })
            } finally {
                runBlocking { store.update("清理成员套餐测试记录") {
                    it.copy(bundles = it.bundles - bundle.id, subscriptions = it.subscriptions - sub.id, payments = it.payments - member.id)
                } }
            }
        }
    }

    private fun openSubscription(name: String) {
        awaitText("搜索订阅")
        val row = hasText(name) and hasClickAction()
        val directory = compose.onNodeWithTag("subscription-directory")
        directory.performScrollToNode(row)
        compose.onNode(row).performClick()
    }

    private fun editRecord(caption: String) {
        compose.onNodeWithText("记录").performScrollTo().performClick()
        val row = hasText(caption) and hasClickAction() and !hasAnyAncestor(hasTestTag("subscription-directory"))
        compose.waitUntil(15_000) { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(row).performScrollTo().performClick()
        awaitText("编辑记录")
        compose.onNodeWithText("编辑记录").performScrollTo().performClick()
    }

    private fun awaitText(label: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }
}
