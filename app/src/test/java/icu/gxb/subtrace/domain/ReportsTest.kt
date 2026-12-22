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
    fun upgradesSeparateOriginalCashPlanCostsAndMerchantCreditInReportsAndCsv() {
        val start = day("2028-01-01")
        val upgradeDay = day("2028-07-02")
        val end = day("2029-07-02")
        val sub = Subscription("service", "云服务", startDay = start)
        val lite = Payment("old", sub.id, start, start, day("2029-01-01"), cny("100"))
        val standard = Payment("next", sub.id, upgradeDay - 1, upgradeDay, end, cny("160"), planName = "Standard",
            upgrade = PlanUpgrade(lite.id, "Lite", cny("40")))
        val ledger = LedgerState(mapOf(sub.id to sub), listOf(lite, standard).associateBy(Payment::id))
        val full = Reports.calculate(ledger, start, end)
        assertAmount("260", full.totalPaid)
        assertAmount("260", full.totalAmortized)
        assertAmount("260", full.days.sumOf(ReportDay::amortized))
        assertAmount("260", full.trend.sumOf(ReportBucket::amortized))
        assertAmount("200", full.items.single { it.planName == "Standard" }.cost)
        assertAmount("50", full.items.single { it.planName == "Lite" && !it.upgradeLoss }.cost)
        assertAmount("10", full.items.single(ReportItem::upgradeLoss).cost)
        val before = Reports.calculate(ledger, start, upgradeDay)
        assertAmount("50", before.totalAmortized)
        assertAmount("260", before.totalPaid)
        val csv = CSVFormat.RFC4180.parse(StringReader(Reports.paymentsCsv(full).drop(1))).use { it.records.drop(1) }
        assertEquals(listOf("100.00", "160.00"), csv.map { it[2] })
        assertEquals(listOf("云服务 · Lite", "云服务 · Standard"), csv.map { it[1] })
        val costs = CSVFormat.RFC4180.parse(StringReader(Reports.itemsCsv(full).drop(1))).use { it.records.drop(1) }
        assertEquals(setOf("50.00", "10.00", "200.00"), costs.map { it[3] }.toSet())
        val foreign = Reports.calculate(ledger.switchBase("USD", "5"), start, end)
        assertAmount("52", foreign.totalPaid)
        assertAmount("40", foreign.items.single { it.planName == "Standard" }.cost)
    }

    @Test
    fun thirtyDateOnlySubscriptionsPreserveDatesAndOnlyRecordedPaymentsEnterTheCashCsv() {
        val start = day("2028-01-01")
        val subs = (1..30).map { Subscription("s$it", "服务$it", startDay = start) }
        val cards = subs.map { Payment("date-${it.id}", it.id, start, start, start + 30, onlyExpiry = true) }
        val state = LedgerState(subs.associateBy(Subscription::id), cards.associateBy(Payment::id))
        val dates = Reports.calculate(state, start, start + 30)
        assertEquals(30, dates.services.size)
        assertTrue(dates.items.isEmpty() && dates.payments.isEmpty())
        assertTrue(dates.days.none(ReportDay::hasCost))
        val expired = cards.first().copy(startDay = start + 50)
        val backdated = Reports.calculate(state.copy(payments = mapOf(expired.id to expired)), start + 30, start + 31)
        assertEquals(start + 30, backdated.services.single().end)
        assertTrue(backdated.payments.isEmpty())
        for (amount in listOf("0", "30")) {
            val renewal = Payment("renew", subs.first().id, start + 30, start + 30, start + 60, cny(amount))
            val report = Reports.calculate(state.copy(payments = state.payments + (renewal.id to renewal)), start, start + 60)
            assertAmount(amount, report.items.single().cost)
            assertAmount(amount, report.totalPaid)
            assertEquals(renewal.id, report.payments.single().paymentId)
            assertEquals(30, report.days.count(ReportDay::hasCost))
            assertEquals(2, CSVFormat.RFC4180.parse(StringReader(Reports.paymentsCsv(report).drop(1))).use { it.records.size })
        }
    }

    @Test
    fun sharesAreAbsentForMixedSignedSubscriptionsEvenInsideTheSameCategory() {
        val day = day("2026-12-02")
        val gain = Subscription("gain", "已退订阅", "娱乐", day)
        val cost = Subscription("cost", "正常订阅", "娱乐", day)
        val refund = LedgerState().money("2", "USD", "15")
        val refunded = Payment("refund", gain.id, day, day, day + 1, cny("10"), refund = refund, confirmedRefundExcess = "5")
        fun report(amount: String): Report {
            val payment = Payment("pay", cost.id, day, day, day + 1, cny(amount))
            val state = LedgerState(listOf(cost, gain).associateBy(Subscription::id), listOf(refunded, payment).associateBy(Payment::id))
            Billing.validateEdits(LedgerState(), state)
            return Reports.calculate(state, day, day + 1)
        }
        for (amount in listOf("10", "5", "2")) {
            val report = report(amount)
            assertAmount((amount.toBigDecimal() - BigDecimal("5")).toPlainString(), report.categories.single().cost)
            assertTrue(report.items.all { it.share == null })
            assertTrue(report.categories.all { it.share == null })
            val csv = CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).build()
            csv.parse(Reports.itemsCsv(report).removePrefix("\uFEFF").reader()).use { rows ->
                assertEquals(listOf("", ""), rows.map { it["占比%"] })
            }
        }
    }

    @Test
    fun reportUsesRegisteredServiceAndKeepsEmptyDaysZero() {
        val start = day("2025-04-01")
        val subscription = Subscription("music", "音乐会员", startDay = start, standardPrice = cny("36"))
        val dateOnly = Subscription("pass", "通行证", startDay = start, mode = TrackingMode.DATE_ONLY, expiryDay = start + 30)
        val unknown = Payment("pending", subscription.id, start + 6, start + 6, start + 8)
        val recorded = Payment("recorded", subscription.id, start + 12, start + 10, start + 15, cny("30"), refund = cny("5"))
        val state = LedgerState(listOf(subscription, dateOnly).associateBy(Subscription::id),
            listOf(unknown, recorded).associateBy(Payment::id))

        val report = Reports.calculate(state, start, start + 40)
        assertAmount("25", report.totalPaid)
        assertAmount("25", report.totalAmortized)
        assertEquals(subscription.id, report.items.single().id)
        for (entry in report.days) {
            assertAmount(if (entry.day in recorded.startDay until requireNotNull(recorded.endDay)) "5" else "0", entry.amortized)
        }
        val later = Reports.calculate(state, start + 40, start + 100)
        assertAmount("0", later.totalAmortized)
        assertAmount("0", later.totalPaid)
    }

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

        val report = Reports.calculate(state, day, day + 7)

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

        val report = Reports.calculate(state, day, day + 3)

        assertAmount("10", report.totalAmortized)
        assertAmount("10", report.trend.sumOf(ReportBucket::amortized))
    }

    @Test
    fun trendUsesDayWeekOrMonthAtTheReportBoundaries() {
        val start = day("2025-01-01")
        val empty = LedgerState()
        assertEquals(62, Reports.calculate(empty, start, start + 62).trend.size)
        assertEquals(9, Reports.calculate(empty, start, start + 63).trend.size)
        val week = Reports.calculate(empty, start, start + 63).trend[1]
        assertEquals("2025-01-08", week.label)
        assertEquals(start + 7, week.startDay)
        assertEquals(start + 14, week.endExclusive)
        assertEquals(30, Reports.calculate(empty, start, start + 210).trend.size)
        val monthly = Reports.calculate(empty, start, start + 211).trend
        assertEquals("2025-02", monthly[1].label)
        assertEquals(day("2025-03-01"), monthly[1].endExclusive)
        assertEquals(start + 211, monthly.last().endExclusive)
    }

    @Test
    fun csvContainsBomAndPreservesQuotedFieldsAndUnknownAmounts() {
        val day = day("2025-06-01")
        val name = "会员,\"按月\"\n续费"
        val sub = Subscription("sub", name, startDay = day, mode = TrackingMode.MANUAL)
        val known = Payment("known", sub.id, day, day, day + 6, cny("1234.5"))
        val unknown = Payment("unknown", sub.id, day + 1, day + 6, day + 8, null)
        val state = LedgerState(mapOf(sub.id to sub), listOf(known, unknown).associateBy(Payment::id))
        val report = Reports.calculate(state, day, day + 8)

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
        assertEquals(2, paymentRows.size)

        val kwd = state.switchBase("KWD", "20")
        val yen = known.copy(amount = kwd.money("123", "JPY", "1.234"))
        val foreign = Reports.calculate(kwd.copy(payments = mapOf(yen.id to yen)), day, day + 8)
        val row = CSVFormat.RFC4180.parse(StringReader(Reports.paymentsCsv(foreign).drop(1))).use { it.records[1] }
        assertEquals(listOf("123", "JPY", "1.234"), row.toList().subList(2, 5))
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

        val purchase = Reports.calculate(state, day, day + 7)
        assertAmount("63", purchase.totalPaid)
        assertAmount("14", purchase.totalAmortized)
        assertAmount("49", purchase.unallocated)
        assertEquals(bundle.name, purchase.payments.single().name)
        assertAmount("10", requireNotNull(purchase.payments.single().amount))
        assertEquals(bundle.id, purchase.payments.single().bundleId)
        assertEquals(2, CSVFormat.RFC4180.parse(StringReader(Reports.paymentsCsv(purchase).drop(1))).use { it.records.size })
        val detached = Billing.removeBundle(state, bundle.id)
        Billing.validate(detached)
        assertEquals(purchase, Reports.calculate(detached, day, day + 7))

        val complete = Billing.saveBundle(state, bundle, listOf(parts.first(), parts.last().copy(weight = cny("25"))))
        val serviceOnly = Reports.calculate(complete, day + 7, day + 14)
        assertAmount("0", serviceOnly.totalPaid)
        assertAmount("49", serviceOnly.totalAmortized)
        val after = Reports.calculate(complete, day, day + 14)
        assertAmount("63", after.totalPaid)
        assertAmount("63", after.totalAmortized)
        assertAmount("0", after.unallocated)
        assertEquals(after, Reports.calculate(Billing.removeBundle(complete, bundle.id), day, day + 14))

        val dollars = Reports.calculate(state.switchBase("USD", "7"), day, day + 7)
        assertEquals("USD", dollars.baseCurrency)
        assertAmount("9", dollars.totalPaid)
        assertAmount("7", dollars.unallocated)
        assertAmount("2", dollars.totalAmortized)
        assertAmount("2", dollars.days.sumOf(ReportDay::amortized))
    }

    private fun day(value: String): Long = LocalDate.parse(value).toEpochDay()

    private fun cny(value: String) = Money(value, "CNY", BookingTerms("CNY"))
}
