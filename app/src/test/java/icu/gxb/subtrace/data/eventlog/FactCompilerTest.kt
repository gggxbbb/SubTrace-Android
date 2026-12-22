package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.platform.newId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FactCompilerTest {
    @Test fun correctionsAndVoidsChangeTheSelectedVersionWithoutRewritingHistoricalFacts() {
        val ledger = id()
        val writer = id()
        val root = revision(writer, 1, emptyList(), event(LedgerEventPayload.LedgerInit(CurrencyCode("CNY"), "Asia/Shanghai")))
        val subscription = id()
        val payment = LedgerEventPayload.CashPay(subscription = subscription, on = BusinessDate("2026-12-22"),
            amount = money("300"), source = CashSource.MANUAL)
        val paidEvent = event(payment)
        val paymentId = LedgerId(paidEvent.id)
        val purchase = revision(writer, 2, listOf(root.header.id), event(SubscriptionCreate(subscription,
            SubscriptionProfile("影音", BusinessDate("2026-12-22")))), paidEvent)
        val replacement = payment.copy(amount = money("280"))
        val correction = event(FactCorrect(paymentId, paymentId, event(replacement).data))
        val corrected = revision(writer, 3, listOf(purchase.header.id), correction)
        val void = event(FactVoid(paymentId, LedgerId(correction.id), "重复录入"))
        val removed = revision(writer, 4, listOf(corrected.header.id), void)
        val history = listOf(root, purchase, corrected, removed)
        val earlier = FactCompiler.compile(ledger, LedgerId(purchase.header.id), history.map { it.header }, history.asSequence())
        val current = FactCompiler.compile(ledger, LedgerId(removed.header.id), history.map { it.header }, history.asSequence())
        assertEquals(payment, earlier.facts.getValue(paymentId).payload)
        assertTrue(earlier.facts.getValue(paymentId).active)
        assertEquals(replacement, current.facts.getValue(paymentId).payload)
        assertFalse(current.facts.getValue(paymentId).active)
        assertFalse(current.activeFacts.any { it.id == paymentId })
        assertEquals(LedgerId(void.id), current.facts.getValue(paymentId).version)
        val reactivated = revision(writer, 5, listOf(removed.header.id), event(FactCorrect(paymentId, LedgerId(void.id), event(payment).data)))
        assertEquals(payment, FactCompiler.apply(current, reactivated).facts.getValue(paymentId).payload)
        val stale = revision(writer, 5, listOf(removed.header.id), event(FactCorrect(paymentId, paymentId, event(payment).data)))
        assertThrows(FactCompileException::class.java) { FactCompiler.apply(current, stale) }
    }

    @Test fun mergeAdoptsTheOtherBranchFactIdentityAndRetainsIndependentFacts() {
        val ledger = id()
        val writer = id()
        val other = id()
        val root = revision(writer, 1, emptyList(), event(LedgerEventPayload.LedgerInit(CurrencyCode("CNY"), "Asia/Shanghai")))
        val music = event(SubscriptionCreate(id(), SubscriptionProfile("音乐", BusinessDate("2026-12-22"))))
        val video = event(SubscriptionCreate(id(), SubscriptionProfile("视频", BusinessDate("2026-12-22"))))
        val local = revision(writer, 2, listOf(root.header.id), music)
        val remote = revision(other, 1, listOf(root.header.id), video)
        val adopted = event(FactAdopt(LedgerId(video.id), LedgerId(remote.header.id), LedgerId(video.id)))
        val merged = revision(writer, 3, listOf(local.header.id, remote.header.id), adopted).let {
            it.copy(header = it.header.copy(action = JournalAction.MERGE))
        }
        val history = listOf(root, local, remote, merged)
        val compiled = FactCompiler.compile(ledger, LedgerId(merged.header.id), history.map { it.header }, history.asSequence())
        assertEquals(setOf(LedgerId(music.id), LedgerId(video.id)), compiled.activeFacts.filter { it.payload is SubscriptionCreate }.map { it.id }.toSet())
        assertEquals(LedgerId(video.id), compiled.facts.getValue(LedgerId(video.id)).version)
        assertEquals(LedgerId(merged.header.id), compiled.head)
    }

    private fun revision(writer: LedgerId, sequence: Long, parents: List<String>, vararg events: FactEvent) = JournalRevision(
        RevisionHeader(newId(), parents, writer.value, sequence, "2026-12-22T09:00:00+08:00", "2026-12-22", JournalAction.UPDATE, "更新账本"), events.toList())

    private fun event(payload: LedgerEventPayload) = LedgerEventCodec.encode(id(), payload)
    private fun money(value: String) = RecordedAmount.Known(DecimalValue(value), CurrencyCode("CNY"))
    private fun id() = LedgerId(newId())
}
