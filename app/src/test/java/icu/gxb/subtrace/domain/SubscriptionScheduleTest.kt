package icu.gxb.subtrace.domain

import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionScheduleTest {
    private val first = LocalDate.of(2026, 12, 2).toEpochDay()
    private val next = LocalDate.of(2027, 1, 2).toEpochDay()
    private val subscription = Subscription("video", "视频会员", startDay = first, standardPrice = Money("68", "CNY"))

    @Test
    fun estimatedRenewalNeverCreatesPaidServiceAndConfirmedDatesTakePrecedence() {
        assertNull(reminderDate(subscription, emptyList()))
        val planned = subscription.copy(estimateFirstRenewal = true)
        val state = LedgerState(subscriptions = mapOf(planned.id to planned))
        assertEquals(next, reminderDate(planned, emptyList()))
        assertTrue(isEstimatedRenewal(planned, emptyList()))
        assertFalse(planned.isEffectiveOn(first, emptyList()))
        val report = Reports.calculate(state, first, next)
        assertEquals(BigDecimal.ZERO, report.totalPaid)
        assertEquals(BigDecimal.ZERO, report.totalAmortized)
        val confirmed = Payment("paid", planned.id, first, first, next + 3, amount = null)
        assertEquals(next + 3, reminderDate(planned, listOf(confirmed)))
        assertFalse(isEstimatedRenewal(planned, listOf(confirmed)))
        assertTrue(planned.isEffectiveOn(first, listOf(confirmed)))
    }

    @Test
    fun dateOnlyCoverageUsesTheConfirmedExclusiveEndAcrossAllStates() {
        val dated = subscription.copy(mode = TrackingMode.DATE_ONLY, startDay = next, expiryDay = next)
        assertEquals(1, ledgerOverview(LedgerState(mapOf(dated.id to dated)), first).activeCount)
        assertTrue(dated.isEffectiveOn(next - 1, emptyList()))
        assertFalse(dated.isEffectiveOn(next, emptyList()))
        assertFalse(dated.withStatus(SubscriptionStatus.CANCELLED).isEffectiveOn(first, emptyList()))
        assertFalse(dated.withStatus(SubscriptionStatus.ARCHIVED).isEffectiveOn(first, emptyList()))
    }

    @Test
    fun archivePreservesNewReportChoicesAndExistingArchivedRecordsKeepTheirOriginalTotals() {
        val payment = Payment("paid", subscription.id, first, first, next, subscription.standardPrice)
        fun amount(record: Subscription) = Reports.calculate(
            LedgerState(mapOf(record.id to record), mapOf(payment.id to payment)), first, next,
        ).totalPaid
        val archived = subscription.withStatus(SubscriptionStatus.ARCHIVED)
        assertEquals(0, BigDecimal("68").compareTo(amount(archived)))
        val legacy = subscription.copy(status = SubscriptionStatus.ARCHIVED)
        assertEquals(BigDecimal.ZERO, amount(legacy))
        assertEquals(0, BigDecimal("68").compareTo(amount(legacy.copy(reportIncluded = true))))
        val excluded = subscription.copy(reportIncluded = false)
        assertFalse(excluded.withStatus(SubscriptionStatus.ARCHIVED).withStatus(SubscriptionStatus.ACTIVE).includedInReports)
    }
}
