package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.data.RecordRef
import icu.gxb.subtrace.data.serviceFactRecords
import icu.gxb.subtrace.domain.LedgerState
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
}
