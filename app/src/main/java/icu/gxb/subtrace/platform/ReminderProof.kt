package icu.gxb.subtrace.platform

import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.LedgerNotice
import icu.gxb.subtrace.data.eventlog.LedgerNoticeKind
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import java.time.LocalDate
import kotlinx.serialization.Serializable

@Serializable
internal data class ReminderProof(val ledgerId: String, val fact: String, val version: String, val day: Long, val kind: LedgerNoticeKind)

@Serializable
internal data class ReminderDestination(
    val subscriptionId: String, val registerFor: Long?, val renewalProof: ReminderProof? = null, val recent: Boolean = false,
    val ledgerId: String? = renewalProof?.ledgerId,
    val widget: Boolean = false,
    val choosePayment: Boolean = false,
)

internal val LedgerNoticeKind.canRegister: Boolean get() = this in setOf(LedgerNoticeKind.RENEWAL, LedgerNoticeKind.ESTIMATED_RENEWAL, LedgerNoticeKind.FIRST_CHARGE)

internal fun LedgerNotice.proof(ledger: CompiledLedger): ReminderProof =
    ReminderProof(ledger.facts.ledgerId.value, fact.value, version.value, day, kind)

internal fun CompiledLedger.matchesReminder(subscriptionId: String, day: Long, proof: ReminderProof?): Boolean =
    proof != null && proof.kind.canRegister && proof.day == day && matchesNotice(subscriptionId, proof)

internal fun CompiledLedger.matchesNotice(subscriptionId: String, proof: ReminderProof, today: Long = LocalDate.now(timezone).toEpochDay()): Boolean {
    if (proof.ledgerId != facts.ledgerId.value) return false
    return LedgerQueries(this).notices(today).any { notice -> notice.subscription.value == subscriptionId && notice.proof(this) == proof }
}
