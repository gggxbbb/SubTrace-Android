package icu.gxb.subtrace.ui

import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.domain.ledgerOverview
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class OverviewTest {
    private val day = LocalDate.of(2026, 3, 3).toEpochDay()
    private val subscription = Subscription(id = "music", name = "音乐会员", startDay = day - 10, mode = TrackingMode.MANUAL, autoRenew = false)
    private val state = LedgerState(subscriptions = mapOf(subscription.id to subscription))

    @Test
    fun nearExpiryAndMissingPaymentHaveDirectActions() {
        val payment = Payment("first", subscription.id, day - 10, day - 10, day + 1, null)
        val overview = ledgerOverview(state.copy(payments = mapOf(payment.id to payment)), day)
        val lines = summaryLines(overview, day)
        assertEquals(listOf("音乐会员明天到期，需手动续费", "有 1 笔付款待补金额"), lines.map { it.text })
        assertEquals(listOf(subscription.id, subscription.id), lines.map { it.subscriptionId })
    }

    @Test
    fun comparesTheSameElapsedPartOfEachMonthAndUsesNetPayments() {
        val first = Payment("feb", subscription.id, LocalDate.of(2026, 2, 2).toEpochDay(), day - 28, day - 25, Money("18", "CNY"))
        val second = Payment("mar", subscription.id, day, day, day + 35, Money("28", "CNY"), refund = Money("2", "CNY"))
        val overview = ledgerOverview(state.copy(payments = listOf(first, second).associateBy { it.id }), day)
        assertEquals("本月已付 ¥26.00，较上月同期多 ¥8.00", summaryLines(overview, day).single().text)
        assertEquals(30, overview.recent.days.size)
    }
}
