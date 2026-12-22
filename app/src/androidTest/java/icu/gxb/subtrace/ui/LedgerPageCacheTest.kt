package icu.gxb.subtrace.ui

import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.platform.newId
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class LedgerPageCacheTest {
    @Test
    fun directoryAndReportRetainTheDisplayedSnapshotDuringRecalculation() = runBlocking {
        val day = LocalDate.of(2026, 12, 1).toEpochDay()
        val subscription = Subscription(newId(), "音乐", startDay = day)
        val payment = Payment(newId(), subscription.id, day, day, day + 1, Money("9", "CNY"))
        val state = LedgerState(subscriptions = mapOf(subscription.id to subscription), payments = mapOf(payment.id to payment))
        val compiled = compileUiFixture(state)
        val cache = LedgerPageCache()
        cache.directory.refresh(compiled to day) { directoryContent(compiled, day) }
        val original = requireNotNull(cache.directory.current)
        cache.directory.refresh(compiled to (day + 1)) {
            assertSame(original, cache.directory.current)
            directoryContent(compiled, day + 1)
        }
        assertEquals(0, cache.directory.current!!.overview.todayCost.signum())

        cache.warmCurrentMonth(compiled, day)
        val month = requireNotNull(cache.report.current)
        assertEquals(0, month.report.totalPaid.compareTo("9".toBigDecimal()))
        val previous = day - 1
        val request = ReportRequest(compiled, ReportPeriod.MONTH, reportRange(ReportPeriod.MONTH, previous, previous, previous))
        cache.report.refresh(request) {
            assertSame(month, cache.report.current)
            request.calculate()
        }
        val november = requireNotNull(cache.report.current)
        assertEquals(0, november.report.totalPaid.signum())
        cache.warmCurrentMonth(compiled, day)
        cache.report.refresh(request, request::calculate)
        assertSame(november, cache.report.current)
    }
}
