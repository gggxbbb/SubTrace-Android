package icu.gxb.subtrace.domain

internal fun LedgerState.saveSubscription(
    subscription: Subscription,
    previous: Subscription?,
    firstPayment: Payment?,
): LedgerState {
    require(firstPayment == null || (previous == null && firstPayment.subscriptionId == subscription.id)) {
        "首笔付款只能随所属订阅一起创建"
    }
    val nextPayments = firstPayment?.let { payments + (it.id to it) } ?: payments
    val current = subscriptions[subscription.id]
    if (current == subscription && (firstPayment == null || payments[firstPayment.id] == firstPayment)) return this
    require(current == previous) { "订阅已更新，请重新打开" }
    require(firstPayment == null || firstPayment.id !in payments) { "首笔付款标识已使用" }
    return copy(subscriptions = subscriptions + (subscription.id to subscription), payments = nextPayments)
}

internal fun LedgerState.isBundleAllocation(payment: Payment): Boolean =
    payment.bundleId != null || bundleReceipts.values.any { payment.id in it.memberIds }

internal fun LedgerState.savePayment(payment: Payment, previous: Payment?): LedgerState {
    require(payment.subscriptionId in subscriptions) { "找不到这笔订阅" }
    val current = payments[payment.id]
    if (current == payment) return this
    require(current == previous) { "付费记录已更新，请重新打开" }
    if (previous != null && isBundleAllocation(previous)) {
        require(payment == previous.copy(refund = payment.refund, note = payment.note)) {
            "请在联合会员中修改该分摊记录"
        }
    }
    return copy(payments = payments + (payment.id to payment))
}
