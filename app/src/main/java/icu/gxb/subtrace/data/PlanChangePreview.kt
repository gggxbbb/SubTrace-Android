package icu.gxb.subtrace.data

import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PlanPeriods
import icu.gxb.subtrace.domain.isBundleAllocation
import java.math.BigDecimal

/** 当前和目标版本的关系一起参与计算，才能正确处理恢复后改变来源的升级。 */
internal fun relatedPlanPayments(
    seeds: Set<String>,
    payments: Iterable<Payment>,
    includeSources: Boolean,
): Set<String> {
    val edges = mutableMapOf<String, MutableSet<String>>()
    for (payment in payments) {
        val change = payment.upgrade ?: continue
        for (source in listOfNotNull(change.sourcePaymentId) + change.additionalSources) {
            edges.getOrPut(source) { mutableSetOf() }.add(payment.id)
            if (includeSources) edges.getOrPut(payment.id) { mutableSetOf() }.add(source)
        }
    }
    val seen = seeds.toMutableSet()
    val pending = ArrayDeque(seeds)
    while (pending.isNotEmpty()) {
        for (next in edges[pending.removeFirst()].orEmpty()) {
            if (seen.add(next)) pending.addLast(next)
        }
    }
    return seen
}

internal fun LedgerState.removePaymentWithUpgrades(paymentId: String): LedgerState {
    val payment = requireNotNull(payments[paymentId]) { "服务记录已删除，请重新核对" }
    require(!isBundleAllocation(payment)) { "请在联合会员中处理这项权益" }
    val removed = relatedPlanPayments(setOf(paymentId), payments.values, includeSources = false)
    return copy(payments = payments - removed)
}

internal class PlanChangePreview internal constructor(
    val before: LedgerState,
    val after: LedgerState,
    val affectedPaymentIds: Set<String>,
    val requiresReview: Boolean,
    private val subscriptions: Set<String>,
    private val transform: (LedgerState) -> LedgerState,
    private val bundleIds: Set<String> = emptySet(),
) {
    val effects: List<PlanCostChange> by lazy { planCostChanges(before, after, affectedPaymentIds) }
    private fun matches(current: LedgerState, expected: LedgerState): Boolean =
        subscriptions.all { current.subscriptions[it] == expected.subscriptions[it] } &&
            current.payments.filterValues { it.subscriptionId in subscriptions } ==
            expected.payments.filterValues { it.subscriptionId in subscriptions } &&
            bundleIds.all { current.bundles[it] == expected.bundles[it] && current.bundleReceipts[it] == expected.bundleReceipts[it] } &&
            current.fx == expected.fx

    fun applyTo(current: LedgerState): LedgerState {
        if (matches(current, after)) return current
        if (!matches(current, before)) throw StalePreviewException()
        val next = Billing.retainReceiptFacts(transform(current))
        if (!matches(next, after)) throw StalePreviewException()
        return next
    }
}

internal data class PlanCostSnapshot(
    val name: String,
    val endDay: Long?,
    val currency: String,
    val serviceCost: BigDecimal?,
    val transfer: BigDecimal?,
    val loss: BigDecimal?,
    val lifetime: Boolean,
)

internal data class PlanCostChange(val paymentId: String, val before: PlanCostSnapshot?, val after: PlanCostSnapshot?)

internal fun planCostChanges(before: LedgerState, after: LedgerState, selected: Set<String>? = null): List<PlanCostChange> {
    val records = before.payments.values + after.payments.values
    val upgraded = records.filter { it.upgrade != null }.mapTo(mutableSetOf(), Payment::id)
    if (upgraded.isEmpty()) return emptyList()
    val related = relatedPlanPayments(upgraded, records, includeSources = true)
    val ids = selected?.intersect(related) ?: related
    fun snapshots(state: LedgerState): Map<String, PlanCostSnapshot> = buildMap {
        for ((subscriptionId, rows) in state.payments.values.groupBy(Payment::subscriptionId)) {
            val affected = rows.filter { it.id in ids }
            if (affected.isEmpty()) continue
            val periods = PlanPeriods(state.subscriptions.getValue(subscriptionId), rows)
            val costs = periods.costs()
            val byPayment = costs.segments.filterNot { it.upgradeLoss }.groupBy { it.paymentId }
            for (payment in affected) {
                val upgrade = costs.upgrades[payment.id]
                val service = byPayment[payment.id]?.sumOf { it.net }
                    ?: BigDecimal.ZERO.takeIf { !payment.lifetime && (payment.amount != null || upgrade?.cost != null) }
                put(payment.id, PlanCostSnapshot(periods.name(payment), periods.end(payment), state.fx.baseCurrency,
                    service?.let(state.fx::display), upgrade?.transfer?.let(state.fx::display),
                    upgrade?.loss?.takeIf { it.signum() != 0 }?.let(state.fx::display), payment.lifetime))
            }
        }
    }
    val previous = snapshots(before)
    val next = snapshots(after)
    return ids.mapNotNull { id ->
        val old = previous[id]
        val new = next[id]
        if (old == new) null else PlanCostChange(id, old, new)
    }.sortedWith(compareBy({ (it.after ?: it.before)?.endDay }, PlanCostChange::paymentId))
}

internal fun LedgerState.previewPlanChange(
    subscriptionId: String,
    paymentId: String? = null,
    transform: (LedgerState) -> LedgerState,
): PlanChangePreview {
    val next = Billing.retainReceiptFacts(transform(this))
    Billing.validate(next)
    Billing.validateEdits(this, next)
    val original = payments.filterValues { it.subscriptionId == subscriptionId }
    val updated = next.payments.filterValues { it.subscriptionId == subscriptionId }
    val all = original.values + updated.values
    val seeds = (original.keys + updated.keys).filterTo(mutableSetOf()) { original[it] != updated[it] }
    if (paymentId != null) seeds += paymentId
    if (subscriptions[subscriptionId]?.expiryDay != next.subscriptions[subscriptionId]?.expiryDay) {
        all.filter { it.upgrade != null && it.upgrade.sourcePaymentId == null }.mapTo(seeds, Payment::id)
    }
    val affected = relatedPlanPayments(seeds, all, includeSources = true)
    val linked = all.any { it.id in affected && it.upgrade != null }
    val editing = paymentId == null || paymentId in original
    return PlanChangePreview(this, next, affected, linked && editing && this != next, setOf(subscriptionId), transform)
}

/** 更正整单时保留个人实付和服务日期，移除成员只解除直接使用该成员抵扣的升级。 */
internal fun LedgerState.previewBundleChange(
    bundleId: String,
    retainedMembers: Set<String>? = null,
    transform: (LedgerState) -> LedgerState,
): PlanChangePreview {
    val original = payments.values.filter { it.bundleId == bundleId }
    val removed = original.filter { retainedMembers != null && it.subscriptionId !in retainedMembers }
        .mapTo(mutableSetOf(), Payment::id)
    fun change(current: LedgerState): LedgerState {
        val detached = if (removed.isEmpty()) current else current.copy(payments = current.payments.mapValues { (_, payment) ->
            val change = payment.upgrade
            if (change != null && (change.sourcePaymentId in removed || change.additionalSources.any { it in removed }))
                payment.copy(upgrade = null) else payment
        })
        return Billing.retainReceiptFacts(transform(detached))
    }
    val next = change(this)
    Billing.validate(next)
    Billing.validateEdits(this, next)
    val all = payments.values + next.payments.values
    val affectedPurchases = (bundles.keys + next.bundles.keys + bundleReceipts.keys + next.bundleReceipts.keys)
        .filterTo(mutableSetOf()) { bundles[it] != next.bundles[it] || bundleReceipts[it] != next.bundleReceipts[it] }.apply { add(bundleId) }
    val members = payments.values.filter { it.bundleId in affectedPurchases } + next.payments.values.filter { it.bundleId in affectedPurchases }
    val seeds = members.mapTo(mutableSetOf(), Payment::id)
    val related = relatedPlanPayments(seeds, all, includeSources = false)
    val owners = members.mapTo(mutableSetOf(), Payment::subscriptionId)
    val changedUpgrades = (related - seeds).any { payments[it]?.upgrade != next.payments[it]?.upgrade }
    val review = changedUpgrades || planCostChanges(this, next, related).isNotEmpty()
    return PlanChangePreview(this, next, related, review, owners, ::change, affectedPurchases)
}
