package icu.gxb.subtrace.domain

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class SubscriptionChangesTest {
    @Test
    fun categoryChangeRequiresCurrentMembersAndTheRequestedKindOfDestination() {
        val member = Subscription("video", "视频", "影音", startDay = 10)
        val added = Subscription("music", "音乐", "影音", startDay = 10)
        val destination = Subscription("game", "游戏", "娱乐", startDay = 10)
        val ledger = LedgerState(subscriptions = listOf(member, added, destination).associateBy(Subscription::id))
        val members = setOf(member.id, added.id)

        assertThrows(IllegalArgumentException::class.java) {
            ledger.changeSubscriptionCategory("影音", "娱乐", setOf(member.id), merging = true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ledger.changeSubscriptionCategory("影音", "娱乐", members, merging = false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ledger.changeSubscriptionCategory("影音", "媒体", members, merging = true)
        }
        val merged = ledger.changeSubscriptionCategory("影音", "娱乐", members, merging = true)
        assertEquals(3, merged.subscriptions.values.subscriptionCategories().getValue("娱乐").size)
    }

    @Test
    fun capturedEntriesProduceTheSameLedgerAndRetriesDoNotDuplicatePayments() {
        val subscription = Subscription("video", "视频", startDay = 10)
        val empty = LedgerState()
        val first = Payment("initial-payment", subscription.id, 11, 10, 40, Money("19", "CNY"))
        val opened = empty.saveSubscription(subscription, null, first)
        assertEquals(opened, empty.saveSubscription(subscription, null, first))
        assertSame(opened, opened.saveSubscription(subscription, null, first))
        assertEquals(subscription, opened.subscriptions.getValue(subscription.id))
        assertEquals(40L, Billing.nextPaymentStart(subscription, opened.payments.values))

        val renewal = Payment("renewal", subscription.id, 41, 40, 70, null)
        val renewed = opened.savePayment(renewal, null)
        assertEquals(renewed, opened.savePayment(renewal, null))
        assertSame(renewed, renewed.savePayment(renewal, null))
        assertEquals(subscription, renewed.subscriptions.getValue(subscription.id))
        assertEquals(70L, Billing.nextPaymentStart(subscription, renewed.payments.values))
        val corrected = renewal.copy(amount = Money("22", "CNY"))
        val known = renewed.savePayment(corrected, renewal)
        assertEquals(2, known.payments.size)
        assertEquals(1, opened.payments.size)
        assertEquals(10L, Billing.nextPaymentStart(subscription, emptyList()))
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
