package icu.gxb.subtrace.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class LifetimeSubscriptionTest {
    @Test
    fun datedRenewalStaysVisibleUntilTheLaterLifetimeRightsBegin() {
        val start = 20_000L
        val end = start + 30
        val buyoutStart = end + 10
        val subscription = Subscription("app", "应用", startDay = start)
        val finite = Payment("finite", subscription.id, start, start, end)
        val later = Payment("buyout", subscription.id, start + 10, buyoutStart, null, lifetime = true)
        val rows = listOf(finite, later)
        assertEquals(end, reminderDate(subscription, rows, today = end - 1))
        assertEquals(end, Billing.expiry(subscription, rows, today = end + 1))
        assertFalse(subscription.isEffectiveOn(end + 1, rows))
        assertTrue(subscription.isEffectiveOn(buyoutStart, rows))
        assertNull(reminderDate(subscription, rows, today = buyoutStart))
        assertNull(reminderDate(subscription, listOf(finite, later.copy(startDay = end)), today = end - 1))
    }

    @Test
    fun mixedPurchaseCountsItsCashOnceAndOnlySpreadsTheFiniteShare() {
        val start = 20_000L
        val year = Subscription("year", "年费会员", startDay = start)
        val lifetime = Subscription("lifetime", "买断会员", startDay = start)
        val bundle = Bundle("both", "联合会员", Money("300", "CNY"), start, start, start + 30)
        val split = Billing.saveBundle(LedgerState(), bundle, listOf(
            BundlePart(year, start, start + 30, fixed = Money("120", "CNY")),
            BundlePart(lifetime, start, null, fixed = Money("180", "CNY"), lifetime = true),
        ))
        val lifetimeEntry = split.payments.values.single { it.subscriptionId == lifetime.id }
        val refund = lifetimeEntry.copy(refund = Money("20", "CNY"), refundDay = start + 50)
        val recorded = split.savePayment(refund, lifetimeEntry)
        val archivedReceipt = Billing.removeBundle(recorded, bundle.id)
        for (state in listOf(recorded, archivedReceipt)) {
            Billing.validate(state)
            val report = Reports.calculate(state, start, start + 60)
            assertEquals(listOf("300", "-20"), report.payments.map { it.amount.stripTrailingZeros().toPlainString() })
            assertEquals(0, report.totalAmortized.compareTo(BigDecimal("120")))
            assertTrue(lifetime.isEffectiveOn(start + 55, state.payments.values))
            assertNull(reminderDate(lifetime, state.payments.values))
        }
    }

    @Test
    fun buyoutEndsTheOldPlanAndKeepsPaymentsAndRefundsOnTheirActualDates() {
        val start = 20_000L
        val bought = start + 60
        val refundDay = bought + 4
        val end = bought + 10
        val subscription = Subscription("app", "应用", startDay = start, estimateFirstRenewal = true)
        val yearly = Payment("year", subscription.id, start, start, start + 120, Money("120", "CNY"), planName = "年费")
        val lifetime = Payment("lifetime", subscription.id, bought, bought, end, Money("260", "CNY"), Money("15", "CNY"),
            planName = "终身", upgrade = PlanUpgrade(yearly.id, "年费", Money("40", "CNY")), lifetime = true, refundDay = refundDay)
        val payments = listOf(yearly, lifetime)
        val state = LedgerState(subscriptions = mapOf(subscription.id to subscription), payments = payments.associateBy(Payment::id))
        Billing.validate(state)
        assertEquals(bought, Billing.effectiveEnd(subscription, yearly, payments))
        assertNull(reminderDate(subscription, payments))
        assertTrue(subscription.isEffectiveOn(end - 1, payments))
        assertFalse(subscription.isEffectiveOn(end, payments))
        val report = Reports.calculate(state, start, end + 1)
        assertEquals(listOf(start, bought, refundDay), report.payments.map(ReportPayment::day))
        assertEquals(listOf("120", "260", "-15"), report.payments.map { it.amount.stripTrailingZeros().toPlainString() })
        assertEquals(0, report.totalAmortized.compareTo(BigDecimal("80")))
        assertEquals(0, Billing.upgradeBreakdown(subscription, payments, lifetime.id)?.transfer?.compareTo(BigDecimal("40")))
    }
}
