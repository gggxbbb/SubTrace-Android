package icu.gxb.subtrace.ui

import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.data.eventlog.compileScreenFixture
import icu.gxb.subtrace.platform.newId
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class SubscriptionDirectoryTest {
    @get:Rule val folder = TemporaryFolder(File("build/directory-tests").apply { mkdirs() })
    private val sub = Subscription("video", "视频", startDay = 0)

    @Test
    fun expiryAndUnknownAmountsSortLastInBothDirections() {
        val lower = SubscriptionRow(sub, 10, "1".toBigDecimal(), "12".toBigDecimal(), false)
        val higher = SubscriptionRow(sub.copy(id = "music", name = "音乐"), 20, "2".toBigDecimal(), "50".toBigDecimal(), true)
        val unknown = SubscriptionRow(sub.copy(id = "other", name = "其他"), null, null, null, false)
        val rows = listOf(unknown, higher, lower)
        for (sort in listOf(SubscriptionSort.EXPIRY, SubscriptionSort.DAILY, SubscriptionSort.MONTHLY)) {
            assertEquals(listOf(lower, higher, unknown), rows.sortedWith(subscriptionOrder(sort, true, 10)))
            assertEquals(listOf(higher, lower, unknown), rows.sortedWith(subscriptionOrder(sort, false, 10)))
        }
        assertTrue(lower.matches(SubscriptionFilter.EXPIRED, 10))
        assertFalse(lower.matches(SubscriptionFilter.DUE, 10))
        assertFalse(unknown.matches(SubscriptionFilter.ACTIVE, 10))
        assertFalse(lower.matches(SubscriptionFilter.ACTIVE, 10))
        assertTrue(higher.matches(SubscriptionFilter.DUE, 10))
        assertTrue(unknown.matches(SubscriptionFilter.ALL, 10))
        assertFalse(lower.copy(subscription = sub.copy(status = SubscriptionStatus.ARCHIVED)).matches(SubscriptionFilter.ALL, 10))
    }

    @Test
    fun attentionOrderKeepsUpcomingAndRecentRenewalsAheadOfOldAndCancelledEntries() {
        val due = SubscriptionRow(sub, 100, null, null, false)
        val estimated = due.copy(subscription = sub.copy(id = "estimated"), expiry = null, estimatedDay = 102)
        val recent = due.copy(subscription = sub.copy(id = "recent"), expiry = 99)
        val later = due.copy(subscription = sub.copy(id = "later"), expiry = 130)
        val old = due.copy(subscription = sub.copy(id = "old"), expiry = 1)
        val cancelled = old.copy(subscription = sub.copy(id = "cancelled", status = SubscriptionStatus.CANCELLED))
        val rows = listOf(cancelled, old, later, recent, estimated, due)
        assertEquals(listOf(due, estimated, recent, later, old, cancelled),
            rows.sortedWith(subscriptionOrder(SubscriptionSort.ATTENTION, true, 100)))
        assertEquals(estimated, rows.sortedWith(subscriptionOrder(SubscriptionSort.EXPIRY, true, 100)).last())
        assertFalse(estimated.matches(SubscriptionFilter.EXPIRED, 105))
    }

    @Test
    fun sameDayExpiryShowsTheRecordedDateWithoutAddingCoverageOrCash() = runBlocking {
        val subscription = sub.copy(id = newId(), startDay = 6)
        val date = Payment(newId(), subscription.id, null, 6, 6, onlyExpiry = true)
        val ledger = LedgerState(subscriptions = mapOf(subscription.id to subscription), payments = mapOf(date.id to date))
        val compiled = compileScreenFixture(folder.root, ledger, 6)
        val directory = directoryContent(compiled, 6)
        val row = directory.rows.single()
        assertEquals(6L, row.expiry)
        assertTrue(row.matches(SubscriptionFilter.EXPIRED, 6))
        assertEquals(row, listOf(row.copy(expiry = 7L), row).sortedWith(subscriptionOrder(SubscriptionSort.EXPIRY, true, 6)).first())
        assertEquals(subscription.id, recentAgenda(compiled, 6).onDate(6, 6).getValue(6).single().subscription.id)
        assertEquals("今天到期", SubscriptionDetailQueries(compiled).prepare(subscription, listOf(date), 6, "CNY").coverage.headline)
        assertEquals(0, directory.overview.activeCount)
        assertFalse(row.matches(SubscriptionFilter.ACTIVE, 6))
        assertTrue(directory.overview.recent.payments.isEmpty())
    }

    @Test
    fun monthToDateIncludesRecordedCostsBeforeAGapAndActiveFilterUsesTodaysCoverage() = runBlocking {
        val subscription = sub.copy(id = newId())
        val first = Payment(newId(), subscription.id, 2, 2, 5, Money("30", "CNY"))
        val next = first.copy(id = newId(), paidDay = 8, startDay = 8, endDay = 11)
        val ledger = LedgerState(subscriptions = mapOf(subscription.id to subscription), payments = mapOf(first.id to first, next.id to next))
        val directory = directoryContent(compileScreenFixture(folder.root, ledger, 6), 6)
        val row = directory.rows.single()
        assertNull(row.daily)
        assertEquals(0, row.monthly!!.compareTo("30".toBigDecimal()))
        assertFalse(row.matches(SubscriptionFilter.ACTIVE, 6))
        assertEquals(0, directory.overview.activeCount)
    }

    @Test
    fun nestedServicePeriodsDoNotProduceFalseGapsAndFiltersUsePaymentDate() {
        val a = Payment("a", sub.id, 12, 0, 10, null, source = PaymentSource.PROMO, note = "折扣")
        val b = a.copy(id = "b", paidDay = 13, startDay = 1, endDay = 2, source = PaymentSource.MANUAL)
        val c = a.copy(id = "c", paidDay = 14, startDay = 6, endDay = 7)
        val d = a.copy(id = "d", paidDay = 15, startDay = 12, endDay = 14)
        val rows = listOf(d, a, b, c)
        assertEquals(listOf(ServiceBreak(1, 2, true), ServiceBreak(6, 7, true), ServiceBreak(10, 12, false)), serviceBreaks(rows))
        assertEquals(listOf(a, c), matchingPayments(rows, " 折扣 ", PaymentSource.PROMO, 12, 14))
    }

    @Test
    fun cancellationPreservesOnlyRecordedCostsAndExpiry() {
        val inactive = sub.copy(cycleUnit = CycleUnit.FIXED_DAYS, cycleCount = 5, standardPrice = Money("10", "CNY"),
            status = SubscriptionStatus.CANCELLED)
        val paid = Payment("paid", sub.id, 1, 12, 15, Money("9", "CNY"))
        assertEquals(0, Billing.costOn(inactive, listOf(paid), 7).signum())
        assertEquals(0, Billing.costOn(inactive, listOf(paid), 8).signum())
        assertTrue(Billing.costOn(inactive, listOf(paid), 13).compareTo("3".toBigDecimal()) == 0)
        assertEquals(0, Billing.costOn(inactive, listOf(paid), 16).signum())
        assertEquals(15L, Billing.expiry(inactive, listOf(paid)))
        assertNull(Billing.expiry(inactive, emptyList()))
    }
}
