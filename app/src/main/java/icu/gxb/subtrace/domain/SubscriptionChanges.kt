package icu.gxb.subtrace.domain

import java.util.UUID

/** 旧账本只在订阅上保存分类名称。相同历史版本每次打开时应得到相同标识。 */
internal fun LedgerState.withCategoryIdentities(): LedgerState {
    val byName = categories.values.associateBy(SubscriptionCategory::name).toMutableMap()
    require(byName.size == categories.size) { "分类名称重复" }
    categories.forEach { (id, category) ->
        require(id.isNotBlank() && id == category.id && category.name.isNotBlank()) { "分类记录无效" }
    }
    val catalog = categories.toMutableMap()
    val members = subscriptions.mapValues { (_, sub) ->
        if (sub.categoryId != null) {
            val category = requireNotNull(catalog[sub.categoryId]) { "订阅指向的分类不存在" }
            require(sub.category == category.name) { "订阅分类名称与分类记录不一致" }
            sub
        } else if (sub.category.isNotBlank()) {
            val category = byName.getOrPut(sub.category) {
                val id = UUID.nameUUIDFromBytes("subtrace:legacy-category:${sub.category}".toByteArray(Charsets.UTF_8)).toString()
                require(id !in catalog) { "原分类标识已被使用" }
                SubscriptionCategory(id, sub.category).also { catalog[id] = it }
            }
            sub.copy(categoryId = category.id)
        } else sub
    }
    return if (catalog == categories && members == subscriptions) this else copy(subscriptions = members, categories = catalog)
}

internal fun LedgerState.createCategory(category: SubscriptionCategory): LedgerState {
    require(category.id.isNotBlank() && category.id !in categories) { "分类标识已使用" }
    require(category.name.isNotBlank() && category.name == category.name.trim()) { "请输入分类名称" }
    require(categories.values.none { it.name == category.name }) { "已有同名分类" }
    return copy(categories = categories + (category.id to category))
}

internal fun LedgerState.applyFormCategories(original: LedgerState, choices: Collection<SubscriptionCategory>): LedgerState {
    var result = this
    for (category in choices) {
        if (result.categories[category.id] == category) continue
        require(category.id !in original.categories) { "所选分类已变更，请重新选择" }
        result = result.createCategory(category)
    }
    return result
}

internal fun LedgerState.moveCategoryMembers(
    source: SubscriptionCategory?, destination: SubscriptionCategory?, members: Set<String>,
): LedgerState {
    require(source != destination && members.isNotEmpty()) { "请选择要移动的订阅和目标分类" }
    require(source == null || categories[source.id] == source) { "原分类已变更，请重新选择" }
    require(destination == null || categories[destination.id] == destination) { "目标分类已变更，请重新选择" }
    val moved = members.associateWith { id ->
        val sub = requireNotNull(subscriptions[id]) { "所选订阅已移除" }
        require(sub.categoryId == source?.id) { "所选订阅的分类已变更，请重新选择" }
        sub.copy(categoryId = destination?.id, category = destination?.name.orEmpty())
    }
    return copy(subscriptions = subscriptions + moved)
}

internal fun LedgerState.renameCategory(source: SubscriptionCategory, name: String): LedgerState {
    require(categories[source.id] == source) { "分类已变更，请重新选择" }
    val renamed = source.copy(name = name)
    val result = copy(categories = categories - source.id).createCategory(renamed)
    return result.copy(subscriptions = subscriptions.mapValues { (_, sub) ->
        if (sub.categoryId == source.id) sub.copy(category = name) else sub
    })
}

internal fun LedgerState.removeCategory(
    source: SubscriptionCategory, destination: SubscriptionCategory?, expectedMembers: Set<String>,
): LedgerState {
    require(categories[source.id] == source && source != destination) { "分类已变更，请重新选择" }
    require(destination == null || categories[destination.id] == destination) { "目标分类已变更，请重新选择" }
    val members = subscriptions.filterValues { it.categoryId == source.id }.keys
    require(members == expectedMembers) { "分类下的订阅已变更，请重新确认" }
    val moved = if (members.isEmpty()) this else moveCategoryMembers(source, destination, members)
    return moved.copy(categories = categories - source.id)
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
    val fieldError = templateValueErrors(subscription, previous).values.firstOrNull()
    require(fieldError == null) { requireNotNull(fieldError) }
    require(firstPayment == null || firstPayment.id !in payments) { "首笔付款标识已使用" }
    val changes = Billing.priceAllocationChanges(this, subscription)
    require(changes == confirmedAllocations) { "联合会员分摊已变化，请重新保存并确认" }
    val templates = if (subscription.templateId == domainFieldTemplate.id && domainFieldTemplate.id !in fieldTemplates) {
        fieldTemplates + (domainFieldTemplate.id to domainFieldTemplate)
    } else fieldTemplates
    val next = copy(subscriptions = subscriptions + (subscription.id to subscription), payments = nextPayments, fieldTemplates = templates)
    next.validateFieldTemplates()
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
            refundDay = payment.refundDay, endDay = if (previous.lifetime) payment.endDay else previous.endDay,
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
