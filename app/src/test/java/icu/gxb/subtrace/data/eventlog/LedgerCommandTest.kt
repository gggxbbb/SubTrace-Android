package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.data.RecordRef
import icu.gxb.subtrace.data.serviceFactRecords
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.CashIssue
import icu.gxb.subtrace.domain.BookingTerms
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.platform.newId
import java.io.File
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LedgerCommandTest {
    @get:Rule val folder = TemporaryFolder(File("build/ledger-command-tests").apply { mkdirs() })
    private val day = LocalDate.of(2027, 1, 1).toEpochDay()

    private fun id() = LedgerId(newId())
    private fun ready(repository: LedgerRepository) = (repository.state.value as RepositoryState.Ready).ledger
    private suspend fun initialize(repository: LedgerRepository, state: LedgerState) {
        repository.open()
        val before = ready(repository)
        val date = LocalDate.ofEpochDay(day)
        val events = ScreenEventPlanner(before, date, OffsetDateTime.now()).plan(state)
        repository.commit(requireNotNull(repository.preview("登记验收订阅", date, events, before.facts.head)), credentialsConfirmed = true, warningsConfirmed = true)
    }
    private suspend fun commit(repository: LedgerRepository, command: LedgerCommand, today: Long = day): CompiledLedger {
        val before = ready(repository)
        val date = LocalDate.ofEpochDay(today)
        val events = ScreenEventPlanner(before, date, OffsetDateTime.now()).command(command)
        val preview = requireNotNull(repository.preview("权益操作验收", date, events, before.facts.head))
        repository.commit(preview, credentialsConfirmed = true, warningsConfirmed = true)
        return ready(repository)
    }

    @Test fun pauseAndEarlyResumeMoveTheChosenPrepaidRightsAndPreserveDailyCost() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("pause.jsonl"), id())
        val owner = id()
        val first = id()
        val next = id()
        val subscription = Subscription(owner.value, "会员", startDay = day)
        initialize(repository, LedgerState(subscriptions = mapOf(owner.value to subscription), payments = listOf(
            Payment(first.value, owner.value, day, day, day + 30, Money("30", "CNY")),
            Payment(next.value, owner.value, day, day + 30, day + 60, Money("30", "CNY")),
        ).associateBy(Payment::id)))
        val paused = commit(repository, LedgerCommand.Pause(owner, first, day + 5, day + 10, PauseMode.EXTEND, true))
        assertEquals(day + 35, paused.entitlements.getValue(first).actualEnd)
        assertEquals(day + 35, paused.entitlements.getValue(next).definition.start)
        assertEquals(null, LedgerQueries(paused).costOn(owner, day + 6))
        val pause = paused.facts.activeFacts.single { it.payload is LedgerEventPayload.EntitlementPause }
        assertTrue(RecordRef(RecordKind.FACT, pause.id.value) in paused.serviceFactRecords())
        val resumed = commit(repository, LedgerCommand.Resume(owner, pause.id, day + 7, true), day + 7)
        assertEquals(day + 32, resumed.entitlements.getValue(first).actualEnd)
        assertEquals(day + 32, resumed.entitlements.getValue(next).definition.start)
        assertEquals(0, LedgerQueries(resumed).costOn(owner, day + 7)?.known?.compareTo("1".toBigDecimal()))
        val exported = repository.exportBackup(folder.root.resolve("pause-export.jsonl"))
        assertEquals(resumed.entitlements, exported.compiled.entitlements)
    }

    @Test fun trialGraceParallelAndPendingCashHaveIndependentCostsAndNotices() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("service-types.jsonl"), id())
        val owner = id()
        val subscription = Subscription(owner.value, "阅读", startDay = day)
        initialize(repository, LedgerState(subscriptions = mapOf(owner.value to subscription)))
        val trial = id()
        val grace = id()
        val addon = id()
        val expected = RecordedAmount.Known(DecimalValue("20"), CurrencyCode("CNY"))
        val trialState = commit(repository, LedgerCommand.RegisterService(owner, trial, ServiceRegistrationKind.TRIAL, "试用套餐",
            day, day + 7, free = true, firstChargeDay = day + 7, firstCharge = expected, convertsTo = "正式套餐"))
        assertTrue(LedgerQueries(trialState).entitlementCost(trial).complete)
        assertEquals(0, LedgerQueries(trialState).entitlementCost(trial).known.signum())
        assertTrue(trialState.cash.isEmpty())
        val graceState = commit(repository, LedgerCommand.RegisterService(owner, grace, ServiceRegistrationKind.GRACE, "正式套餐", day + 7, day + 10, free = true))
        assertTrue(LedgerQueries(graceState).notices(day).any { it.kind == LedgerNoticeKind.GRACE_END })
        val pending = commit(repository, LedgerCommand.RegisterService(owner, addon, ServiceRegistrationKind.ADDON, "附加服务", day, day + 5,
            cash = CashDraft(day, RecordedAmount.Pending, pendingReminderDay = day + 2)))
        val notices = LedgerQueries(pending).notices(day)
        assertTrue(notices.any { it.kind == LedgerNoticeKind.CASH_PENDING && it.day == day + 2 })
        assertTrue(notices.any { it.kind == LedgerNoticeKind.TRIAL_END })
        assertTrue(notices.any { it.kind == LedgerNoticeKind.FIRST_CHARGE })
        assertTrue(notices.any { it.kind == LedgerNoticeKind.ADDON_END })
        assertFalse(LedgerQueries(pending).entitlementCost(addon).complete)
        assertEquals(day + 10, LedgerQueries(pending).coverageEnd(owner, day))
        val changed = commit(repository, LedgerCommand.SchedulePlan(owner, "基础套餐", day + 10, BillingPeriod(PeriodUnit.MONTH, 1)))
        assertTrue(LedgerQueries(changed).notices(day).any { it.kind == LedgerNoticeKind.PLAN_CHANGE && it.day == day + 10 })
        val cancelled = commit(repository, LedgerCommand.Renewal(owner, day, false))
        assertFalse(LedgerQueries(cancelled).notices(day).any { it.kind == LedgerNoticeKind.FIRST_CHARGE })
        assertTrue(LedgerQueries(cancelled).notices(day).any { it.kind == LedgerNoticeKind.TRIAL_END })
    }

    @Test fun explicitlyEndedTrialDropsBothNoticesWithoutCancellingOtherRenewals() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("end-trial.jsonl"), id())
        val owner = id()
        val trial = id()
        initialize(repository, LedgerState(subscriptions = mapOf(owner.value to Subscription(owner.value, "试用", startDay = day))))
        val registered = commit(repository, LedgerCommand.RegisterService(owner, trial, ServiceRegistrationKind.TRIAL, "试用",
            day, day + 7, free = true, firstChargeDay = day + 8))
        assertEquals(2, LedgerQueries(registered).notices(day).count { it.fact == trial })
        val ended = commit(repository, LedgerCommand.End(owner, trial, day + 2), day + 2)
        val query = LedgerQueries(ended)
        assertTrue(query.renewalEnabled(owner, day + 2))
        assertTrue(query.notices(day + 2).none { it.fact == trial })
        assertTrue(query.notices(day + 8).none { it.fact == trial })
        assertTrue(ended.cash.isEmpty())
    }

    @Test fun movingATrialPreservesItsFirstChargePlanAndNotice() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("trial-ownership.jsonl"), id())
        val owner = id()
        val split = id()
        val destination = id()
        val trial = id()
        val subscriptions = listOf(Subscription(owner.value, "试用来源", startDay = day),
            Subscription(destination.value, "目标", startDay = day)).associateBy(Subscription::id)
        initialize(repository, LedgerState(subscriptions = subscriptions))
        commit(repository, LedgerCommand.RegisterService(owner, trial, ServiceRegistrationKind.TRIAL, "试用套餐",
            day, day + 7, free = true, firstChargeDay = day + 7, convertsTo = "正式套餐"))
        val divided = commit(repository, LedgerCommand.SplitSubscription(owner, split, "独立试用", day, listOf(trial), emptyList(), emptyList()))
        val divisionPlan = divided.plans.getValue(requireNotNull(divided.entitlements.getValue(trial).definition.conversionPlan))
        assertEquals(split, divisionPlan.subscription)
        val merged = commit(repository, LedgerCommand.MergeSubscriptions(split, destination, day, false))
        val conversion = merged.plans.getValue(requireNotNull(merged.entitlements.getValue(trial).definition.conversionPlan))
        assertEquals(destination, conversion.subscription)
        assertEquals("正式套餐", conversion.name)
        assertTrue(LedgerQueries(merged).notices(day).any { it.kind == LedgerNoticeKind.FIRST_CHARGE })
        val projected = ScreenLedgerProjection(merged, day + 7).state()
        val payment = Payment(id().value, destination.value, day + 7, day + 7, day + 37, Money("20", "CNY"), planName = conversion.name)
        val date = LocalDate.ofEpochDay(day + 7)
        val events = ScreenEventPlanner(merged, date, OffsetDateTime.now()).plan(projected.copy(payments = projected.payments + (payment.id to payment)))
        repository.commit(requireNotNull(repository.preview("登记试用首次扣款", date, events, merged.facts.head)), warningsConfirmed = true)
        val charged = ready(repository)
        assertFalse(LedgerQueries(charged).notices(day + 7).any { it.kind == LedgerNoticeKind.FIRST_CHARGE })
        assertFalse(LedgerQueries(charged).notices(day + 7).any { it.kind == LedgerNoticeKind.TRIAL_END })
    }

    @Test fun endingAFuturePurchaseRecognizesLossOnTheActualCancellationDate() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("future-cancellation.jsonl"), id())
        val owner = id()
        val payment = id()
        val subscription = Subscription(owner.value, "预购", startDay = day)
        initialize(repository, LedgerState(subscriptions = mapOf(owner.value to subscription), payments = mapOf(payment.value to
            Payment(payment.value, owner.value, day, day + 30, day + 60, Money("60", "CNY")))))
        val ended = commit(repository, LedgerCommand.End(owner, payment, day))
        assertEquals(day + 30, ended.entitlements.getValue(payment).actualEnd)
        assertFalse(ended.entitlements.getValue(payment).activeOn(day + 30))
        val loss = ended.entries.single { it.kind == AllocationTargetKind.LOSS }
        assertEquals(day, loss.date)
        assertEquals(0, loss.value.known.compareTo("60".toBigDecimal()))
    }

    @Test fun ordinaryPendingPaymentCanBeCorrectedAndRefundedInSeparateMovements() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("refunds.jsonl"), id())
        val owner = id()
        val entitlement = id()
        val pending = Payment(entitlement.value, owner.value, day, day, day + 30,
            cashIssue = CashIssue.Pending(day + 1))
        initialize(repository, LedgerState(subscriptions = mapOf(owner.value to Subscription(owner.value, "待补录", startDay = day)),
            payments = mapOf(pending.id to pending)))
        val original = ready(repository)
        val cash = original.cash.values.single().id
        assertEquals(RecordedAmount.Pending, original.cash.getValue(cash).original)
        assertTrue(LedgerQueries(original).notices(day).any { it.kind == LedgerNoticeKind.CASH_PENDING })
        fun amount(value: String, on: Long) = CashDraft(on, RecordedAmount.Known(DecimalValue(value), CurrencyCode("CNY")), Money(value, "CNY"))
        val corrected = commit(repository, LedgerCommand.CorrectCash(owner, cash, amount("60", day)), day + 1)
        assertEquals(setOf(cash), corrected.cash.keys)
        assertFalse(LedgerQueries(corrected).notices(day + 1).any { it.kind == LedgerNoticeKind.CASH_PENDING })
        val firstRefund = id()
        val first = commit(repository, LedgerCommand.Refund(owner, cash, entitlement, firstRefund, amount("10", day + 2), RefundPurpose.PRICE_REDUCTION), day + 2)
        assertEquals(1, first.refunds.size)
        val correctedRefund = commit(repository, LedgerCommand.Refund(owner, cash, entitlement, firstRefund, amount("10", day + 3), RefundPurpose.PRICE_REDUCTION,
            correcting = true), day + 3)
        assertEquals(setOf(firstRefund), correctedRefund.refunds.keys)
        assertEquals(day + 3, correctedRefund.refunds.getValue(firstRefund).on)
        val ended = commit(repository, LedgerCommand.Refund(owner, cash, entitlement, id(), amount("20", day + 12), RefundPurpose.EARLY_END,
            actualEnd = day + 10), day + 12)
        assertEquals(2, ended.refunds.size)
        assertEquals(day + 10, ended.entitlements.getValue(entitlement).actualEnd)
        assertEquals(0, ended.refunds.values.map { it.principal }.totalValue().known.compareTo("30".toBigDecimal()))
        assertTrue(ended.entries.any { it.kind == AllocationTargetKind.LOSS && it.date == day + 10 })
        val backup = repository.exportBackup(folder.root.resolve("refunds-export.jsonl"))
        assertEquals(ended.refunds, backup.compiled.refunds)
    }

    @Test fun predepositGiftSpendingWithdrawalAndExpiryKeepActualCashSeparate() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("merchant.jsonl"), id())
        val owner = id()
        val entitlement = id()
        val deposit = id()
        val gift = id()
        initialize(repository, LedgerState(subscriptions = mapOf(owner.value to Subscription(owner.value, "余额", startDay = day))))
        fun amount(value: String, on: Long) = CashDraft(on, RecordedAmount.Known(DecimalValue(value), CurrencyCode("CNY")), Money(value, "CNY"))
        val funded = commit(repository, LedgerCommand.AddCredit(owner, deposit, amount("100", day), CreditSource.PREDEPOSIT, day + 30))
        assertEquals(1, funded.cash.size)
        val gifted = commit(repository, LedgerCommand.AddCredit(owner, gift, amount("20", day), CreditSource.GIFT, day + 30))
        assertEquals(1, gifted.cash.size)
        commit(repository, LedgerCommand.RegisterService(owner, entitlement, ServiceRegistrationKind.ADDON, "附加权益", day, day + 30, free = true))
        val spent = commit(repository, LedgerCommand.SpendCredit(owner, deposit, entitlement, amount("40", day + 1)), day + 1)
        assertEquals(0, spent.merchantBalances.getValue(deposit).balance.known.compareTo("60".toBigDecimal()))
        val giftSpent = commit(repository, LedgerCommand.SpendCredit(owner, gift, entitlement, amount("10", day + 1)), day + 1)
        assertEquals(0, LedgerQueries(giftSpent).entitlementCost(entitlement).known.compareTo("40".toBigDecimal()))
        val withdrawn = commit(repository, LedgerCommand.WithdrawCredit(owner, deposit, amount("25", day + 2)), day + 2)
        assertEquals(0, withdrawn.merchantBalances.getValue(deposit).balance.known.compareTo("35".toBigDecimal()))
        assertEquals(RefundPurpose.MERCHANT_WITHDRAWAL, withdrawn.refunds.values.single().purpose)
        val expired = commit(repository, LedgerCommand.ExpireCredit(owner, deposit, day + 30), day + 30)
        assertEquals(0, expired.merchantBalances.getValue(deposit).balance.known.signum())
        assertTrue(expired.entries.any { it.kind == AllocationTargetKind.LOSS && it.date == day + 30 && it.value.known.compareTo("35".toBigDecimal()) == 0 })
        assertEquals(1, expired.cash.size)
        assertEquals(1, expired.refunds.size)
    }

    @Test fun knownForeignPrincipalRetainsBothOriginalAmountsAndConfirmedExchangeDifference() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("foreign-refund.jsonl"), id())
        val owner = id()
        val entitlement = id()
        val payment = Payment(entitlement.value, owner.value, day, day, day + 30, cashIssue = CashIssue.Unconverted("10", "USD"))
        initialize(repository, LedgerState(subscriptions = mapOf(owner.value to Subscription(owner.value, "外币", startDay = day)),
            payments = mapOf(payment.id to payment)))
        val initial = ready(repository)
        val cash = initial.cash.values.single()
        assertEquals(RecordedAmount.Known(DecimalValue("10"), CurrencyCode("USD")), cash.original)
        assertTrue(cash.value.unknown.any { it.reason == UnknownReason.EXCHANGE })
        val booked = Money("10", "USD", BookingTerms("CNY", settled = "70"))
        val corrected = commit(repository, LedgerCommand.CorrectCash(owner, cash.id, CashDraft(day, cash.original, booked)))
        assertEquals(0, corrected.cash.getValue(cash.id).value.known.compareTo("70".toBigDecimal()))
        val returned = CashDraft(day + 1, RecordedAmount.Known(DecimalValue("15"), CurrencyCode("CNY")), Money("15", "CNY"))
        val refundId = id()
        val command = LedgerCommand.Refund(owner, cash.id, entitlement, refundId, returned, RefundPurpose.PRICE_REDUCTION, DecimalValue("2"))
        val failure = runCatching { commit(repository, command, day + 1) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        val refunded = commit(repository, command.copy(confirmExchangeDifference = true), day + 1)
        val refund = refunded.refunds.getValue(refundId)
        assertEquals(0, refund.principal.known.compareTo("14".toBigDecimal()))
        assertEquals(0, refund.exchangeDifference.known.compareTo("1".toBigDecimal()))
        assertEquals(1, refunded.refunds.size)
        assertEquals(0, refunded.entries.single { it.kind == AllocationTargetKind.EXCHANGE_ADJUSTMENT }.value.known.compareTo("-1".toBigDecimal()))
    }

    @Test fun splittingAndMergingSubscriptionsMoveAssociatedRightsWithoutCreatingCash() = runBlocking {
        val repository = LedgerRepository(folder.root.resolve("ownership.jsonl"), id())
        val owner = id()
        val target = id()
        val split = id()
        val first = id()
        val second = id()
        val credit = id()
        val subscription = Subscription(owner.value, "原订阅", startDay = day, account = "原账号")
        val destination = Subscription(target.value, "目标订阅", startDay = day)
        initialize(repository, LedgerState(subscriptions = listOf(subscription, destination).associateBy(Subscription::id), payments = listOf(
            Payment(first.value, owner.value, day, day, day + 30, Money("30", "CNY")),
            Payment(second.value, owner.value, day, day + 30, day + 60, Money("60", "CNY")),
        ).associateBy(Payment::id)))
        fun amount(value: String) = CashDraft(day, RecordedAmount.Known(DecimalValue(value), CurrencyCode("CNY")), Money(value, "CNY"))
        commit(repository, LedgerCommand.AddCredit(owner, credit, amount("20"), CreditSource.PREDEPOSIT, null))
        val original = commit(repository, LedgerCommand.SpendCredit(owner, credit, first, amount("10")))
        val originalCash = original.cash.keys
        val isolated = commit(repository, LedgerCommand.SplitSubscription(owner, split, "拆分服务", day, listOf(first), emptyList(), emptyList()))
        assertEquals(split, isolated.entitlements.getValue(first).subscription)
        assertEquals(owner, isolated.entitlements.getValue(second).subscription)
        assertEquals(split, isolated.merchantBalances.getValue(credit).subscription)
        assertEquals(originalCash, isolated.cash.keys)
        assertEquals(0, LedgerQueries(isolated).entitlementCost(first).known.compareTo("40".toBigDecimal()))
        val merged = commit(repository, LedgerCommand.MergeSubscriptions(split, target, day, false))
        assertTrue(merged.subscriptions.getValue(split).removed)
        assertEquals(listOf("拆分服务"), merged.subscriptions.getValue(target).aliases)
        assertEquals(target, merged.entitlements.getValue(first).subscription)
        assertEquals(target, merged.merchantBalances.getValue(credit).subscription)
        assertEquals(originalCash, merged.cash.keys)
        assertEquals(0, LedgerQueries(merged).report(day, day + 60).cash.known.compareTo(LedgerQueries(original).report(day, day + 60).cash.known))
        val projected = ScreenLedgerProjection(merged, day).state()
        val revisedPayment = projected.payments.getValue(first.value).copy(note = "更正移交后备注", planName = "更正套餐")
        val revisedState = projected.copy(payments = projected.payments + (first.value to revisedPayment))
        val date = LocalDate.ofEpochDay(day)
        val events = ScreenEventPlanner(merged, date, OffsetDateTime.now()).plan(revisedState)
        repository.commit(requireNotNull(repository.preview("更正移交后的服务", date, events, merged.facts.head)), warningsConfirmed = true)
        val revised = ready(repository)
        assertEquals(target, revised.entitlements.getValue(first).subscription)
        assertEquals("更正套餐", revised.plans.getValue(revised.entitlements.getValue(first).definition.plan).name)
        assertEquals("更正移交后备注", ScreenLedgerProjection(revised, day).state().payments.getValue(first.value).note)
        assertEquals(originalCash, revised.cash.keys)
        val exported = repository.exportBackup(folder.root.resolve("ownership-export.jsonl"))
        assertEquals(revised.entitlements, exported.compiled.entitlements)
        assertEquals(revised.merchantBalances, exported.compiled.merchantBalances)
    }
}
