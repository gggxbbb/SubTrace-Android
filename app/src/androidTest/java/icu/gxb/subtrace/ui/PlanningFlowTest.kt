package icu.gxb.subtrace.ui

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
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.data.eventlog.CompiledReports
import icu.gxb.subtrace.domain.BudgetBasis
import icu.gxb.subtrace.domain.BudgetCategory
import icu.gxb.subtrace.domain.BudgetPeriod
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.ReportPreferences
import icu.gxb.subtrace.domain.ServiceTerm
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.platform.businessToday
import icu.gxb.subtrace.platform.newId
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PlanningFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun find(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        val node = compose.onAllNodes(matcher)[0]
        if (!node.isDisplayed()) node.performScrollTo()
        return node.assertIsDisplayed()
    }

    private fun click(label: String) = find(hasText(label) and hasClickAction()).performClick()
    private fun back() = find(hasContentDescription("返回") and hasClickAction()).performClick()
    private fun fill(label: String, text: String) = find(hasText(label) and hasSetTextAction()).performScrollTo().performTextReplacement(text)
    private fun select(label: String, text: String) {
        find(hasText(label)).performScrollTo().performClick()
        find(hasText(text) and hasAnyAncestor(isPopup())).performClick()
    }

    private fun reportLink(label: String) {
        find(hasText("已记录实付"))
        val target = hasText(label) and hasClickAction()
        compose.onNode(hasScrollAction()).performScrollToNode(target)
        click(label)
    }

    @Test fun templateUsesOriginalStandardPriceAndCanBeEditedBeforeAndAfterApplying() {
        LedgerStore.open(compose.activity).use { store ->
            val initial = runBlocking { store.awaitState() }
            val day = initial.businessToday()
            val suffix = newId().takeLast(5)
            val title = "音乐季卡 $suffix"
            val duplicate = "另一个音乐账号 $suffix"
            val sub = Subscription(newId(), "音乐 $suffix", startDay = day, mode = TrackingMode.MANUAL,
                cycleCount = 3, standardPrice = Money("60", "CNY"), note = "仅原订阅", account = "专属账号")
            val payment = Payment(newId(), sub.id, day, day, LocalDate.ofEpochDay(day).plusMonths(3).toEpochDay(),
                Money("6", "CNY"), source = PaymentSource.PROMO, planName = "个人版", term = ServiceTerm(CycleUnit.MONTH, 3))
            runBlocking { store.update("登记独立套餐") {
                it.copy(subscriptions = it.subscriptions + (sub.id to sub), payments = it.payments + (payment.id to payment))
            } }
            try {
                find(hasContentDescription("设置") and hasClickAction()).performClick()
                click("服务模板")
                click("从已有订阅创建")
                fill("搜索名称或分类", sub.name)
                find(hasText(sub.name) and hasClickAction() and !hasSetTextAction()).performClick()
                find(hasText("模板名称") and hasText(sub.name))
                find(hasText("套餐名称（可留空）") and hasText("个人版"))
                find(hasText("计费周期数") and hasText("3"))
                find(hasText("标准价（可留空）") and hasText("60"))
                compose.reviewCapture("template")
                fill("模板名称", title)
                fill("套餐名称（可留空）", "家庭版")
                click("保存")
                click(title)
                fill("标准价（可留空）", "72")
                click("保存")
                find(hasText(title) and hasClickAction())
                back()
                back()
                compose.openLibrary()
                find(hasContentDescription("新建订阅") and hasClickAction()).performClick()
                fill("订阅名称", duplicate)
                select("服务模板", title)
                find(hasText("套餐名称（可留空）") and hasText("家庭版"))
                find(hasText("计费周期数") and hasText("3"))
                find(hasText("标准价（可留空）") and hasText("72"))
                find(hasText("本次实付（可留空）") and hasText(""))
                fill("计费周期数", "2")
                fill("标准价（可留空）", "48")
                compose.activityRule.scenario.recreate()
                find(hasText("计费周期数") and hasText("2"))
                find(hasText("到期日") and hasText(dateText(LocalDate.ofEpochDay(day).plusMonths(2).toEpochDay())))
                compose.reviewCapture("applied-template")
                click("保存")
                compose.waitUntil(15_000) { runBlocking { store.awaitState() }.subscriptions.values.any { it.name == duplicate } }
                val state = runBlocking { store.awaitState() }
                val copy = state.subscriptions.values.single { it.name == duplicate }
                val entry = state.payments.values.single { it.subscriptionId == copy.id }
                assertEquals("家庭版", entry.planName)
                assertEquals(ServiceTerm(CycleUnit.MONTH, 2), entry.term)
                assertEquals("48", copy.standardPrice?.amount)
                assertNull(copy.account)
                assertTrue(copy.note.isEmpty())
                assertNull(entry.paidDay)
                assertNull(entry.amount)
                assertEquals("72", state.serviceTemplates.values.single { it.name == title }.amount)
                assertEquals("60", state.subscriptions.getValue(sub.id).standardPrice?.amount)
                assertEquals("6", state.payments.getValue(payment.id).amount?.amount)
            } finally {
                runBlocking { store.update("清理模板验收") { state ->
                    val created = state.subscriptions.filterValues { it.name == duplicate || it.id == sub.id }.keys
                    state.copy(subscriptions = state.subscriptions - created, payments = state.payments.filterValues { it.subscriptionId !in created },
                        serviceTemplates = state.serviceTemplates.filterValues { it.name != title })
                } }
            }
        }
    }

    @Test fun monthlyAndAnnualBudgetsFollowReportTotalsAndCategorySelection() {
        LedgerStore.open(compose.activity).use { store ->
            val original = runBlocking { store.awaitState() }
            val today = original.businessToday()
            val date = LocalDate.ofEpochDay(today)
            val category = SubscriptionCategory(newId(), "影音 ${newId().takeLast(5)}")
            val service = Subscription(newId(), "影视会员", category.name, today, categoryId = category.id)
            val payment = Payment(newId(), service.id, today, today, today + 20, Money("100", "CNY"))
            runBlocking { store.update("登记预算支出") {
                it.copy(categories = it.categories + (category.id to category), subscriptions = it.subscriptions + (service.id to service),
                    payments = it.payments + (payment.id to payment), presentation = it.presentation.copy(reports = ReportPreferences()))
            } }
            try {
                val ledger = runBlocking { store.awaitCompiled() }
                val reports = CompiledReports(ledger, today)
                val month = reports.calculate(date.withDayOfMonth(1).toEpochDay(), today + 1)
                val year = reports.calculate(date.withDayOfYear(1).toEpochDay(), today + 1)
                click("报表")
                reportLink("年度回顾")
                find(hasText("分类支出"))
                find(hasText(category.name))
                find(hasText(displayAmount(year.totalPaid, year.baseCurrency)))
                find(hasText("摊销成本") and hasText(displayAmount(year.totalAmortized, year.baseCurrency)))
                compose.reviewCapture("annual")
                back()
                reportLink("预算")
                click("新建预算")
                fill("预算金额（CNY）", "80")
                click("保存")
                val excess = displayAmount(month.totalPaid - 80.toBigDecimal(), "CNY")
                find(hasText("超出 $excess"))
                compose.reviewCapture("budget")
                click("新建预算")
                click("年度")
                click("摊销")
                select("预算范围", category.displayName)
                fill("预算金额（CNY）", "600")
                compose.activityRule.scenario.recreate()
                find(hasText("预算金额（CNY）") and hasText("600"))
                click("保存")
                val remainder = displayAmount(595.toBigDecimal(), "CNY")
                find(hasText("剩余 $remainder"))
                compose.reviewCapture("year-budget")
                val saved = runBlocking { store.awaitState() }.budgets.values.single { it.category == BudgetCategory(category.id) }
                assertEquals(BudgetPeriod.YEAR, saved.period)
                assertEquals(BudgetBasis.AMORTIZED, saved.basis)
                click(category.name)
                fill("预算金额（CNY）", "200")
                click("保存")
                find(hasText("剩余 ${displayAmount(195.toBigDecimal(), "CNY")}"))
                click(category.name)
                click("删除预算")
                click("删除")
                find(hasText("尚未设置年度预算"))
                assertTrue(saved.id !in runBlocking { store.awaitState() }.budgets)
            } finally {
                runBlocking { store.update("清理预算验收") {
                    it.copy(categories = it.categories - category.id, subscriptions = it.subscriptions - service.id,
                        payments = it.payments - payment.id, budgets = original.budgets, presentation = it.presentation.copy(reports = original.presentation.reports))
                } }
            }
        }
    }
}
