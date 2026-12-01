package icu.gxb.subtrace.domain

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
        assertNull(Billing.expiry(subscription, emptyList()))
        assertEquals(february, Billing.suggestedEnd(subscription, january))
        assertEquals(march, Billing.suggestedEnd(subscription, february))
        assertEquals(day("2025-03-12"), Billing.suggestedEnd(subscription, day("2025-02-12")))
        val leapYear = subscription.copy(startDay = day("2024-02-29"), cycleUnit = CycleUnit.YEAR)
        assertEquals(day("2028-02-29"), Billing.suggestedEnd(leapYear, day("2027-02-28")))

        val long = Payment("long", "sub", january, january, march, null)
        val short = Payment("short", "sub", february, february, february + 2, null)
        assertEquals(march, Billing.expiry(subscription, listOf(long, short)))
        assertEquals(march, Billing.nextPaymentStart(subscription, listOf(long, short)))
    }

    @Test
    fun dateOnlyUsesTheEnteredEndAndLaterRegisteredService() {
        val enteredEnd = day("2025-04-01")
        val sub = Subscription("sub", "通行证", startDay = enteredEnd, mode = TrackingMode.DATE_ONLY, expiryDay = enteredEnd)
        Billing.validate(LedgerState(subscriptions = mapOf(sub.id to sub)))
        assertNull(Billing.suggestedEnd(sub, enteredEnd))
        assertEquals(enteredEnd, Billing.expiry(sub, emptyList()))
        assertEquals(enteredEnd, Billing.nextPaymentStart(sub, emptyList()))
        val older = Payment("old", sub.id, enteredEnd - 10, enteredEnd - 10, enteredEnd - 5, cny("5"))
        val extension = Payment("new", sub.id, enteredEnd, enteredEnd, enteredEnd + 20, cny("9"))
        assertEquals(enteredEnd, Billing.expiry(sub, listOf(older, extension.copy(subscriptionId = "other"))))
        assertEquals(enteredEnd + 20, Billing.expiry(sub, listOf(older, extension)))
        assertThrows(IllegalArgumentException::class.java) {
            Billing.validate(LedgerState(subscriptions = mapOf(sub.id to sub.copy(expiryDay = null))))
        }
    }

    @Test
    fun unknownPaymentsKeepExpiryAndNetCostUsesRefunds() {
        val start = day("2025-03-01")
        val subscription = Subscription("sub", "视频订阅", startDay = start, standardPrice = cny("31"))
        val unknown = Payment("unknown", "sub", start, start, start + 5, null)
        val known = Payment("known", "sub", start + 5, start + 5, start + 10, cny("100"), refund = cny("25"))
        val payments = listOf(unknown, known)

        assertTrue(Billing.costUnknownOn(subscription, payments, start + 4))
        assertFalse(Billing.costUnknownOn(subscription, payments, start + 5))
        assertEquals(0, Billing.costOn(subscription, payments, start + 4).signum())
        assertEquals(0, Billing.costOn(subscription, payments, start + 5).compareTo(BigDecimal("15")))
        assertEquals(start + 10, Billing.expiry(subscription, payments))
        assertEquals(0, Billing.costOn(subscription, payments, start + 10).signum())
        assertEquals(0, Billing.costOn(subscription, payments, start + 11).signum())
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
        assertEquals(subscription, updated.subscriptions.getValue(subscription.id))
        assertEquals(start + 18, Billing.nextPaymentStart(subscription, updated.payments.values))
    }

    @Test
    fun bundleAllocatesEveryCentAndRetainsStablePaymentIds() {
        val start = day("2025-03-01")
        val bundle = Bundle("bundle", "联合会员", LedgerState().money("1.39", "USD", "10"), start, start, start + 30)
        val subscriptions = listOf("a", "b", "c", "d").map { Subscription(it, it, startDay = start) }
        val parts = subscriptions.mapIndexed { index, sub ->
            BundlePart(sub, start, start + 30, weight = cny("1"), fixed = if (index == 3) cny("2.13") else null)
        }
        val first = Billing.saveBundle(LedgerState(), bundle, parts)
        assertEquals(first, Billing.saveBundle(LedgerState(), bundle, parts))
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
    fun bundleKeepsUnknownSharesAndAllocatesTheRemainderWhenAPriceIsEntered() {
        val start = day("2025-03-01")
        val sub = Subscription("sub", "视频订阅", startDay = start)
        val bundle = Bundle("bundle", "联合会员", cny("10"), start, start, start + 30)

        val first = BundlePart(sub, start, start + 30)
        val fixed = BundlePart(sub.copy(id = "fixed"), start, start + 10, fixed = cny("3"))
        val state = Billing.saveBundle(LedgerState(), bundle, listOf(first, fixed))
        assertEquals(BigDecimal("7"), Billing.unallocated(bundle, state.payments.values))
        assertNull(state.payments.values.single { it.subscriptionId == sub.id }.amount)
        val third = first.copy(subscription = sub.copy(id = "third"))
        val updated = Billing.saveBundle(state, bundle, listOf(first.copy(weight = cny("4")), fixed, third))
        val shares = updated.payments.values.associateBy(Payment::subscriptionId)
        assertEquals("7", shares.getValue(sub.id).amount?.base)
        assertEquals("3", shares.getValue("fixed").amount?.base)
        assertNull(shares.getValue("third").amount)
        assertEquals(state.payments.values.single { it.subscriptionId == sub.id }.id, shares.getValue(sub.id).id)
        assertEquals(0, Billing.unallocated(bundle, updated.payments.values).signum())
        val detached = Billing.removeBundle(state, bundle.id)
        val member = detached.bundleReceipts.getValue(bundle.id).members.entries.single { it.value.subscriptionId == sub.id }
        val receipt = detached.bundleReceipts.getValue(bundle.id)
        val emptied = detached.copy(payments = emptyMap())
        val invalidRefund = Money("2", "USD", BookingTerms("CNY", settled = "0"))
        assertThrows(IllegalArgumentException::class.java) {
            val invalid = receipt.copy(members = receipt.members + (member.key to member.value.copy(refund = invalidRefund)))
            Billing.validate(emptied.copy(bundleReceipts = mapOf(bundle.id to invalid)))
        }
        val entered = detached.copy(subscriptions = detached.subscriptions + (sub.id to sub.copy(standardPrice = cny("4"))))
        val projected = Billing.retainReceiptFacts(entered)
        assertEquals("7", projected.payments.getValue(member.key).amount?.base)
        assertEquals("4", projected.bundleReceipts.getValue(bundle.id).members.getValue(member.key).weight?.amount)
    }

    @Test
    fun foreignMoneyUsesManualConversionFirstAndKeepsSnapshots() {
        val rates = mapOf("USD" to Rate("USD", "7.123"))
        val ledger = LedgerState(rates = rates)
        assertEquals("14.46", ledger.money("2.03", " usd ", null).base)
        assertEquals("12", ledger.money("2.03", "USD", "12").base)
        assertEquals("2.03", ledger.money("2.03", "", null).base)
        assertThrows(IllegalArgumentException::class.java) { LedgerState().money("2.03", "USD", null) }
    }

    private fun day(value: String): Long = LocalDate.parse(value).toEpochDay()

    private fun cny(value: String) = Money(value, "CNY", BookingTerms("CNY"))
}
