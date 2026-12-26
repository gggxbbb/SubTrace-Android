package icu.gxb.subtrace.data.eventlog

internal data class ReportCashMovement(
    val payment: LedgerCash,
    val refund: LedgerRefund?,
    val purchase: BundlePurchase?,
    val entitlement: LedgerId?,
    val value: LedgerValue,
    val excluded: LedgerValue = LedgerValue.ZERO,
    val unallocated: LedgerValue = LedgerValue.ZERO,
    val partial: Boolean = false,
    val pendingBalance: LedgerValue = unallocated,
) {
    val id get() = refund?.id ?: payment.id
    val day get() = refund?.on ?: payment.on
    val original get() = refund?.original ?: payment.original
    val signedValue get() = if (refund == null) value else LedgerValue.ZERO - value
}

/** 按订阅的报表范围筛选编译结果，现金明细与汇总使用相同的购买身份和退款归属。 */
internal class LedgerReportInputs(private val ledger: CompiledLedger) {
    private val purchases = ledger.facts.activeFacts.mapNotNull { it.payload as? BundlePurchase }.associateBy { it.cash }
    private val allocations = ledger.allocations.groupBy { it.cash }
    private val unassigned = ledger.entries.filter { it.kind == AllocationTargetKind.UNALLOCATED }.groupBy { it.fact }
    private val unassignedAllocations = ledger.allocations.filter { it.destination.kind == AllocationTargetKind.UNALLOCATED }
    private val unassignedAllocationFacts = unassignedAllocations.mapTo(mutableSetOf()) { it.fact }
    private val unassignedByPayment = unassignedAllocations.groupBy { it.cash }

    fun included(id: LedgerId?): Boolean {
        if (id == null) return true
        val subscription = ledger.subscriptions[id] ?: return false
        if (subscription.removed && !subscription.retainCash) return false
        return subscription.profile.reportIncluded ?: !subscription.archived
    }

    private fun includedEntitlement(id: LedgerId): Boolean = included(ledger.entitlements.getValue(id).subscription)

    private fun pending(payment: LedgerCash): LedgerValue = unassigned[payment.id].orEmpty().map { it.value }.totalValue() +
        unassignedByPayment[payment.id].orEmpty().map { it.amount }.totalValue()

    private fun entitlement(payment: LedgerCash): LedgerId? = allocations[payment.id].orEmpty()
        .mapNotNull { allocation -> allocation.destination.reference?.takeIf(ledger.entitlements::containsKey) }.distinct().singleOrNull()

    fun cash(interval: DayRange): List<ReportCashMovement> = buildList {
        for (payment in ledger.cash.values.filter { it.on in interval }) {
            val purchase = purchases[payment.id]
            val unallocated = pending(payment)
            if (purchase == null) {
                if (included(payment.subscription)) add(ReportCashMovement(payment, null, null, entitlement(payment), payment.value, unallocated = unallocated))
                continue
            }
            val members = purchase.members.filter(::includedEntitlement)
            if (members.isEmpty()) continue
            if (members.size == purchase.members.size) {
                add(ReportCashMovement(payment, null, purchase, null, payment.value, unallocated = unallocated))
            } else {
                val parts = allocations[payment.id].orEmpty()
                val selected = parts.filter { it.destination.reference in members }.map { it.amount }.totalValue()
                val excluded = parts.filter { it.destination.reference in purchase.members && it.destination.reference !in members }.map { it.amount }.totalValue()
                val unknown = unallocated.known.signum() != 0 || !unallocated.complete
                val attributed = if (unknown) selected.withUnknown(payment.id, UnknownReason.ALLOCATION) else selected
                val pendingAttribution = if (unknown) LedgerValue.unknown(payment.id, UnknownReason.ALLOCATION) else LedgerValue.ZERO
                add(ReportCashMovement(payment, null, purchase, null, attributed, excluded, pendingAttribution, partial = true, pendingBalance = unallocated))
            }
        }
        for (refund in ledger.refunds.values.filter { it.on in interval && it.purpose != RefundPurpose.MERCHANT_BALANCE }) {
            val payment = ledger.cash.getValue(refund.payment)
            if (refund.purpose == RefundPurpose.MERCHANT_WITHDRAWAL) {
                if (included(refund.owner)) add(ReportCashMovement(payment, refund, null, null, refund.value))
                continue
            }
            val purchase = purchases[payment.id]
            val owner = refund.owner ?: refund.entitlement?.let { ledger.entitlements.getValue(it).subscription } ?: payment.subscription
            if (owner != null || purchase == null) {
                if (included(owner)) add(ReportCashMovement(payment, refund, purchase, refund.entitlement ?: entitlement(payment), refund.value))
            } else {
                val targetIds = purchase.members.map { ledger.entitlements.getValue(it).subscription }
                if (targetIds.none(::included)) continue
                val all = targetIds.all(::included)
                val amount = if (all) refund.value else LedgerValue.unknown(refund.id, UnknownReason.ALLOCATION)
                add(ReportCashMovement(payment, refund, purchase, null, amount, partial = !all))
            }
        }
    }.sortedWith(compareBy(ReportCashMovement::day, { it.id.value }))

    /** 先按报表规则选取收付款，再按该笔购买实际保存的成员份额归属到分类。 */
    fun cashByCategory(movements: List<ReportCashMovement>): Map<String?, LedgerValue> {
        val totals = linkedMapOf<String?, LedgerValue>()
        fun category(owner: LedgerId?) = owner?.let { ledger.subscriptions.getValue(it).profile.category?.value }
        fun add(key: String?, amount: LedgerValue) {
            totals[key] = (totals[key] ?: LedgerValue.ZERO) + amount
        }
        for (movement in movements) {
            val refund = movement.refund
            val purchase = movement.purchase
            val owner = refund?.owner ?: refund?.entitlement?.let { ledger.entitlements.getValue(it).subscription }
                ?: movement.payment.subscription
            if (purchase == null || refund != null && owner != null) {
                add(category(owner), movement.signedValue)
                continue
            }
            val groups = purchase.members.filter(::includedEntitlement)
                .groupBy { category(ledger.entitlements.getValue(it).subscription) }
            if (groups.size == 1 && !movement.partial) {
                add(groups.keys.single(), movement.signedValue)
                continue
            }
            val parts = allocations[movement.payment.id].orEmpty().groupBy { it.destination.reference }
            for ((key, members) in groups) {
                if (refund != null) {
                    add(key, LedgerValue.unknown(refund.id, UnknownReason.ALLOCATION))
                    continue
                }
                val known = members.flatMap { parts[it].orEmpty() }.map { it.amount }.totalValue()
                val missing = members.any { it !in parts }
                add(key, if (missing) known.withUnknown(movement.id, UnknownReason.ALLOCATION) else known)
            }
        }
        return totals.mapValues { ledger.exchange.displayValue(it.value) }
    }

    val costs = ledger.costs.filter { includedEntitlement(it.entitlement) }

    fun entries(interval: DayRange): List<LedgerCostEntry> = ledger.entries.filter { it.date in interval && included(it.subscription) }

    fun unallocated(interval: DayRange, movements: List<ReportCashMovement>): LedgerValue {
        val direct = entries(interval).filter { it.kind == AllocationTargetKind.UNALLOCATED && it.fact !in ledger.cash && it.fact !in unassignedAllocationFacts }
            .map { it.value }.totalValue()
        return direct + movements.filter { it.refund == null }.map { it.unallocated }.totalValue()
    }
}
