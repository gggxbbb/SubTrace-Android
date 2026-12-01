package icu.gxb.subtrace.domain

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class SubscriptionChangesTest {
    @Test
    fun capturedEntriesProduceTheSameLedgerAndRetriesDoNotDuplicatePayments() {
        val subscription = Subscription("video", "视频", startDay = 10, anchorDay = 15)
        val empty = LedgerState()
        val first = Payment("initial-payment", subscription.id, 11, 10, 40, Money("19", "CNY"))
        val opened = empty.saveSubscription(subscription, null, first)
        assertEquals(opened, empty.saveSubscription(subscription, null, first))
        assertSame(opened, opened.saveSubscription(subscription, null, first))
        assertEquals(subscription.anchorDay, opened.subscriptions.getValue(subscription.id).anchorDay)
        assertEquals(40L, Billing.nextPaymentStart(subscription, opened.payments.values, 10))

        val renewal = Payment("renewal", subscription.id, 41, 40, 70, null)
        val renewed = opened.savePayment(renewal, null)
        assertEquals(renewed, opened.savePayment(renewal, null))
        assertSame(renewed, renewed.savePayment(renewal, null))
        assertEquals(subscription.anchorDay, renewed.subscriptions.getValue(subscription.id).anchorDay)
        assertEquals(70L, Billing.nextPaymentStart(subscription, renewed.payments.values, 10))
        val corrected = renewal.copy(amount = Money("22", "CNY"))
        val known = renewed.savePayment(corrected, renewal)
        assertEquals(2, known.payments.size)
        assertEquals(1, opened.payments.size)
        assertEquals(15L, Billing.nextPaymentStart(subscription, emptyList(), 71))
        assertThrows(IllegalArgumentException::class.java) {
            known.savePayment(renewal.copy(note = "旧表单"), renewal)
        }
    }

    @Test
    fun refundPreservesCurrencyAndConversionWhenDisplayCurrencyChanges() {
        val ledger = LedgerState()
        val refund = ledger.money("2", "USD", "14.50")
        val payment = Payment("p", "sub", 1, 1, 10, ledger.money("30", "CNY", null), refund = refund)
        val stored = Json.encodeToString(payment)
        assertEquals(refund, Json.decodeFromString<Payment>(stored).refund)
        val afterSwitch = ledger.switchBase("EUR", "8")
        assertEquals("USD", payment.refund?.currency)
        assertEquals("2", payment.refund?.amount)
        assertEquals("14.5", payment.refund?.entryBase)
        assertEquals(0, afterSwitch.fx.display(Billing.paidNet(payment)).compareTo("1.9375".toBigDecimal()))
    }
}
