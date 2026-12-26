package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.AllocationRule
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.Budget
import icu.gxb.subtrace.domain.BudgetBasis
import icu.gxb.subtrace.domain.BudgetCategory
import icu.gxb.subtrace.domain.BudgetPeriod
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundlePart
import icu.gxb.subtrace.domain.CashIssue
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.ServiceTemplate
import icu.gxb.subtrace.domain.ServiceTerm
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.domain.changeBudget
import icu.gxb.subtrace.domain.changeServiceTemplate
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.domain.switchBase
import icu.gxb.subtrace.platform.newId
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpendingReportTest {
    @get:Rule val folder = TemporaryFolder(File("build/spending-tests").apply { mkdirs() })
    private val january = LocalDate.of(2024, 1, 1).toEpochDay()
    private val february = january + 31
    private val march = february + 29
    private val video = SubscriptionCategory(newId(), "影音")
    private val videoSub = Subscription(newId(), "视频", video.name, january, categoryId = video.id)
    private val music = Subscription(newId(), "音乐", startDay = january)
    private val base = LedgerState(categories = mapOf(video.id to video),
        subscriptions = listOf(videoSub, music).associateBy(Subscription::id))
    private val limit = Budget(newId(), BudgetPeriod.MONTH, BudgetBasis.PAID, Money("60", "CNY"))

    private fun equal(expected: String, actual: BigDecimal?) {
        assertEquals(expected, requireNotNull(actual).stripTrailingZeros().toPlainString())
    }

    @Test fun annualAndMonthlyRowsRetainActualPaymentAndRefundDatesLifetimeAndPartialCoverage() = runBlocking {
        val charge = Payment(newId(), videoSub.id, january, january, march, Money("120", "CNY"),
            refund = Money("15", "CNY"), refundDay = february)
        val buyout = Payment(newId(), music.id, february, february, null, Money("35", "CNY"), lifetime = true)
        val ledger = compileScreenFixture(folder.root, base.copy(payments = listOf(charge, buyout).associateBy(Payment::id)), march)
        val reports = CompiledReports(ledger, march)
        val year = reports.spending(january, january + 366)
        assertEquals(reports.calculate(january, january + 366), year.report)
        equal("140", year.totalPaid?.known)
        equal("105", year.totalAmortized?.known)
        equal("35", year.report.lifetime)
        equal("105", year.paid[video.id]?.known)
        equal("35", year.paid[null]?.known)
        assertNull(year.amortized[null])
        val partial = reports.spending(january, march)
        assertEquals(2, partial.months.size)
        equal("120", partial.months.first().paid)
        equal("20", partial.months.last().paid)
        assertEquals(29L, partial.months.last().coveredDays)
        val month = reports.spending(february, march)
        equal("-15", month.usage(limit.copy(category = BudgetCategory(video.id)), base.fx).used?.known)
        equal("25", month.usage(limit.copy(category = BudgetCategory(null)), base.fx).remaining)
        equal("-60", reports.spending(january, february).usage(limit, base.fx).remaining)
        val costs = month.usage(limit.copy(basis = BudgetBasis.AMORTIZED, category = BudgetCategory(video.id)), base.fx)
        assertEquals(month.report.categories.single().cost, costs.used?.known)
        assertNull(reports.spending(january - 1, january).usage(limit, base.fx).remaining)
    }

    @Test fun categoriesUseFrozenSharesAndRefundOwnerAndExcludeHiddenMembers() = runBlocking {
        val hidden = Subscription(newId(), "排除项", startDay = january, reportIncluded = false)
        val purchase = Bundle(newId(), "三项联购", Money("120", "CNY"), january, january, february,
            allocationRule = AllocationRule.EQUAL)
        val withBundle = Billing.saveBundle(base, purchase, listOf(videoSub, music, hidden).map { BundlePart(it, january, february) })
        val item = withBundle.payments.values.single { it.subscriptionId == music.id }
        val state = withBundle.copy(payments = withBundle.payments + (item.id to item.copy(refund = Money("5", "CNY"), refundDay = january + 1)))
        val result = CompiledReports(compileScreenFixture(folder.root, state, march)).spending(january, february)
        equal("75", result.totalPaid?.known)
        equal("40", result.paid[video.id]?.known)
        equal("35", result.paid[null]?.known)
        equal("75", result.paid.values.sumOf { it.known })
        assertTrue(result.paid.values.all { it.complete })
    }

    @Test fun pendingAmountsAndMissingSharesNeverProduceACompleteRemainder() = runBlocking {
        val unknown = Payment(newId(), music.id, february, february, march, cashIssue = CashIssue.Pending())
        val expiry = Payment(newId(), videoSub.id, null, february, march - 1, onlyExpiry = true)
        val purchase = Bundle(newId(), "未分摊", Money("120", "CNY"), january, january, february)
        val state = Billing.saveBundle(base.copy(payments = listOf(unknown, expiry).associateBy(Payment::id)),
            purchase, listOf(videoSub, music).map { BundlePart(it, january, february) })
        val reports = CompiledReports(compileScreenFixture(folder.root, state, march))
        val jan = reports.spending(january, february)
        equal("120", jan.totalPaid?.known)
        assertTrue(jan.paid.getValue(video.id).unknown > 0)
        assertNull(jan.usage(limit.copy(category = BudgetCategory(null)), base.fx).remaining)
        val feb = reports.spending(february, march)
        assertNull(feb.usage(limit, base.fx).remaining)
        assertTrue(feb.amortized.getValue(video.id).unknown > 0)
        assertNull(feb.usage(limit.copy(basis = BudgetBasis.AMORTIZED), base.fx).remaining)
    }

    @Test fun initialNamedPlanAndServiceDefaultsKeepTheStandardPriceSeparateFromPromotions() = runBlocking {
        val sub = videoSub.copy(mode = TrackingMode.MANUAL, cycleCount = 3,
            standardPrice = base.money("24", "USD", "168"), account = "仅原订阅", note = "单独备注")
        val term = ServiceTerm(CycleUnit.MONTH, 3)
        val sale = Payment(newId(), sub.id, january, january, january + 91, Money("8", "CNY"),
            source = PaymentSource.PROMO, planName = "家庭版", term = term)
        val state = base.copy(subscriptions = mapOf(sub.id to sub), payments = mapOf(sale.id to sale))
        val ledger = compileScreenFixture(folder.root, state, february)
        val saved = ScreenLedgerProjection(ledger, february).state().subscriptions.getValue(sub.id)
        val values = ledger.serviceDefaults(saved, february)
        assertEquals("家庭版", values.plan)
        assertEquals(term, values.term)
        assertEquals("24", values.price?.value?.value)
        assertEquals("USD", values.price?.currency?.value)
        val rule = requireNotNull(LedgerQueries(ledger).billingRuleOn(LedgerId(sub.id), february))
        assertEquals(values.price, LedgerQueries(ledger).suggestPrice(rule.plan, rule.term, march)?.amount)
        assertTrue(LedgerQueries(ledger).priceIncreases().isEmpty())
        equal("8", CompiledReports(ledger).spending(january, february).totalPaid?.known)
    }

    @Test fun templateUsesConfirmedGrantDurationAndKeepsPricesSpecificToEachTerm() = runBlocking {
        val manual = music.copy(mode = TrackingMode.MANUAL)
        val annual = videoSub.copy(mode = TrackingMode.MANUAL, standardPrice = Money("20", "CNY"))
        val expiryOnly = Subscription(newId(), "仅登记到期日", startDay = january, mode = TrackingMode.MANUAL)
        val rows = listOf(
            Payment(newId(), manual.id, january, january, march, Money("5", "CNY"), planName = "双月卡"),
            Payment(newId(), annual.id, january, january, january + 366, Money("160", "CNY"), term = ServiceTerm(CycleUnit.YEAR)),
            Payment(newId(), expiryOnly.id, null, january, february, onlyExpiry = true),
        )
        val state = base.copy(subscriptions = listOf(manual, annual, expiryOnly).associateBy(Subscription::id),
            payments = rows.associateBy(Payment::id))
        val ledger = compileScreenFixture(folder.root, state, january)
        val defaults = ledger.serviceDefaults(manual, january)
        assertEquals("双月卡", defaults.plan)
        assertEquals(ServiceTerm(CycleUnit.MONTH, 2), defaults.term)
        assertNull(defaults.price)
        assertEquals(ServiceTerm(CycleUnit.YEAR), ledger.serviceDefaults(annual, january).term)
        assertNull(ledger.serviceDefaults(annual, january).price)
        assertNull(ledger.serviceDefaults(expiryOnly, january).term)
    }

    @Test fun budgetsRetainTheirOriginalCurrencyAndAllowDistinctPeriodsAndBases() = runBlocking {
        val monthly = base.changeBudget(null, limit)
        val fx = monthly.switchBase("USD", "6")
        val next = fx.changeBudget(null, limit.copy(id = newId(), period = BudgetPeriod.YEAR))
            .changeBudget(null, limit.copy(id = newId(), basis = BudgetBasis.AMORTIZED))
        val ledger = compileScreenFixture(folder.root, next, february)
        val result = CompiledReports(ledger).spending(january, february)
        assertEquals(3, ledger.budgets.size)
        equal("10", result.usage(limit, fx.fx).limit)
        assertThrows(IllegalArgumentException::class.java) { next.changeBudget(null, limit.copy(id = newId())) }
        assertThrows(IllegalArgumentException::class.java) { next.changeBudget(null, limit.copy(id = newId(), category = BudgetCategory(newId()))) }
        assertThrows(IllegalArgumentException::class.java) { limit.copy(limit = Money("0", "CNY")) }
        val template = ServiceTemplate(newId(), "年度套餐", term = ServiceTerm(CycleUnit.YEAR))
        val configured = next.changeServiceTemplate(null, template)
        assertThrows(IllegalArgumentException::class.java) { configured.changeServiceTemplate(null, template.copy(id = newId())) }
        assertThrows(IllegalArgumentException::class.java) { template.copy(term = ServiceTerm(CycleUnit.MONTH, 0)) }
        assertThrows(IllegalArgumentException::class.java) { template.copy(amount = "123.4", currency = "JPY") }
        Unit
    }
}
