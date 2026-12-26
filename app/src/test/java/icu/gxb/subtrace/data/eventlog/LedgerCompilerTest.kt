package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.platform.newId
import icu.gxb.subtrace.domain.Reports
import icu.gxb.subtrace.platform.matchesNotice
import icu.gxb.subtrace.platform.proof
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.apache.commons.csv.CSVFormat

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
        val renewal = account.purchase(subscription, plan, firstEnd, secondEnd, "150", today)
        val second = account.compile()
        val before = LedgerQueries(first).report(start.epoch, today.epoch)
        val after = LedgerQueries(second).report(start.epoch, today.epoch)
        equal(before.amortized.known, after.amortized.known)
        val projected = requireNotNull(LedgerQueries(second).remainingDaily(subscription, today.epoch))
        assertEquals(secondEnd.epoch - today.epoch, projected.days)
        val expected = BigDecimal("300").multiply(BigDecimal.valueOf(firstEnd.epoch - today.epoch)).divide(BigDecimal("365"), 12, java.math.RoundingMode.HALF_UP) + BigDecimal("150")
        equal(expected, projected.cost.known)
        val summary = requireNotNull(LedgerQueries(second).renewalDaily(renewal, today.epoch))
        assertEquals(projected, summary.combined)
        assertEquals(365L, summary.current.days)
        assertEquals(366L, summary.next.days)
        equal(BigDecimal("300"), summary.current.cost.known)
        equal(BigDecimal("150"), summary.next.cost.known)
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

    @Test fun bundleStartsAfterContinuousPrimaryServiceAndSkipsGapsAndAddons() {
        val account = Scenario()
        val member = account.subscription()
        val plan = account.plan(member)
        val start = date("2027-01-01")
        val holdEnd = date("2027-01-18")
        val prepaidEnd = date("2027-02-18")
        val future = date("2027-03-04")
        val last = date("2027-04-04")
        account.add(LedgerEventPayload.EntitlementHold(member, plan, start, end = holdEnd))
        val expiryOnly = LedgerQueries(account.compile())
        assertEquals(holdEnd.epoch, expiryOnly.bundleMemberStart(member, start.epoch))
        assertEquals(holdEnd.epoch + 1, expiryOnly.bundleMemberStart(member, holdEnd.epoch + 1))
        account.purchase(member, plan, holdEnd, prepaidEnd, "15", start)
        account.purchase(member, plan, future, last, "25", start)
        account.add(LedgerEventPayload.EntitlementGrant(member, plan, EntitlementKind.FINITE, start, last, coverage = CoverageKind.ADDON))
        account.add(LedgerEventPayload.RenewalCancel(member, start))
        val queries = LedgerQueries(account.compile())
        assertEquals(prepaidEnd.epoch, queries.bundleMemberStart(member, start.epoch))
        assertEquals(prepaidEnd.epoch, queries.bundleMemberStart(member, prepaidEnd.epoch))
        assertEquals(prepaidEnd.epoch + 1, queries.bundleMemberStart(member, prepaidEnd.epoch + 1))
        assertEquals(last.epoch, queries.bundleMemberStart(member, future.epoch))
        assertEquals(last.epoch + 1, queries.bundleMemberStart(member, last.epoch + 1))
    }

    @Test fun remainingDailyListsPrepaidPeriodsSeparatedByAGap() {
        val account = Scenario()
        val subscription = account.subscription()
        val plan = account.plan(subscription)
        val first = date("2027-01-01")
        val next = date("2027-02-01")
        account.purchase(subscription, plan, first, date("2027-01-11"), "100")
        val renewal = account.purchase(subscription, plan, next, date("2027-02-11"), "50", first)
        val summary = requireNotNull(LedgerQueries(account.compile()).renewalDaily(renewal, first.epoch + 5))
        assertEquals(null, summary.combined)
        equal(BigDecimal("10"), requireNotNull(summary.current.daily))
        equal(BigDecimal("5"), requireNotNull(summary.next.daily))
        val segments = LedgerQueries(account.compile()).remainingDailySegments(subscription, first.epoch + 5)
        assertEquals(2, segments.size)
        assertEquals(5L, segments[0].days)
        assertFalse(segments[0].planned)
        equal(BigDecimal("10"), requireNotNull(segments[0].daily))
        assertEquals(next.epoch, segments[1].covered.start)
        assertTrue(segments[1].planned)
        equal(BigDecimal("5"), requireNotNull(segments[1].daily))
    }

    @Test fun typedNoticesIdentifyExactEntitlementsAndSeparateFutureStartsFromExpiredService() {
        val account = Scenario()
        val start = date("2027-01-01")
        val trialOwner = account.subscription("试用")
        val trialPlan = account.plan(trialOwner)
        val trial = account.add(LedgerEventPayload.EntitlementTrial(trialOwner, trialPlan, start, date("2027-01-05"),
            firstChargeDate = date("2027-01-05"), firstCharge = known("20")))
        val graceOwner = account.subscription("宽限")
        val gracePlan = account.plan(graceOwner)
        val grace = account.add(LedgerEventPayload.EntitlementGrace(graceOwner, gracePlan, start, date("2027-01-06"), RecordedAmount.UserUnknown))
        val owner = account.subscription("短期服务")
        val plan = account.plan(owner)
        val otherPlan = account.plan(owner)
        val first = account.purchase(owner, plan, start, date("2027-01-10"), "100")
        val pause = account.add(LedgerEventPayload.EntitlementPause(first, date("2027-01-02"), date("2027-01-04"), PauseMode.FREEZE))
        val addon = account.add(LedgerEventPayload.EntitlementGrant(owner, plan, EntitlementKind.FINITE, start, date("2027-01-06"), coverage = CoverageKind.ADDON))
        val future = account.purchase(owner, plan, date("2027-01-15"), date("2027-01-20"), "50", start)
        val term = BillingPeriod(PeriodUnit.MONTH, 1)
        account.add(LedgerEventPayload.PlanPrice(plan, start, known("10"), term))
        val price = account.add(LedgerEventPayload.PlanPrice(plan, date("2027-01-07"), known("12"), term))
        account.add(LedgerEventPayload.PlanSchedule(owner, plan, start, term, CycleAnchor(start, 1)))
        val change = account.add(LedgerEventPayload.PlanSchedule(owner, otherPlan, date("2027-01-08"), term, CycleAnchor(date("2027-01-08"), 8)))
        val compiled = account.compile()
        val queries = LedgerQueries(compiled)
        val today = date("2027-01-02").epoch
        val notices = queries.notices(today).associateBy { it.kind }
        assertEquals(trial, notices.getValue(LedgerNoticeKind.TRIAL_END).fact)
        assertEquals(trial, notices.getValue(LedgerNoticeKind.FIRST_CHARGE).fact)
        assertEquals(grace, notices.getValue(LedgerNoticeKind.GRACE_END).fact)
        assertEquals(first, notices.getValue(LedgerNoticeKind.RENEWAL).fact)
        assertEquals(addon, notices.getValue(LedgerNoticeKind.ADDON_END).fact)
        assertEquals(pause, notices.getValue(LedgerNoticeKind.PAUSE_END).fact)
        assertEquals(price, notices.getValue(LedgerNoticeKind.PRICE_INCREASE).fact)
        assertEquals(change, notices.getValue(LedgerNoticeKind.PLAN_CHANGE).fact)
        assertEquals(future, notices.getValue(LedgerNoticeKind.SERVICE_START).fact)
        val proof = notices.getValue(LedgerNoticeKind.RENEWAL).proof(compiled)
        assertTrue(compiled.matchesNotice(owner.value, proof, today))
        assertFalse(compiled.matchesNotice(owner.value, proof.copy(ledgerId = newId()), today))
        val gap = date("2027-01-12").epoch
        assertEquals(date("2027-01-10").epoch, queries.coverageEnd(owner, gap))
        assertEquals(date("2027-01-15").epoch, queries.nextServiceStart(owner, gap))
        assertFalse(queries.notices(gap).any { it.subscription == owner && it.kind == LedgerNoticeKind.RENEWAL })
        assertTrue(queries.notices(gap).any { it.subscription == owner && it.kind == LedgerNoticeKind.SERVICE_START && it.fact == future })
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
        val renewal = account.purchase(subscription, next, date("2028-03-01"), date("2028-03-31"), "30", day)
        val summary = requireNotNull(LedgerQueries(account.compile()).renewalDaily(renewal, day.epoch))
        equal(upgrade.transferred.known + BigDecimal("300"), summary.current.cost.known)
        equal(summary.current.cost.known + BigDecimal("30"), requireNotNull(summary.combined).cost.known)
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
        val renewal = account.purchase(subscription, plan, end, date("2027-01-21"), "50", refundDate)
        val summary = requireNotNull(LedgerQueries(account.compile()).renewalDaily(renewal, refundDate.epoch))
        equal(BigDecimal("8"), requireNotNull(summary.current.daily))
        equal(BigDecimal("5"), requireNotNull(summary.next.daily))
        equal(BigDecimal("80"), requireNotNull(summary.combined).cost.known)
    }

    @Test fun renewalCountsOverlappingServiceDaysOnceAndKeepsUnknownCostsVisible() {
        val account = Scenario()
        val owner = account.subscription()
        val plan = account.plan(owner)
        val start = date("2027-01-01")
        val today = date("2027-01-06")
        val end = date("2027-01-11")
        account.purchase(owner, plan, start, end, "100")
        account.add(LedgerEventPayload.EntitlementGrant(owner, plan, EntitlementKind.FINITE, today, end, coverage = CoverageKind.ADDON))
        val renewal = account.purchase(owner, plan, end, date("2027-01-21"), "50", today)
        val summary = requireNotNull(LedgerQueries(account.compile()).renewalDaily(renewal, today.epoch))
        equal(BigDecimal("10"), requireNotNull(summary.current.daily))
        equal(BigDecimal("5"), requireNotNull(summary.next.daily))
        val combined = requireNotNull(summary.combined)
        assertEquals(15L, combined.days)
        assertEquals(null, combined.daily)
        assertEquals(1, combined.cost.unknown.size)
        equal(BigDecimal("100"), combined.cost.known)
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

    @Test fun compiledReportKeepsUnknownRightsAndForeignCashVisibleWithKnownCostsAndLifetime() {
        val account = Scenario()
        val start = date("2027-01-01")
        val end = date("2027-01-11")
        val knownSub = account.subscription("已知")
        account.purchase(knownSub, account.plan(knownSub), start, end, "100")
        val foreign = account.subscription("外币")
        account.purchase(foreign, account.plan(foreign), start, end, "10", currency = "USD")
        val hold = account.subscription("仅日期")
        account.add(LedgerEventPayload.EntitlementHold(hold, account.plan(hold), start, end = end))
        val lifetime = account.subscription("终身")
        val cash = account.add(LedgerEventPayload.CashPay(subscription = lifetime, on = start, amount = known("20"), source = CashSource.MANUAL))
        val entitlement = account.add(LedgerEventPayload.EntitlementGrant(lifetime, account.plan(lifetime), EntitlementKind.LIFETIME, start))
        account.add(LedgerEventPayload.AllocationAssign(cash, AllocationDestination(AllocationTargetKind.LIFETIME, entitlement), AllocationAmount.Full))
        val compiled = account.compile()
        val report = CompiledReports(compiled).calculate(start.epoch, end.epoch)
        assertEquals(1, report.unknownCashCount)
        assertEquals(2, report.unknownCostCount)
        assertEquals(1, report.unknownExchangeCount)
        equal(BigDecimal("120"), report.totalPaid)
        equal(BigDecimal("100"), report.totalAmortized)
        equal(BigDecimal("20"), report.lifetime)
        assertEquals(3, report.items.size)
        assertEquals(1, report.lifetimeItems.size)
        assertEquals(hold.value, report.services.single { it.start == null }.subscriptionId)
        assertEquals(null, report.serviceDaily.single { it.subscriptionId == foreign.value }.daily)
        val format = CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).build()
        format.parse(Reports.paymentsCsv(report).removePrefix("\uFEFF").reader()).use { csv ->
            val unknown = csv.single { it["币种"] == "USD" }
            assertEquals("10.00", unknown["原币金额"])
            assertEquals("", unknown["折算主币金额（CNY）"])
            assertEquals("未知", unknown["金额状态"])
            assertEquals("缺少汇率依据", unknown["金额待确认原因"])
        }
    }

    @Test fun mixedBundleReportUsesIncludedFrozenSharesAndExposesUnattributedBalance() {
        val account = Scenario()
        val date = date("2027-01-01")
        val end = date("2027-01-11")
        val included = account.subscription("计入")
        val excluded = account.subscription("排除", false)
        val pending = account.subscription("待分摊")
        val members = listOf(included, excluded, pending).map { subscription ->
            account.add(LedgerEventPayload.EntitlementGrant(subscription, account.plan(subscription), EntitlementKind.FINITE, date, end))
        }
        val bundle = id()
        val purchase = id()
        account.add(BundleDefine(bundle, "联合会员"))
        val cash = account.add(LedgerEventPayload.CashPay(bundle = bundle, on = date, amount = known("100"), source = CashSource.BUNDLE))
        account.add(BundlePurchase(bundle, purchase, cash, members, date))
        account.add(BundleAllocate(purchase, BundleAllocationMethod.COMPLETE_PRICES, listOf(
            BundleAllocationMember(members[0], fixed = known("30")), BundleAllocationMember(members[1], fixed = known("20")),
            BundleAllocationMember(members[2])), frozen = false))
        val compiled = account.compile()
        val report = CompiledReports(compiled).calculate(date.epoch, end.epoch)
        val aggregate = LedgerQueries(compiled).report(date.epoch, end.epoch)
        equal(aggregate.cash.known, report.totalPaid)
        equal(aggregate.consumptionTotal.known, report.totalAmortized)
        val row = report.payments.single()
        assertEquals(purchase.value, row.bundleId)
        assertTrue(row.partialPurchase)
        equal(BigDecimal("100"), row.amount)
        equal(BigDecimal("30"), row.amountBase)
        equal(BigDecimal("20"), row.excludedBase)
        equal(BigDecimal("50"), row.pendingBase)
        assertTrue(row.pendingUnknown)
        assertEquals(1, report.unknownCashCount)
        assertEquals(1, report.unallocatedUnknownCount)
        assertTrue(report.items.none { it.id == excluded.value })
    }

    @Test fun expiredUnknownStartDeclarationIsRecordedWithoutInventingCashOrServiceDays() {
        val account = Scenario()
        val subscription = account.subscription()
        val end = date("2027-01-04")
        account.add(LedgerEventPayload.EntitlementHold(subscription, account.plan(subscription), date("2027-01-10"), end = end))
        val compiled = account.compile()
        assertTrue(compiled.cash.isEmpty())
        assertTrue(compiled.costs.isEmpty())
        val report = CompiledReports(compiled).calculate(date("2027-01-01").epoch, date("2027-02-01").epoch)
        assertEquals(end.epoch, report.services.single().end)
        assertEquals(null, report.services.single().start)
        assertEquals(1, report.unknownCostCount)
        assertTrue(report.payments.isEmpty())
    }

    private class Scenario {
        val events = mutableListOf<FactEvent>()
        private val ledger = id()
        init { add(LedgerEventPayload.LedgerInit(CurrencyCode("CNY"), "Asia/Shanghai")) }
        fun add(payload: LedgerEventPayload): LedgerId = id().also { events.add(LedgerEventCodec.encode(it, payload)) }
        fun subscription(name: String = "订阅", reportIncluded: Boolean? = null): LedgerId = id().also {
            add(SubscriptionCreate(it, SubscriptionProfile(name, date("2027-01-01"), reportIncluded = reportIncluded)))
        }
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
