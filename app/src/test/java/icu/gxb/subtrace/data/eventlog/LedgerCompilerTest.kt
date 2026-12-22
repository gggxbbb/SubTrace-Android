package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.platform.newId
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerCompilerTest {
    @Test fun prepaymentCombinesRemainingDailyWithoutChangingEarlierCosts() {
        val account = Scenario()
        val subscription = account.subscription()
        val plan = account.plan(subscription)
        val start = date("2027-01-01")
        val firstEnd = date("2028-01-01")
        val secondEnd = date("2029-01-01")
        account.purchase(subscription, plan, start, firstEnd, "300")
        val first = account.compile()
        val today = date("2027-09-01")
        account.purchase(subscription, plan, firstEnd, secondEnd, "150", today)
        val second = account.compile()
        val before = LedgerQueries(first).report(start.epoch, today.epoch)
        val after = LedgerQueries(second).report(start.epoch, today.epoch)
        equal(before.amortized.known, after.amortized.known)
        val projected = requireNotNull(LedgerQueries(second).remainingDaily(subscription, today.epoch))
        assertEquals(secondEnd.epoch - today.epoch, projected.days)
        val expected = BigDecimal("300").multiply(BigDecimal.valueOf(firstEnd.epoch - today.epoch)).divide(BigDecimal("365"), 12, java.math.RoundingMode.HALF_UP) + BigDecimal("150")
        equal(expected, projected.cost.known)
        equal(BigDecimal("450"), LedgerQueries(second).report(start.epoch, secondEnd.epoch).amortized.known)
    }

    @Test fun pauseExtendsServiceAndPreservesDailyAllocationWhileCancellationRetainsEntitlement() {
        val account = Scenario()
        val subscription = account.subscription()
        val plan = account.plan(subscription)
        val start = date("2027-01-01")
        val end = date("2027-01-11")
        val entitlement = account.purchase(subscription, plan, start, end, "100")
        val pause = account.add(LedgerEventPayload.EntitlementPause(entitlement, date("2027-01-04"), date("2027-01-07"), PauseMode.EXTEND))
        account.add(LedgerEventPayload.EntitlementResume(pause, pause, date("2027-01-06")))
        account.add(LedgerEventPayload.RenewalCancel(subscription, date("2027-01-03")))
        val compiled = account.compile()
        val queries = LedgerQueries(compiled)
        assertEquals(date("2027-01-13").epoch, compiled.entitlements.getValue(entitlement).actualEnd)
        assertFalse(queries.activeOn(subscription, date("2027-01-04").epoch))
        assertTrue(queries.activeOn(subscription, date("2027-01-06").epoch))
        assertFalse(queries.renewalEnabled(subscription, date("2027-01-06").epoch))
        equal(BigDecimal("30"), queries.report(start.epoch, date("2027-01-06").epoch).amortized.known)
        equal(BigDecimal("100"), queries.report(start.epoch, date("2027-01-13").epoch).amortized.known)
    }

    @Test fun remainingDailyListsPrepaidPeriodsSeparatedByAGap() {
        val account = Scenario()
        val subscription = account.subscription()
        val plan = account.plan(subscription)
        val first = date("2027-01-01")
        val next = date("2027-02-01")
        account.purchase(subscription, plan, first, date("2027-01-11"), "100")
        account.purchase(subscription, plan, next, date("2027-02-11"), "50", first)
        val segments = LedgerQueries(account.compile()).remainingDailySegments(subscription, first.epoch + 5)
        assertEquals(2, segments.size)
        assertEquals(5L, segments[0].days)
        assertFalse(segments[0].planned)
        equal(BigDecimal("10"), requireNotNull(segments[0].daily))
        assertEquals(next.epoch, segments[1].covered.start)
        assertTrue(segments[1].planned)
        equal(BigDecimal("5"), requireNotNull(segments[1].daily))
    }

    @Test fun dayUpgradeSeparatesPaidPeriodAndCreditedExtensionAndRecognizesLoss() {
        val account = Scenario()
        val subscription = account.subscription()
        val previous = account.plan(subscription)
        val next = account.plan(subscription)
        val day = date("2027-01-01")
        val old = account.purchase(subscription, previous, day, date("2027-03-02"), "100")
        val term = BillingPeriod(PeriodUnit.YEAR, 1)
        account.add(LedgerEventPayload.PlanPrice(next, day, known("300"), term))
        val target = account.purchase(subscription, next, day, date("2028-03-01"), "300", term = term)
        account.add(LedgerEventPayload.EntitlementChange(listOf(old), target, day, UpgradeCompensation.DaysCredit(60)))
        val compiled = account.compile()
        val upgrade = compiled.upgrades.single()
        equal(BigDecimal("100"), upgrade.remaining.known)
        equal(BigDecimal("49.315068493150685"), upgrade.transferred.known)
        equal(upgrade.remaining.known, upgrade.transferred.known + upgrade.loss.known)
        equal(BigDecimal("300"), LedgerQueries(compiled).report(day.epoch, date("2028-01-01").epoch).amortized.known)
        equal(upgrade.transferred.known, LedgerQueries(compiled).report(date("2028-01-01").epoch, date("2028-03-01").epoch).amortized.known)
        equal(BigDecimal("400"), LedgerQueries(compiled).report(day.epoch, date("2028-03-01").epoch).consumptionTotal.known)
    }

    @Test fun refundUsesItsOwnDateAndDoesNotRewriteConsumedDays() {
        val account = Scenario()
        val subscription = account.subscription()
        val plan = account.plan(subscription)
        val start = date("2027-01-01")
        val end = date("2027-01-11")
        val entitlement = account.purchase(subscription, plan, start, end, "100")
        val cash = account.events.filter { it.type == "cash.pay" }.single().id.let(::LedgerId)
        val refundDate = date("2027-01-06")
        account.add(LedgerEventPayload.CashRefund(cash, refundDate, known("20"), purpose = RefundPurpose.PRICE_REDUCTION, entitlement = entitlement))
        val query = LedgerQueries(account.compile())
        equal(BigDecimal("100"), query.report(start.epoch, refundDate.epoch).cash.known)
        equal(BigDecimal("50"), query.report(start.epoch, refundDate.epoch).amortized.known)
        equal(BigDecimal("-20"), query.report(refundDate.epoch, end.epoch).cash.known)
        equal(BigDecimal("30"), query.report(refundDate.epoch, end.epoch).amortized.known)
    }

    @Test fun unknownForeignAmountRemainsVisibleAndDoesNotBecomeZero() {
        val account = Scenario()
        val subscription = account.subscription()
        val plan = account.plan(subscription)
        val start = date("2027-01-01")
        val end = date("2027-02-01")
        account.purchase(subscription, plan, start, end, "10", currency = "USD")
        val compiled = account.compile()
        val query = LedgerQueries(compiled)
        assertFalse(query.report(start.epoch, end.epoch).cash.complete)
        assertFalse(query.report(start.epoch, end.epoch).amortized.complete)
        assertEquals(null, query.remainingDaily(subscription, start.epoch)?.daily)
        assertEquals("USD", (compiled.cash.values.single().original as RecordedAmount.Known).currency.value)
    }

    private class Scenario {
        val events = mutableListOf<FactEvent>()
        private val ledger = id()
        init { add(LedgerEventPayload.LedgerInit(CurrencyCode("CNY"), "Asia/Shanghai")) }
        fun add(payload: LedgerEventPayload): LedgerId = id().also { events.add(LedgerEventCodec.encode(it, payload)) }
        fun subscription(): LedgerId = id().also { add(SubscriptionCreate(it, SubscriptionProfile("订阅", date("2027-01-01")))) }
        fun plan(subscription: LedgerId): LedgerId = id().also { add(LedgerEventPayload.PlanDefine(subscription, it, "标准")) }
        fun purchase(subscription: LedgerId, plan: LedgerId, start: BusinessDate, end: BusinessDate, amount: String,
            on: BusinessDate = start, term: BillingPeriod? = null, currency: String = "CNY"): LedgerId {
            val payment = add(LedgerEventPayload.CashPay(subscription = subscription, on = on, amount = known(amount, currency), source = CashSource.MANUAL))
            val entitlement = add(LedgerEventPayload.EntitlementGrant(subscription, plan, EntitlementKind.FINITE, start, end, term))
            add(LedgerEventPayload.AllocationAssign(payment, AllocationDestination(AllocationTargetKind.ENTITLEMENT, entitlement), AllocationAmount.Full))
            return entitlement
        }
        fun compile(): CompiledLedger {
            val revision = JournalRevision(RevisionHeader(newId(), emptyList(), newId(), 1,
                "2027-01-01T00:00:00+08:00", "2027-01-01", JournalAction.UPDATE, "创建账本"), events.toList())
            return LedgerCompiler.compile(FactCompiler.apply(CompiledFacts(ledger), revision))
        }
    }

    companion object {
        private fun id() = LedgerId(newId())
        private fun date(text: String) = BusinessDate(text)
        private val BusinessDate.epoch: Long get() = day.toEpochDay()
        private fun known(amount: String, currency: String = "CNY") = RecordedAmount.Known(DecimalValue(amount), CurrencyCode(currency))
        private fun equal(expected: BigDecimal, actual: BigDecimal) {
            assertTrue("期望 $expected，实际 $actual", (expected - actual).abs() < BigDecimal("0.00000001"))
        }
    }
}
