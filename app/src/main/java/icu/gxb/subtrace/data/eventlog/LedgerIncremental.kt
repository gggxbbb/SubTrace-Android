package icu.gxb.subtrace.data.eventlog

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap

internal data class LedgerCompiledRevision(val ledger: CompiledLedger, val added: CompiledLedger? = null)

/** 新增的独立订阅及其对价无需重新编译已有权益。涉及已有身份或共享依据的操作仍交给完整编译器。 */
internal fun compileIndependentSubscriptions(parent: CompiledLedger, facts: CompiledFacts, revision: JournalRevision): CompiledLedger? {
    if (revision.header.action != JournalAction.UPDATE || revision.header.parents.size != 1) return null
    val changed = revision.events.map { event ->
        val key = LedgerId(event.id)
        facts.facts[key]?.takeIf { it.active && it.version == key && key !in parent.facts.facts } ?: return null
    }
    val subscriptions = changed.mapNotNull { it.payload as? SubscriptionCreate }
    val owners = subscriptions.mapTo(mutableSetOf()) { it.subscription }
    if (owners.isEmpty() || subscriptions.any { it.subscription in parent.subscriptions || it.profile.category != null }) return null
    val plans = changed.mapNotNull { it.payload as? LedgerEventPayload.PlanDefine }.mapTo(mutableSetOf()) { it.plan }
    if (plans.any(parent.plans::containsKey)) return null
    val entitlements = changed.filter { it.payload is LedgerEventPayload.EntitlementGrant || it.payload is LedgerEventPayload.EntitlementHold }.mapTo(mutableSetOf()) { it.id }
    val cash = changed.filter { it.payload is LedgerEventPayload.CashPay }.mapTo(mutableSetOf()) { it.id }
    fun localBooking(booking: BookingEvidence?) = booking == null || booking.currencyVersion == null && booking.quote == null
    val independent = changed.all { fact -> when (val event = fact.payload) {
        is SubscriptionCreate -> true
        is LedgerEventPayload.PlanDefine -> event.subscription in owners
        is LedgerEventPayload.PlanSchedule -> event.subscription in owners && event.plan in plans
        is LedgerEventPayload.PlanPrice -> event.plan in plans && localBooking(event.booking)
        is LedgerEventPayload.EntitlementGrant -> event.subscription in owners && event.plan in plans
        is LedgerEventPayload.EntitlementHold -> event.subscription in owners && event.plan in plans
        is LedgerEventPayload.CashPay -> event.subscription in owners && event.bundle == null && localBooking(event.booking)
        is LedgerEventPayload.AllocationAssign -> event.cash in cash && event.destination.reference in entitlements &&
            event.destination.kind in setOf(AllocationTargetKind.ENTITLEMENT, AllocationTargetKind.LIFETIME) &&
            ((event.amount as? AllocationAmount.Fixed)?.booking.let(::localBooking))
        else -> false
    } }
    if (!independent) return null
    val initializer = requireNotNull(facts.initializer)
    val local = persistentMapOf(initializer to facts.facts.getValue(initializer)).builder()
    changed.forEach { local[it.id] = it }
    return LedgerCompiler.compile(CompiledFacts(facts.ledgerId, facts.head, local.build(), initializer)).copy(timezone = parent.timezone)
}

internal fun CompiledLedger.withIndependentSubscriptions(facts: CompiledFacts, added: CompiledLedger): CompiledLedger = copy(
    facts = facts,
    subscriptions = subscriptions.extend(added.subscriptions), plans = plans.extend(added.plans),
    entitlements = entitlements.extend(added.entitlements), cash = cash.extend(added.cash),
    allocations = allocations.extend(added.allocations), costs = costs.extend(added.costs), entries = entries.extend(added.entries),
    diagnostics = diagnostics.extend(added.diagnostics),
)

private fun <K, V> Map<K, V>.extend(added: Map<K, V>): PersistentMap<K, V> =
    (this as? PersistentMap<K, V> ?: toPersistentMap()).putAll(added)

private fun <T> List<T>.extend(added: List<T>): PersistentList<T> =
    (this as? PersistentList<T> ?: toPersistentList()).addAll(added)
