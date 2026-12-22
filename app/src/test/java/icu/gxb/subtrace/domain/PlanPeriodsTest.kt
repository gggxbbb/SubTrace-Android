package icu.gxb.subtrace.domain

import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanPeriodsTest {
    private fun day(date: String) = LocalDate.parse(date).toEpochDay()
    private fun money(value: String) = Money(value, "CNY")
    private val start = day("2028-01-01")
    private val change = day("2028-07-02")
    private val subscription = Subscription("s", "云服务", startDay = start, mode = TrackingMode.MANUAL)
    private val lite = Payment("lite", subscription.id, start, start, day("2029-01-01"), money("100"), planName = "Lite")
    private fun standard(cash: String?, credit: String?) =
        Payment("standard", subscription.id, change - 3, change, day("2029-07-02"), cash?.let(::money),
            planName = "Standard", upgrade = PlanUpgrade(lite.id, "Lite", credit?.let(::money)))

    private fun amount(expected: String, actual: BigDecimal?) {
        assertEquals(expected, 0, requireNotNull(actual).compareTo(expected.toBigDecimal()))
    }

    @Test
    fun fullPartialAndPromotionalCreditsPreserveHistoricalCostAndCash() {
        val scenarios = listOf(
            listOf("150", "50", "50", "0", "0"),
            listOf("160", "40", "40", "10", "0"),
            listOf("140", "60", "50", "0", "10"),
        )
        for ((cash, credit, transfer, loss, discount) in scenarios) {
            val target = standard(cash, credit)
            val rows = listOf(target, lite)
            val result = requireNotNull(Billing.upgradeBreakdown(subscription, rows, target.id))
            amount("50", result.remaining)
            amount(transfer, result.transfer)
            amount(loss, result.loss)
            amount(discount, result.discount)
            amount((cash.toBigDecimal() + transfer.toBigDecimal()).toPlainString(), result.cost)
            val parts = Billing.costSegments(subscription, rows, start, requireNotNull(target.endDay))
            val old = parts.single { it.paymentId == lite.id && !it.upgradeLoss }
            amount("50", old.net)
            assertEquals(change, old.endDay)
            assertEquals(Billing.costOn(subscription, listOf(lite), change - 1), Billing.costOn(subscription, rows, change - 1))
            amount(("100".toBigDecimal() + cash.toBigDecimal()).toPlainString(), parts.sumOf { it.net })
            assertEquals(change - 3, target.paidDay)
            amount(cash, Billing.paidNet(target))
        }
    }

    @Test
    fun unknownCreditPreservesUnknownTransferAndBlankCashCreatesNoCashAmount() {
        val dates = standard(null, null)
        val result = requireNotNull(Billing.upgradeBreakdown(subscription, listOf(lite, dates), dates.id))
        amount("50", result.remaining)
        assertNull(result.cost)
        assertNull(result.transfer)
        assertNull(result.loss)
        assertNull(result.discount)
        assertNull(dates.amount)
        val zero = standard("0", "0")
        val noCredit = requireNotNull(Billing.upgradeBreakdown(subscription, listOf(lite, zero), zero.id))
        amount("0", noCredit.cost)
        amount("50", noCredit.loss)
        val noCash = zero.copy(amount = null)
        assertNull(Billing.upgradeBreakdown(subscription, listOf(lite, noCash), noCash.id)?.cost)
        assertTrue(Billing.costSegments(subscription, listOf(lite, noCash), change + 1, requireNotNull(noCash.endDay)).isEmpty())
        val dateOnly = subscription.copy(mode = TrackingMode.DATE_ONLY, expiryDay = lite.endDay)
        val paid = standard("150", "50").copy(upgrade = PlanUpgrade(null, "Lite", money("50")))
        val oldDate = requireNotNull(Billing.upgradeBreakdown(dateOnly, listOf(paid), paid.id))
        assertNull(oldDate.remaining)
        assertNull(oldDate.discount)
        amount("150", oldDate.cost)
        val noPrices = paid.copy(amount = null)
        assertNull(Billing.upgradeBreakdown(dateOnly, listOf(noPrices), paid.id)?.cost)
        assertTrue(Billing.costSegments(dateOnly, listOf(noPrices), start, requireNotNull(paid.endDay)).isEmpty())
    }

    @Test
    fun chainedUpgradesUsePreviouslyTransferredCostAndKeepIndependentRights() {
        val old = lite.copy(startDay = 0, endDay = 20, paidDay = 0)
        val middle = standard("150", "50").copy(startDay = 10, endDay = 30, paidDay = 9)
        val last = middle.copy(id = "pro", planName = "Pro", paidDay = 20, startDay = 20, endDay = 25,
            amount = money("75"), upgrade = PlanUpgrade(middle.id, "Standard", money("100")))
        val separate = old.copy(id = "other", startDay = 5, endDay = 35, amount = money("30"), planName = "附加包")
        val rows = listOf(last, middle, old)
        val ledger = LedgerState(mapOf(subscription.id to subscription), rows.associateBy(Payment::id))
        Billing.validate(ledger)
        amount("100", Billing.upgradeBreakdown(subscription, rows, last.id)?.transfer)
        amount("175", Billing.upgradeBreakdown(subscription, rows, last.id)?.cost)
        assertEquals(25L, Billing.expiry(subscription, rows))
        assertTrue(subscription.isEffectiveOn(24, rows))
        assertFalse(subscription.isEffectiveOn(25, rows))
        assertEquals("Standard", Billing.currentPlan(subscription, rows, 19))
        assertEquals("Pro", Billing.currentPlan(subscription, rows, 20))
        assertEquals(listOf(old.id, separate.id), Billing.upgradeSources(subscription, listOf(old, separate), 10).map { it.paymentId })
        assertEquals(35L, Billing.expiry(subscription, rows + separate))
        amount("355", Billing.costSegments(subscription, rows + separate, 0, 35).sumOf { it.net })
        assertThrows(IllegalArgumentException::class.java) {
            ledger.savePayment(last.copy(id = "another", upgrade = PlanUpgrade(old.id, "Lite")), null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Billing.validate(ledger.copy(payments = ledger.payments - old.id))
        }
    }

    @Test
    fun dateOnlySourceDoesNotReturnAfterShorterUpgradeExpires() {
        val legacy = subscription.copy(mode = TrackingMode.DATE_ONLY, expiryDay = lite.endDay)
        val target = standard(null, null).copy(endDay = change + 20, upgrade = PlanUpgrade(null, "Lite"))
        val ledger = LedgerState(mapOf(legacy.id to legacy), mapOf(target.id to target))
        Billing.validate(ledger)
        assertEquals(listOf(null), Billing.upgradeSources(legacy, emptyList(), change).map { it.paymentId })
        assertTrue(legacy.isEffectiveOn(change - 1, listOf(target)))
        assertTrue(legacy.isEffectiveOn(change, listOf(target)))
        assertFalse(legacy.isEffectiveOn(change + 20, listOf(target)))
        assertEquals(change + 20, reminderDate(legacy, listOf(target)))
        assertThrows(IllegalArgumentException::class.java) { ledger.savePayment(target.copy(id = "again"), null) }
    }

    @Test
    fun derivesCalendarPeriodsWithOriginalAnchorAndLeavesOnlyExpiryUnspecified() {
        val january = day("2025-01-31")
        val february = day("2025-02-28")
        val march = day("2025-03-31")
        val first = lite.copy(startDay = january, endDay = february)
        assertEquals(march, Billing.renewalEnd(subscription, listOf(first), february, "Lite"))
        assertEquals(march, Billing.renewalEnd(subscription, listOf(first), february, "Lite", ServiceTerm(CycleUnit.MONTH)))
        assertEquals(day("2025-03-28"), Billing.renewalEnd(subscription, listOf(first), february, "Lite",
            ServiceTerm(CycleUnit.MONTH), upgrade = true, sourcePaymentId = first.id))
        val second = first.copy(id = "second", startDay = february, endDay = march, term = ServiceTerm(CycleUnit.MONTH))
        assertEquals(day("2025-04-30"), Billing.renewalEnd(subscription, listOf(first, second), march))
        val dates = first.copy(amount = null, startDay = february + 1, onlyExpiry = true)
        Billing.validate(LedgerState(mapOf(subscription.id to subscription), mapOf(dates.id to dates)))
        assertNull(Billing.renewalEnd(subscription, listOf(dates), february + 10))
        assertEquals(february, Billing.expiry(subscription, listOf(dates)))
    }

    @Test
    fun prepaidRightsCarryTheirEntireCostAndUnpricedRightsRemainSelectable() {
        val future = lite.copy(paidDay = 1, startDay = 20, endDay = 40)
        val next = standard("10", "100").copy(paidDay = 2, startDay = 5, endDay = 15)
        val purchased = listOf(future, next)
        val state = LedgerState(mapOf(subscription.id to subscription), purchased.associateBy(Payment::id))
        Billing.validate(state)
        amount("100", Billing.upgradeBreakdown(subscription, purchased, next.id)?.remaining)
        amount("110", Billing.upgradeBreakdown(subscription, purchased, next.id)?.cost)
        assertEquals(15L, Billing.expiry(subscription, purchased))
        assertFalse(subscription.isEffectiveOn(22, purchased))
        assertEquals(future.id, Billing.upgradeSources(subscription, listOf(future.copy(amount = null)), 5).single().paymentId)
        assertTrue(Billing.upgradeSources(subscription, listOf(future.copy(paidDay = 6)), 5).isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            Billing.validate(state.copy(payments = state.payments + (future.id to future.copy(paidDay = 6))))
        }
        val undone = state.copy(payments = state.payments - next.id)
        Billing.validate(undone)
        assertEquals(40L, Billing.expiry(subscription, undone.payments.values))
        assertTrue(subscription.isEffectiveOn(22, undone.payments.values))
        assertFalse(subscription.withStatus(SubscriptionStatus.CANCELLED).isEffectiveOn(22, undone.payments.values))
        amount("100", Billing.costSegments(subscription, undone.payments.values, 1, 40).sumOf { it.net })
    }

    @Test
    fun bundleSharesCanBecomeKnownAfterUpgradeAndSurviveRemovalOfTheBundle() {
        val extra = subscription.copy(id = "extra", name = "附加服务")
        val bundle = Bundle("bundle", "联名会员", money("200"), start, start, lite.endDay)
        val first = BundlePart(subscription, start, lite.endDay)
        val second = BundlePart(extra, start, lite.endDay)
        val bought = Billing.saveBundle(LedgerState(), bundle, listOf(first, second))
        val member = bought.payments.values.single { it.subscriptionId == subscription.id }
        val target = standard("150", "50").copy(upgrade = PlanUpgrade(member.id, "Lite", money("50")))
        val upgraded = bought.savePayment(target, null)
        amount("150", Billing.upgradeBreakdown(subscription, upgraded.payments.values, target.id)?.cost)
        val settled = Billing.saveBundle(upgraded, bundle, listOf(first.copy(weight = money("1")), second.copy(weight = money("1"))))
        amount("200", Billing.upgradeBreakdown(subscription, settled.payments.values, target.id)?.cost)
        val detached = Billing.removeBundle(settled, bundle.id)
        Billing.validate(detached)
        amount("200", Billing.upgradeBreakdown(subscription, detached.payments.values, target.id)?.cost)
        val report = Reports.calculate(detached, start, requireNotNull(target.endDay))
        amount("350", report.totalPaid)
        amount("350", report.totalAmortized)
    }

    @Test
    fun actualForeignSettlementsAndRefundsRemainTraceableAcrossCurrencyChanges() {
        val original = lite.copy(amount = Money("15", "USD", BookingTerms("CNY", settled = "108")), refund = money("8"))
        val target = standard(null, null).copy(
            amount = Money("30", "USD", BookingTerms("CNY", settled = "160")),
            refund = Money("1", "USD", BookingTerms("CNY", settled = "7")),
            upgrade = PlanUpgrade(original.id, "Lite", Money("6", "EUR", BookingTerms("CNY", settled = "40"))))
        val state = LedgerState(mapOf(subscription.id to subscription), listOf(original, target).associateBy(Payment::id))
        Billing.validate(state)
        val detail = requireNotNull(Billing.upgradeBreakdown(subscription, state.payments.values, target.id))
        amount("50", detail.remaining)
        amount("40", detail.transfer)
        amount("10", detail.loss)
        amount("193", detail.cost)
        val foreign = state.switchBase("USD", "10")
        val report = Reports.calculate(foreign, start, requireNotNull(target.endDay))
        amount("25.3", report.totalPaid)
        amount("25.3", report.totalAmortized)
        assertEquals(state.payments, foreign.payments)
    }

    @Test
    fun leapYearRenewalHonorsHistoricalCycleEvenAfterAShortPromotionalPeriod() {
        val anchor = day("2024-02-29")
        val yearly = subscription.copy(startDay = anchor, mode = TrackingMode.CYCLE, cycleUnit = CycleUnit.YEAR)
        val short = lite.copy(planName = null, startDay = day("2026-12-01"), endDay = day("2027-02-28"))
        assertEquals(day("2028-02-29"), Billing.renewalEnd(yearly, listOf(short), requireNotNull(short.endDay)))
    }

    @Test
    fun detailChangesFromLegacyMonthlyToAnnualOnlyWhenUpgradeTakesEffect() {
        val monthly = subscription.copy(mode = TrackingMode.CYCLE, cycleUnit = CycleUnit.MONTH, standardPrice = money("100"))
        val original = lite.copy(amount = null, planName = null, term = null)
        val yearly = ServiceTerm(CycleUnit.YEAR)
        val upgraded = standard("150", "50").copy(term = yearly)
        val rows = listOf(original, upgraded)
        assertEquals(CurrentPlan("Lite", ServiceTerm(CycleUnit.MONTH), money("100")), Billing.currentPlanDetails(monthly, rows, requireNotNull(upgraded.paidDay)))
        assertEquals(CurrentPlan("Standard", yearly), Billing.currentPlanDetails(monthly, rows, upgraded.startDay))
        assertEquals(CurrentPlan("Standard", null), Billing.currentPlanDetails(monthly, listOf(original, upgraded.copy(term = null)), change))
        val upgradedEnd = requireNotNull(upgraded.endDay)
        assertEquals(CurrentPlan("Standard", null), Billing.currentPlanDetails(monthly, rows, upgradedEnd))
        assertEquals(CurrentPlan(monthly.name, ServiceTerm(CycleUnit.MONTH), money("100")), Billing.currentPlanDetails(monthly, emptyList(), change))
        assertEquals(money("100"), Billing.renewalAmount(monthly, rows, change - 1, "Lite"))
        assertNull(Billing.renewalAmount(monthly, rows, upgradedEnd, "Standard"))
        val normal = upgraded.copy(id = "normal", paidDay = upgradedEnd, startDay = upgradedEnd,
            endDay = day("2030-07-02"), amount = money("190"), upgrade = null)
        assertEquals(money("190"), Billing.renewalAmount(monthly, rows + normal, requireNotNull(normal.endDay), "Standard"))
        assertNull(Billing.currentPlanDetails(monthly, rows + normal, normal.startDay).standardPrice)
        assertEquals(money("100"), monthly.standardPrice)
    }
}
