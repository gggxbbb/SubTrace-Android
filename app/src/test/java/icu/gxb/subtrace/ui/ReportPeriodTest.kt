package icu.gxb.subtrace.ui

import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Reports
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.data.eventlog.compileScreenFixture
import icu.gxb.subtrace.platform.newId
import java.io.File
import java.time.LocalDate
import org.apache.commons.csv.CSVFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.runBlocking

class ReportPeriodTest {
    @get:Rule val folder = TemporaryFolder(File("build/report-period-tests").apply { mkdirs() })
    private fun day(value: String) = LocalDate.parse(value).toEpochDay()

    @Test fun cashAndAmortizationCompareTheirOwnPriorAmounts() = runBlocking {
        val today = day("2026-12-25")
        val start = day("2026-12-01")
        val prior = day("2026-11-01")
        val owner = Subscription(newId(), "预付", startDay = prior)
        val rows = listOf(
            Payment(newId(), owner.id, prior, prior, start, Money("30", "CNY")),
            Payment(newId(), owner.id, start, start, start + 120, Money("60", "CNY")),
        )
        val ledger = LedgerState(subscriptions = mapOf(owner.id to owner), payments = rows.associateBy(Payment::id))
        val month = reportRange(ReportPeriod.MONTH, today, today, today).through(today)
        val page = ReportRequest(compileScreenFixture(folder.root, ledger, today), ReportPeriod.MONTH, month, today).calculate()
        assertEquals(0, requireNotNull(page.difference).compareTo("-0.5".toBigDecimal()))
        assertEquals(0, requireNotNull(page.paidDifference).compareTo("1".toBigDecimal()))
    }

    @Test
    fun currentMonthEndsTodayAndComparesTheSameDatesInPreviousMonth() {
        val today = day("2026-12-02")
        val month = reportRange(ReportPeriod.MONTH, today, today, today)
        val partial = month.through(today)
        assertEquals(day("2026-12-03"), partial.endExclusive)
        assertEquals(day("2026-11-03"), previousRange(ReportPeriod.MONTH, partial).endExclusive)
        assertEquals(day("2026-12-01"), previousRange(ReportPeriod.MONTH, month).endExclusive)
        assertEquals(month, month.through(day("2027-01-02")))
    }

    @Test
    fun partialLeapYearComparisonEndsAtTheSameCalendarDate() {
        val today = day("2024-02-29")
        val year = reportRange(ReportPeriod.YEAR, today, today, today).through(today)
        assertEquals(day("2024-03-01"), year.endExclusive)
        assertEquals(day("2023-03-01"), previousRange(ReportPeriod.YEAR, year).endExclusive)
        val custom = reportRange(ReportPeriod.CUSTOM, today, today - 5, today)
        assertEquals(custom.start, previousRange(ReportPeriod.CUSTOM, custom).endExclusive)
    }

    @Test
    fun screenTrendAndCsvUseTheSelectedDaysAndRegisteredPayments() = runBlocking {
        val today = day("2026-12-02")
        val month = reportRange(ReportPeriod.MONTH, today, today, today)
        val november = day("2026-11-01")
        val subscription = Subscription(newId(), "音乐", startDay = november)
        val payments = listOf(
            Payment(newId(), subscription.id, november, november, month.start, Money("30", "CNY")),
            Payment(newId(), subscription.id, month.start, month.start, month.endExclusive, Money("31", "CNY")),
            Payment(newId(), subscription.id, month.start + 20, month.endExclusive, month.endExclusive + 7, Money("7", "CNY")),
        )
        val state = LedgerState(subscriptions = mapOf(subscription.id to subscription), payments = payments.associateBy(Payment::id))
        val compiled = compileScreenFixture(folder.root, state, today)
        val partial = ReportRequest(compiled, ReportPeriod.MONTH, month.through(today)).calculate()
        val full = ReportRequest(compiled, ReportPeriod.MONTH, month).calculate()
        assertEquals(0, partial.report.totalAmortized.compareTo("2".toBigDecimal()))
        assertEquals(0, requireNotNull(partial.difference).signum())
        assertEquals(2, partial.report.trend.size)
        assertEquals(31, full.report.trend.size)
        assertEquals(0, full.report.totalAmortized.compareTo("31".toBigDecimal()))
        val csv = CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).build()
        fun csvAmounts(text: String, column: String) = csv.parse(text.removePrefix("\uFEFF").reader()).use { rows ->
            rows.map { it[column] }
        }
        assertEquals(listOf("2.00"), csvAmounts(Reports.itemsCsv(partial.report), "摊销成本（CNY）"))
        assertEquals(listOf("31.00"), csvAmounts(Reports.paymentsCsv(partial.report), "原币金额"))
        assertEquals(listOf("31.00", "7.00"), csvAmounts(Reports.paymentsCsv(full.report), "原币金额").sorted())
    }

    @Test fun reportUsesActualCoverageAndDistinguishesFreeServiceFromMissingDates() = runBlocking {
        val today = day("2026-12-18")
        val first = day("2026-12-15")
        val end = day("2026-12-20")
        val owner = Subscription(newId(), "短期订阅", startDay = first)
        val free = Subscription(newId(), "免费订阅", startDay = first)
        val payments = listOf(Payment(newId(), owner.id, first, first, end, Money("10", "CNY")),
            Payment(newId(), free.id, first, first, end, Money("0", "CNY")))
        val compiled = compileScreenFixture(folder.root, LedgerState(subscriptions = listOf(owner, free).associateBy(Subscription::id),
            payments = payments.associateBy(Payment::id)), today)
        val month = reportRange(ReportPeriod.MONTH, today, today, today)
        val report = ReportRequest(compiled, ReportPeriod.MONTH, month, today).calculate().report
        assertEquals(first, report.coverageStart)
        assertEquals(end, report.coverageEndExclusive)
        assertEquals(5L, report.coveredDays)
        assertEquals(0, report.dailyAverage.compareTo("2".toBigDecimal()))
        assertTrue(report.days.single { it.day == first }.hasCash)
        assertTrue(report.days.single { it.day == first + 1 }.hasCost)
        assertTrue(report.days.single { it.day == first - 1 }.let { !it.covered && !it.hasCost && !it.hasCash })
        assertEquals(0, report.items.single { it.id == free.id }.cost.signum())
        val csv = CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).build()
        assertTrue(csv.parse(Reports.itemsCsv(report).removePrefix("\uFEFF").reader()).use { rows -> rows.all { it["报表有效日数"] == "5" } })
    }
}
