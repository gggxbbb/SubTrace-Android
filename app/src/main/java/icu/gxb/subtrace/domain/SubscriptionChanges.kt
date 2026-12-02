package icu.gxb.subtrace.domain

internal fun Collection<Subscription>.subscriptionCategories(): Map<String, List<Subscription>> =
    filter { it.category.isNotBlank() }.groupBy(Subscription::category).toSortedMap()

internal fun LedgerState.changeSubscriptionCategory(
    source: String,
    target: String,
    members: Set<String>,
    merging: Boolean,
): LedgerState {
    require(source.isNotBlank() && source != target) { "请选择要修改的分类" }
    val current = subscriptions.filterValues { it.category == source }
    require(members.isNotEmpty() && current.keys == members) { "分类下的订阅已变更，请重新确认" }
    if (merging) {
        require(target.isNotBlank() && subscriptions.values.any { it.category == target }) { "目标分类已变更，请重新选择" }
    } else if (target.isNotEmpty()) {
        require(target.isNotBlank() && subscriptions.values.none { it.category == target }) { "已有同名分类，请使用合并" }
    }
    return copy(subscriptions = subscriptions + current.mapValues { (_, subscription) -> subscription.copy(category = target) })
}

internal fun LedgerState.saveSubscription(
    subscription: Subscription,
    previous: Subscription?,
    firstPayment: Payment?,
    confirmedAllocations: List<BundleShareChange> = emptyList(),
): LedgerState {
    require(firstPayment == null || (previous == null && firstPayment.subscriptionId == subscription.id)) {
        "首笔付款只能随所属订阅一起创建"
    }
    val nextPayments = firstPayment?.let { payments + (it.id to it) } ?: payments
    val current = subscriptions[subscription.id]
    if (current == subscription && (firstPayment == null || payments[firstPayment.id] == firstPayment)) return this
    require(current == previous) { "订阅已更新，请重新打开" }
    require(firstPayment == null || firstPayment.id !in payments) { "首笔付款标识已使用" }
    val changes = Billing.priceAllocationChanges(this, subscription)
    require(changes == confirmedAllocations) { "联合会员分摊已变化，请重新保存并确认" }
    val next = copy(subscriptions = subscriptions + (subscription.id to subscription), payments = nextPayments)
    if (changes.isEmpty()) return next
    val updatedPayments = nextPayments.toMutableMap()
    val receipts = bundleReceipts.toMutableMap()
    for (change in changes) {
        updatedPayments[change.paymentId]?.let { updatedPayments[change.paymentId] = it.copy(confirmedRefundExcess = change.refundExcess) }
        val receipt = receipts[change.bundleId] ?: continue
        val member = receipt.members.getValue(change.paymentId).copy(confirmedRefundExcess = change.refundExcess)
        receipts[change.bundleId] = receipt.copy(members = receipt.members + (change.paymentId to member))
    }
    return next.copy(payments = updatedPayments, bundleReceipts = receipts)
}

internal fun LedgerState.isBundleAllocation(payment: Payment): Boolean =
    payment.bundleId != null || bundleReceipts.values.any { payment.id in it.memberIds }

internal fun LedgerState.savePayment(
    payment: Payment,
    previous: Payment?,
    planNameEdited: Boolean = previous != null && previous.planName != payment.planName,
): LedgerState {
    val subscription = requireNotNull(subscriptions[payment.subscriptionId]) { "找不到这笔订阅" }
    val current = payments[payment.id]
    val successor = if (planNameEdited) payments.values.singleOrNull {
        it.subscriptionId == subscription.id && it.upgrade?.sourcePaymentId == payment.id
    } else null
    val correctedName = payment.planName ?: subscription.name
    val successorChange = successor?.upgrade?.takeIf { it.previousPlan != correctedName }
    if (current == payment && successorChange == null) return this
    require(current == previous) { "付费记录已更新，请重新打开" }
    if (previous != null && isBundleAllocation(previous)) {
        require(payment == previous.copy(refund = payment.refund, note = payment.note, planName = payment.planName,
            confirmedRefundExcess = payment.confirmedRefundExcess)) {
            "请在联合会员中修改该分摊记录"
        }
    }
    val updated = payments.toMutableMap()
    updated[payment.id] = payment
    if (successor != null && successorChange != null) {
        updated[successor.id] = successor.copy(upgrade = successorChange.copy(previousPlan = correctedName))
    }
    val next = copy(payments = updated)
    if (next.payments.values.any { it.subscriptionId == payment.subscriptionId && it.upgrade != null }) {
        PlanPeriods(subscriptions.getValue(payment.subscriptionId), next.payments.values).validateUpgrades()
    }
    return next
}
