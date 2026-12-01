package com.gggxbbb.subtrace.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class BillingTest {
    @Test
    fun rejectsCyclesOutsideTheCalendarBeforeSaving() {
        val subscription = Subscription(
            "sub", "视频订阅", startDay = day("2025-01-31"), cycleUnit = CycleUnit.YEAR, cycleCount = Int.MAX_VALUE,
        )
        assertThrows(IllegalArgumentException::class.java) {
            Billing.validate(LedgerState(subscriptions = mapOf(subscription.id to subscription)))
        }
    }

    @Test
    fun calendarBoundariesPreserveOriginalDayAndActualEndWins() {
        val january = day("2025-01-31")
        val february = day("2025-02-28")
        val march = day("2025-03-31")
        val subscription = Subscription("sub", "视频订阅", startDay = january)
        assertEquals(february, Billing.advance(january, CycleUnit.MONTH, 1))
        assertEquals(march, Billing.advance(january, CycleUnit.MONTH, 1, 2))
        assertEquals(day("2028-02-29"), Billing.advance(day("2024-02-29"), CycleUnit.YEAR, 1, 4))
        assertEquals(february, Billing.expiry(subscription, emptyList(), february))
        assertEquals(march, Billing.expiry(subscription, emptyList(), february + 1))

        val long = Payment("long", "sub", january, january, march, null)
        val short = Payment("short", "sub", february, february, february + 2, null)
        assertEquals(march, Billing.expiry(subscription, listOf(long, short), march + 1))
        assertEquals(march, Billing.nextPaymentStart(subscription, listOf(long, short), march + 1))
    }

    @Test
    fun unknownPaymentsKeepExpiryAndNetCostUsesRefunds() {
        val start = day("2025-03-01")
        val subscription = Subscription("sub", "视频订阅", startDay = start, standardPrice = cny("31"))
        val unknown = Payment("unknown", "sub", start, start, start + 5, null)
        val known = Payment("known", "sub", start + 5, start + 5, start + 10, cny("100"), refundedBase = "25")
        val payments = listOf(unknown, known)

        assertTrue(Billing.costUnknownOn(subscription, payments, start + 4))
        assertFalse(Billing.costUnknownOn(subscription, payments, start + 5))
        assertEquals(0, Billing.costOn(subscription, payments, start + 4).signum())
        assertEquals(0, Billing.costOn(subscription, payments, start + 5).compareTo(BigDecimal("15")))
        assertEquals(start + 10, Billing.expiry(subscription, payments, start + 10))
        assertEquals(0, Billing.costOn(subscription, payments, start + 10).signum())
        assertTrue(Billing.costOn(subscription, payments, start + 11).signum() > 0)
    }

    @Test
    fun rechainPreservesPaidDateAndServiceDuration() {
        val start = day("2025-03-01")
        val subscription = Subscription("sub", "视频订阅", startDay = start)
        val first = Payment("first", "sub", start, start, start + 5, cny("30"))
        val second = Payment("second", "sub", start + 7, start + 8, start + 17, cny("60"))
        val third = Payment("third", "sub", start + 16, start + 16, start + 20, cny("20"))
        val state = LedgerState(
            subscriptions = mapOf(subscription.id to subscription),
            payments = listOf(first, second, third).associateBy(Payment::id),
        )

        val updated = Billing.rechain(state, subscription.id, first.id)

        assertEquals(first, updated.payments[first.id])
        assertEquals(second.copy(startDay = start + 5, endDay = start + 14), updated.payments[second.id])
        assertEquals(third.copy(startDay = start + 14, endDay = start + 18), updated.payments[third.id])
        assertEquals(start + 18, updated.subscriptions.getValue(subscription.id).anchorDay)
    }

    @Test
    fun bundleAllocatesEveryCentAndRetainsStablePaymentIds() {
        val start = day("2025-03-01")
        val bundle = Bundle("bundle", "联合会员", Money("1.39", "USD", "10"), start, start, start + 30)
        val subscriptions = listOf("a", "b", "c", "d").map { Subscription(it, it, startDay = start) }
        val parts = subscriptions.mapIndexed { index, sub ->
            BundlePart(sub, start, start + 30, weightBase = "1", fixedBase = if (index == 3) "2.13" else null)
        }
        val first = Billing.saveBundle(LedgerState(), bundle, parts)
        val payments = first.payments.values.associateBy(Payment::subscriptionId)
        assertEquals(listOf("2.63", "2.62", "2.62", "2.13"), subscriptions.map { payments.getValue(it.id).amount?.base })
        assertEquals(0, payments.values.sumOf { requireNotNull(it.amount).amount.toBigDecimal() }.compareTo(BigDecimal("1.39")))
        val second = Billing.saveBundle(first, bundle.copy(name = "联合会员续费"), parts.reversed())
        assertEquals(first.payments.keys, second.payments.keys)
        assertEquals(payments.getValue("a").amount, second.payments.getValue(payments.getValue("a").id).amount)

        val detached = Billing.removeBundle(second, bundle.id)
        Billing.validate(detached)
        assertNull(detached.bundles[bundle.id])
        assertEquals(second.subscriptions, detached.subscriptions)
        for (payment in detached.payments.values) {
            assertNull(payment.bundleId)
            assertNotNull(payment.amount)
            assertEquals(PaymentSource.BUNDLE, payment.source)
        }
    }

    @Test
    fun positiveUnallocatedBundlePriceRequiresWeightsOrManualAmounts() {
        val start = day("2025-03-01")
        val sub = Subscription("sub", "视频订阅", startDay = start)
        val bundle = Bundle("bundle", "联合会员", cny("10"), start, start, start + 30)

        assertThrows(IllegalArgumentException::class.java) {
            Billing.saveBundle(LedgerState(), bundle, listOf(BundlePart(sub, start, start + 30)))
        }
    }

    @Test
    fun foreignMoneyUsesManualConversionFirstAndKeepsSnapshots() {
        val rates = mapOf("USD" to Rate("USD", "7.123"))
        assertEquals(Money("2.03", "USD", "14.46"), Billing.money("2.03", " usd ", null, rates))
        assertEquals(Money("2.03", "USD", "12"), Billing.money("2.03", "USD", "12", rates))
        assertEquals(Money("2.03", "CNY", "2.03"), Billing.money("2.03", "", null, emptyMap()))
        assertThrows(IllegalArgumentException::class.java) { Billing.money("2.03", "USD", null, emptyMap()) }
    }

    private fun day(value: String): Long = LocalDate.parse(value).toEpochDay()

    private fun cny(value: String) = Money(value, "CNY", value)
}
