package icu.gxb.subtrace.domain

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
        val prior = Payment("prior", subscription.id, day - 5, day - 4, day + 6, cny("200"), cny("25"))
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

        val kwd = state.switchBase("KWD", "20")
        val yen = known.copy(amount = kwd.money("123", "JPY", "1.234"))
        val foreign = Reports.calculate(kwd.copy(payments = mapOf(yen.id to yen)), day, day + 8, day + 8)
        val row = CSVFormat.RFC4180.parse(StringReader(Reports.paymentsCsv(foreign).drop(1))).use { it.records[1] }
        assertEquals(listOf("123", "JPY", "1.234"), row.toList().takeLast(3))
        val cost = CSVFormat.RFC4180.parse(StringReader(Reports.itemsCsv(foreign).drop(1))).use { it.records[1] }
        assertEquals("1.234", cost[3])
        assertEquals("100.00", cost[5])
    }

    private fun assertAmount(expected: String, actual: BigDecimal) {
        assertEquals(0, BigDecimal(expected).compareTo(actual))
    }

    @Test
    fun cashOccursOnceAndLateAllocationUsesThePurchasedServiceDates() {
        val day = day("2025-03-01")
        val sub = Subscription("sub", "音乐", startDay = day, mode = TrackingMode.MANUAL)
        val other = sub.copy(id = "video", name = "视频")
        val bundle = Bundle("bundle", "影音联合会员", LedgerState().money("10", "USD", "70"), day + 2, day, day + 14)
        val parts = listOf(BundlePart(sub, day, day + 7, fixed = cny("21")), BundlePart(other, day + 7, day + 14))
        val initial = Billing.saveBundle(LedgerState(), bundle, parts)
        val music = initial.payments.values.single { it.subscriptionId == sub.id }
        val state = initial.copy(payments = initial.payments + (music.id to music.copy(refund = cny("7"))))

        val purchase = Reports.calculate(state, day, day + 7, day + 30)
        assertAmount("63", purchase.totalPaid)
        assertAmount("14", purchase.totalAmortized)
        assertAmount("49", purchase.unallocated)
        assertEquals(bundle.name, purchase.payments.single().name)
        assertAmount("10", requireNotNull(purchase.payments.single().amount))
        assertEquals(2, CSVFormat.RFC4180.parse(StringReader(Reports.paymentsCsv(purchase).drop(1))).use { it.records.size })
        val detached = Billing.removeBundle(state, bundle.id)
        Billing.validate(detached)
        assertEquals(purchase, Reports.calculate(detached, day, day + 7, day + 30))

        val complete = Billing.saveBundle(state, bundle, listOf(parts.first(), parts.last().copy(weight = cny("25"))))
        val serviceOnly = Reports.calculate(complete, day + 7, day + 14, day + 30)
        assertAmount("0", serviceOnly.totalPaid)
        assertAmount("49", serviceOnly.totalAmortized)
        val after = Reports.calculate(complete, day, day + 14, day + 30)
        assertAmount("63", after.totalPaid)
        assertAmount("63", after.totalAmortized)
        assertAmount("0", after.unallocated)
        assertEquals(after, Reports.calculate(Billing.removeBundle(complete, bundle.id), day, day + 14, day + 30))

        val dollars = Reports.calculate(state.switchBase("USD", "7"), day, day + 7, day + 30)
        assertEquals("USD", dollars.baseCurrency)
        assertAmount("9", dollars.totalPaid)
        assertAmount("7", dollars.unallocated)
        assertAmount("2", dollars.totalAmortized)
        assertAmount("2", dollars.days.sumOf(ReportDay::amortized))
    }

    private fun day(value: String): Long = LocalDate.parse(value).toEpochDay()

    private fun cny(value: String) = Money(value, "CNY", BookingTerms("CNY"))
}
