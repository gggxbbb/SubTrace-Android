package icu.gxb.subtrace.data.eventlog

/** 按相关现金、权益及余额归属验证彼此独立的已知资金组成。 */
internal fun validateKnownFundingComponents(
    facts: List<EffectiveFact>, cash: Collection<LedgerCash>, refunds: Collection<LedgerRefund>, allocations: List<LedgerAllocation>,
    costs: List<EntitlementCost>, expenses: List<LedgerCostEntry>, balances: Collection<LedgerMerchantBalance>, declared: Map<LedgerId, LedgerValue>,
) {
    val parents = mutableMapOf<LedgerId, LedgerId>()
    fun root(id: LedgerId): LedgerId {
        var result = id
        while (parents[result] != null) result = parents.getValue(result)
        var cursor = id
        while (parents[cursor] != null && parents[cursor] != result) {
            val next = parents.getValue(cursor)
            parents[cursor] = result
            cursor = next
        }
        return result
    }
    fun join(first: LedgerId, second: LedgerId?) {
        if (second == null) return
        val left = root(first)
        val right = root(second)
        if (left != right) parents[right] = left
    }
    for (allocation in allocations) {
        join(allocation.fact, allocation.cash)
        join(allocation.fact, allocation.destination.reference)
    }
    for (cost in costs) join(cost.source, cost.entitlement)
    for (expense in expenses) join(expense.fact, expense.entitlement)
    for (refund in refunds) { join(refund.id, refund.payment); join(refund.id, refund.entitlement) }
    for (fact in facts) when (val event = fact.payload) {
        is LedgerEventPayload.EntitlementChange -> {
            join(fact.id, event.target)
            event.sources.forEach { join(fact.id, it) }
        }
        is LedgerEventPayload.AllocationTransfer -> { join(fact.id, event.entitlement); join(fact.id, event.destination.reference) }
        is MerchantCredit -> join(fact.id, event.reference)
        is MerchantSpend -> { join(fact.id, event.credit); join(fact.id, event.entitlement) }
        is MerchantWithdraw -> join(fact.id, event.credit)
        is MerchantExpire -> join(fact.id, event.credit)
        else -> Unit
    }
    val funding = mutableMapOf<LedgerId, LedgerValue>()
    val uses = mutableMapOf<LedgerId, LedgerValue>()
    fun MutableMap<LedgerId, LedgerValue>.add(id: LedgerId, value: LedgerValue) {
        val key = root(id)
        this[key] = getOrDefault(key, LedgerValue.ZERO) + value
    }
    declared.forEach { (id, value) -> funding.add(id, value) }
    cash.forEach { funding.add(it.id, it.value) }
    refunds.filter { it.purpose != RefundPurpose.MERCHANT_BALANCE }.forEach { funding.add(it.id, LedgerValue.ZERO - it.value) }
    costs.forEach { uses.add(it.entitlement, it.between(Long.MIN_VALUE, Long.MAX_VALUE)) }
    expenses.forEach { uses.add(it.fact, it.value) }
    balances.forEach { uses.add(it.id, it.balance) }
    for (key in funding.keys + uses.keys) {
        val received = funding.getOrDefault(key, LedgerValue.ZERO)
        val allocated = uses.getOrDefault(key, LedgerValue.ZERO)
        require(!received.complete || !allocated.complete || received.known.compareTo(allocated.known) == 0) { "已知资金来源与对价分配不守恒" }
    }
}
