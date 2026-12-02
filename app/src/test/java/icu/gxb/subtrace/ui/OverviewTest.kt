package icu.gxb.subtrace.ui

import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundlePart
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Reports
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.domain.ledgerOverview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class OverviewTest {
    private val day = LocalDate.of(2026, 3, 3).toEpochDay()
    private val subscription = Subscription(id = "music", name = "音乐会员", startDay = day - 10, mode = TrackingMode.MANUAL)
    private val state = LedgerState(subscriptions = mapOf(subscription.id to subscription))

    @Test
    fun nearExpiryAndMissingPaymentHaveDirectActions() {
        val payment = Payment("first", subscription.id, day - 10, day - 10, day + 1, null)
        val overview = ledgerOverview(state.copy(payments = mapOf(payment.id to payment)), day)
        val lines = summaryLines(overview, day)
        assertEquals(listOf("音乐会员明天到期，续费后请登记", "有 1 笔付款待补金额"), lines.map { it.text })
        assertEquals(listOf(subscription.id, subscription.id), lines.map { it.subscriptionId })
    }

    @Test
    fun unknownDailyCostFollowsReportSelectionIndependentlyOfPendingPaymentTasks() {
        val unknown = Payment("unknown", subscription.id, day, day, day + 2)
        fun overview(sub: Subscription) = ledgerOverview(LedgerState(mapOf(sub.id to sub), mapOf(unknown.id to unknown)), day)
        val archived = overview(subscription.copy(status = SubscriptionStatus.ARCHIVED, reportIncluded = true))
        assertTrue(archived.hasUnknownCostToday)
        assertTrue(archived.missingPayments.isEmpty())
        val excluded = overview(subscription.copy(reportIncluded = false))
        assertFalse(excluded.hasUnknownCostToday)
        assertEquals(listOf(unknown), excluded.missingPayments)
        val bundle = Bundle("bundle", "联合会员", Money("10", "CNY"), day, day, day + 2)
        val unallocated = Billing.saveBundle(state, bundle, listOf(BundlePart(subscription, day, day + 2)))
        val current = ledgerOverview(unallocated, day)
        assertTrue(current.hasUnknownCostToday)
        assertTrue(current.missingPayments.isEmpty())
        assertFalse(ledgerOverview(unallocated, day + 2).hasUnknownCostToday)
    }

    @Test
    fun comparesTheSameElapsedPartOfEachMonthAndUsesNetPayments() {
        val first = Payment("feb", subscription.id, LocalDate.of(2026, 2, 2).toEpochDay(), day - 28, day - 25, Money("18", "CNY"))
        val second = Payment("mar", subscription.id, day, day, day + 35, Money("28", "CNY"), refund = Money("2", "CNY"))
        val overview = ledgerOverview(state.copy(payments = listOf(first, second).associateBy { it.id }), day)
        assertEquals("¥26.00", displayAmount(overview.monthPaid, overview.currency))
        assertEquals("较上月同期多 ¥8.00", summaryLines(overview, day).single().text)
        assertEquals(30, overview.recent.days.size)
    }

    @Test
    fun separatesBrandNamesFromNumericCountdowns() {
        val spotify = subscription.copy(name = "Spotify")
        val payment = Payment("first", spotify.id, day - 4, day - 4, day + 3, Money("18", "CNY"))
        val ledger = LedgerState(subscriptions = mapOf(spotify.id to spotify), payments = mapOf(payment.id to payment))
        assertEquals("Spotify 3 天后到期，续费后请登记", summaryLines(ledgerOverview(ledger, day), day).first().text)
    }

    @Test
    fun cycleFrequenciesUseNaturalChineseUnits() {
        assertEquals("每月", cycleFrequency(CycleUnit.MONTH, 1))
        assertEquals("每 3 个月", cycleFrequency(CycleUnit.MONTH, 3))
        assertEquals("每 14 天", cycleFrequency(CycleUnit.FIXED_DAYS, 14))
        assertEquals("每天", cycleFrequency(CycleUnit.DAY, 1))
        assertEquals("每周", cycleFrequency(CycleUnit.WEEK, 1))
        assertEquals("每 2 年", cycleFrequency(CycleUnit.YEAR, 2))
    }

    @Test
    fun trendUsesTodayExplicitSelectionAndClosestRecordedPeriod() {
        val first = Payment("first", subscription.id, day + 2, day + 2, day + 3, Money("10", "CNY"))
        val last = first.copy(id = "last", paidDay = day + 5, startDay = day + 5, endDay = day + 6)
        val trend = Reports.calculate(state.copy(payments = mapOf(first.id to first, last.id to last)), day, day + 10).trend
        assertEquals(3, trendIndex(trend, today = day + 3, selectedDay = null))
        assertEquals(1, trendIndex(trend, today = day + 3, selectedDay = day + 1))
        assertEquals(2, trendIndex(trend, today = day - 1, selectedDay = null))
        assertEquals(5, trendIndex(trend, today = day + 10, selectedDay = null))
    }
}
