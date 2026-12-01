package icu.gxb.subtrace.ui

import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionDirectoryTest {
    private val sub = Subscription("video", "视频", startDay = 0)

    @Test
    fun expiryAndUnknownAmountsSortLastInBothDirections() {
        val lower = SubscriptionRow(sub, 10, "1".toBigDecimal(), 0)
        val higher = SubscriptionRow(sub.copy(id = "music", name = "音乐"), 20, "2".toBigDecimal(), 0)
        val unknown = SubscriptionRow(sub.copy(id = "other", name = "其他"), null, null, 1)
        val rows = listOf(unknown, higher, lower)
        for (sort in listOf(SubscriptionSort.EXPIRY, SubscriptionSort.DAILY, SubscriptionSort.MONTHLY)) {
            assertEquals(listOf(lower, higher, unknown), rows.sortedWith(subscriptionOrder(sort, true)))
            assertEquals(listOf(higher, lower, unknown), rows.sortedWith(subscriptionOrder(sort, false)))
        }
        assertTrue(lower.matches(SubscriptionFilter.EXPIRED, 10))
        assertFalse(lower.matches(SubscriptionFilter.ACTIVE, 10))
        assertTrue(higher.matches(SubscriptionFilter.DUE, 10))
        assertTrue(unknown.matches(SubscriptionFilter.UNKNOWN, 10))
        assertFalse(lower.copy(subscription = sub.copy(status = SubscriptionStatus.ARCHIVED)).matches(SubscriptionFilter.ALL, 10))
    }

    @Test
    fun nestedServicePeriodsDoNotProduceFalseGapsAndFiltersUsePaymentDate() {
        val a = Payment("a", sub.id, 12, 0, 10, null, source = PaymentSource.PROMO, note = "折扣")
        val b = a.copy(id = "b", paidDay = 13, startDay = 1, endDay = 2, source = PaymentSource.MANUAL)
        val c = a.copy(id = "c", paidDay = 14, startDay = 6, endDay = 7)
        val d = a.copy(id = "d", paidDay = 15, startDay = 12, endDay = 14)
        val rows = listOf(d, a, b, c)
        assertEquals(listOf(ServiceBreak(1, 2, true), ServiceBreak(6, 7, true), ServiceBreak(10, 12, false)), serviceBreaks(rows))
        assertEquals(listOf(a, c), matchingPayments(rows, " 折扣 ", PaymentSource.PROMO, 12, 14))
    }

    @Test
    fun cancellationRetainsPastEstimatesAndPurchasedFutureCoverage() {
        val inactive = sub.copy(cycleUnit = CycleUnit.FIXED_DAYS, cycleCount = 5, standardPrice = Money("10", "CNY"),
            status = SubscriptionStatus.CANCELLED, inactiveSinceDay = 8)
        val paid = Payment("paid", sub.id, 1, 12, 15, Money("9", "CNY"))
        assertTrue(Billing.costOn(inactive, listOf(paid), 7).compareTo("2".toBigDecimal()) == 0)
        assertEquals(0, Billing.costOn(inactive, listOf(paid), 8).signum())
        assertTrue(Billing.costOn(inactive, listOf(paid), 13).compareTo("3".toBigDecimal()) == 0)
        assertEquals(0, Billing.costOn(inactive, listOf(paid), 16).signum())
        assertEquals(15L, Billing.expiry(inactive, listOf(paid), 16))
        assertNull(Billing.expiry(inactive, emptyList(), 8))
    }
}
