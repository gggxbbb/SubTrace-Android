package com.gggxbbb.subtrace.domain

import org.apache.commons.csv.CSVFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader
import java.math.BigDecimal
import java.time.LocalDate

class ReportsTest {
    @Test
    fun chartsAndDetailsReconcileByServiceDateAndPaymentsUsePaidDate() {
        val day = day("2025-03-01")
        val subscription = Subscription("sub", "健身订阅", "运动", day - 4, TrackingMode.MANUAL)
        val archived = subscription.copy(id = "archived", status = SubscriptionStatus.ARCHIVED)
        val prior = Payment("prior", subscription.id, day - 5, day - 4, day + 6, cny("200"), "25")
        val current = Payment("current", subscription.id, day + 1, day + 6, day + 8, cny("40"))
        val hidden = current.copy(id = "hidden", subscriptionId = archived.id)
        val state = LedgerState(
            subscriptions = listOf(subscription, archived).associateBy(Subscription::id),
            payments = listOf(prior, current, hidden).associateBy(Payment::id),
        )

        val report = Reports.calculate(state, day, day + 7, day + 7)

        assertAmount("125", report.totalAmortized)
        assertAmount("40", report.totalPaid)
        assertAmount("125", report.days.sumOf(ReportDay::amortized))
        assertAmount("125", report.trend.sumOf(ReportBucket::amortized))
        assertAmount("125", report.items.single().cost)
        assertAmount("125", report.categories.single().cost)
        assertEquals("运动", report.categories.single().name)
        assertAmount("40", report.days[1].paid)
        assertEquals(day + 1, report.payments.single().day)
    }

    @Test
    fun fullCostSegmentKeepsExactTotalWhenDailyDivisionRepeats() {
        val day = day("2025-04-01")
        val sub = Subscription("sub", "工具订阅", startDay = day, mode = TrackingMode.MANUAL)
        val payment = Payment("pay", sub.id, day, day, day + 3, cny("10"))
        val state = LedgerState(mapOf(sub.id to sub), mapOf(payment.id to payment))

        val report = Reports.calculate(state, day, day + 3, day + 5)

        assertAmount("10", report.totalAmortized)
        assertAmount("10", report.trend.sumOf(ReportBucket::amortized))
    }

    @Test
    fun trendUsesDayWeekOrMonthAtTheReportBoundaries() {
        val start = day("2025-01-01")
        val empty = LedgerState()
        assertEquals(62, Reports.calculate(empty, start, start + 62, start + 212).trend.size)
        assertEquals(9, Reports.calculate(empty, start, start + 63, start + 212).trend.size)
        assertEquals("2025-01-08", Reports.calculate(empty, start, start + 63, start + 212).trend[1].label)
        assertEquals(30, Reports.calculate(empty, start, start + 210, start + 212).trend.size)
        assertEquals("2025-02", Reports.calculate(empty, start, start + 211, start + 212).trend[1].label)
    }

    @Test
    fun csvContainsBomAndPreservesQuotedFieldsAndUnknownAmounts() {
        val day = day("2025-06-01")
        val name = "会员,\"按月\"\n续费"
        val sub = Subscription("sub", name, startDay = day, mode = TrackingMode.MANUAL)
        val known = Payment("known", sub.id, day, day, day + 6, cny("1234.5"))
        val unknown = Payment("unknown", sub.id, day + 1, day + 6, day + 8, null)
        val state = LedgerState(mapOf(sub.id to sub), listOf(known, unknown).associateBy(Payment::id))
        val report = Reports.calculate(state, day, day + 8, day + 8)

        val items = Reports.itemsCsv(report)
        val payments = Reports.paymentsCsv(report)

        assertTrue(items.startsWith('\uFEFF'))
        assertTrue(payments.startsWith('\uFEFF'))
        val itemRows = CSVFormat.RFC4180.parse(StringReader(items.drop(1))).use { it.records }
        val paymentRows = CSVFormat.RFC4180.parse(StringReader(payments.drop(1))).use { it.records }
        assertEquals(name, itemRows[1][0])
        assertEquals("1234.50", itemRows[1][3])
        assertEquals(name, paymentRows[1][1])
        assertEquals("1234.50", paymentRows[1][2])
        assertEquals("", paymentRows[2][2])
    }

    private fun assertAmount(expected: String, actual: BigDecimal) {
        assertEquals(0, BigDecimal(expected).compareTo(actual))
    }

    private fun day(value: String): Long = LocalDate.parse(value).toEpochDay()

    private fun cny(value: String) = Money(value, "CNY", value)
}
