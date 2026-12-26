package icu.gxb.subtrace.domain

import java.math.BigDecimal
import java.math.RoundingMode
import java.math.MathContext
import java.time.DateTimeException
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

data class BundlePart(
    val subscription: Subscription,
    val startDay: Long,
    val endDay: Long?,
    val weight: Money? = Billing.standardBundleWeight(subscription, startDay, endDay),
    val fixed: Money? = null,
    val lifetime: Boolean = false,
)

data class BundleAllocation(val amounts: List<Money?>, val unallocated: BigDecimal)

private data class SplitRule(val subscriptionId: String, val weight: String?, val fixed: String?)

internal data class CostSegment(
    val startDay: Long,
    val endDay: Long,
    private val originalNet: BigDecimal,
    val paymentId: String,
    val planName: String?,
    val upgradeLoss: Boolean = false,
    private val originalEndDay: Long = endDay,
) {
    val daily: BigDecimal get() = originalNet.divide((originalEndDay - startDay).toBigDecimal(), MathContext.DECIMAL128)
    val net: BigDecimal get() = amountBetween(startDay, endDay)

    fun amountBetween(from: Long, to: Long): BigDecimal {
        val first = maxOf(from, startDay)
        val last = minOf(to, endDay)
        if (first >= last) return BigDecimal.ZERO
        return accumulated(last) - accumulated(first)
    }

    private fun accumulated(day: Long): BigDecimal = when (day) {
        startDay -> BigDecimal.ZERO
        originalEndDay -> originalNet
        else -> originalNet.multiply((day - startDay).toBigDecimal())
            .divide((originalEndDay - startDay).toBigDecimal(), MathContext.DECIMAL128)
    }
}

object Billing {
    const val BASE_CURRENCY = "CNY"

    private val currencyCode = Regex("[A-Z]{3}")
    private val paymentOrder = compareBy(Payment::startDay, Payment::endDay, Payment::id)

    fun advance(anchorDay: Long, unit: CycleUnit, count: Int, steps: Long = 1, monthEnd: Boolean = false): Long {
        require(count > 0) { "计费周期必须大于零" }
        val anchor = LocalDate.ofEpochDay(anchorDay)
        val units = Math.multiplyExact(steps, count.toLong())
        return try {
            val shifted = when (unit) {
                CycleUnit.DAY, CycleUnit.FIXED_DAYS -> anchor.plusDays(units)
                CycleUnit.WEEK -> anchor.plusWeeks(units)
                CycleUnit.MONTH -> anchor.plusMonths(units)
                CycleUnit.YEAR -> anchor.plusYears(units)
            }
            (if (monthEnd && unit in setOf(CycleUnit.MONTH, CycleUnit.YEAR)) shifted.withDayOfMonth(shifted.lengthOfMonth()) else shifted).toEpochDay()
        } catch (error: DateTimeException) {
            throw IllegalArgumentException("计费周期超出可保存的日期范围", error)
        }
    }

    internal fun standardBundleWeight(subscription: Subscription, start: Long, end: Long?): Money? {
        val price = subscription.standardPrice ?: return null
        if (end == null || end <= start) return null
        val amount = price.base.toBigDecimal()
        val unit = subscription.cycleUnit
        val count = subscription.cycleCount
        require(count > 0) { "计费周期必须大于零" }
        val weight = when (unit) {
            CycleUnit.DAY, CycleUnit.FIXED_DAYS, CycleUnit.WEEK -> {
                val days = count.toLong() * if (unit == CycleUnit.WEEK) 7 else 1
                amount.multiply((end - start).toBigDecimal()).divide(days.toBigDecimal(), 18, java.math.RoundingMode.HALF_UP)
            }
            CycleUnit.MONTH, CycleUnit.YEAR -> {
                val anchor = subscription.startDay
                val origin = LocalDate.ofEpochDay(anchor)
                val monthEnd = origin.dayOfMonth == origin.lengthOfMonth()
                val months = ChronoUnit.MONTHS.between(LocalDate.ofEpochDay(anchor).withDayOfMonth(1), LocalDate.ofEpochDay(start).withDayOfMonth(1))
                val interval = count.toLong() * if (unit == CycleUnit.YEAR) 12 else 1
                var cycle = Math.floorDiv(months, interval)
                if (advance(anchor, unit, count, cycle, monthEnd) > start) cycle--
                var cursor = advance(anchor, unit, count, cycle, monthEnd)
                var accumulated = BigDecimal.ZERO
                while (cursor < end) {
                    val next = advance(anchor, unit, count, ++cycle, monthEnd)
                    val covered = minOf(end, next) - maxOf(start, cursor)
                    if (covered > 0) accumulated = accumulated.add(amount.multiply(covered.toBigDecimal())
                        .divide((next - cursor).toBigDecimal(), 18, java.math.RoundingMode.HALF_UP))
                    cursor = next
                }
                accumulated
            }
        }
        return Money(weight.stripTrailingZeros().toPlainString(), BASE_CURRENCY)
    }

    fun expiry(subscription: Subscription, payments: Collection<Payment>, today: Long = Long.MAX_VALUE): Long? {
        val periods = PlanPeriods(subscription, payments)
        if (periods.latestLifetime(today) != null) return null
        return periods.finiteExpiry(periods.nextLifetime(today)?.startDay)
    }

    fun effectiveEnd(subscription: Subscription, payment: Payment, payments: Collection<Payment>): Long? =
        PlanPeriods(subscription, payments).end(payment)

    fun planName(subscription: Subscription, payment: Payment, payments: Collection<Payment>): String =
        PlanPeriods(subscription, payments).name(payment)

    fun currentPlan(subscription: Subscription, payments: Collection<Payment>, day: Long): String =
        currentPlanDetails(subscription, payments, day).name

    internal fun currentPlanDetails(subscription: Subscription, payments: Collection<Payment>, day: Long): CurrentPlan =
        PlanPeriods(subscription, payments).currentPlan(day)

    internal fun renewalAmount(subscription: Subscription, payments: Collection<Payment>, day: Long, planName: String): Money? =
        PlanPeriods(subscription, payments).renewalAmount(day, planName)

    fun upgradeSources(subscription: Subscription, payments: Collection<Payment>, day: Long,
                       editingId: String? = null): List<UpgradeSource> =
        PlanPeriods(subscription, payments).sources(day, editingId)

    fun upgradeBreakdown(subscription: Subscription, payments: Collection<Payment>, paymentId: String): UpgradeBreakdown? =
        PlanPeriods(subscription, payments).costs().upgrades[paymentId]

    fun renewalEnd(subscription: Subscription, payments: Collection<Payment>, startDay: Long,
                   planName: String? = null, term: ServiceTerm? = null, upgrade: Boolean = false,
                   sourcePaymentId: String? = null): Long? =
        PlanPeriods(subscription, payments).renewalEnd(startDay, planName, term, upgrade, sourcePaymentId)

    fun nextPaymentStart(subscription: Subscription, payments: Collection<Payment>): Long =
        expiry(subscription, payments) ?: subscription.startDay

    fun suggestedEnd(subscription: Subscription, startDay: Long): Long? {
        if (subscription.mode != TrackingMode.CYCLE) return null
        return suggestedEnd(subscription.startDay, subscription.cycleUnit, subscription.cycleCount, startDay)
    }

    fun suggestedEnd(cycleStartDay: Long, unit: CycleUnit, count: Int, startDay: Long): Long {
        val anchor = LocalDate.ofEpochDay(cycleStartDay)
        val monthEnd = anchor.dayOfMonth == anchor.lengthOfMonth()
        val directEnd = advance(startDay, unit, count, monthEnd = monthEnd && startDay == cycleStartDay)
        if (startDay <= cycleStartDay || (unit != CycleUnit.MONTH && unit != CycleUnit.YEAR)) return directEnd
        val firstMonth = LocalDate.ofEpochDay(cycleStartDay).withDayOfMonth(1)
        val enteredMonth = LocalDate.ofEpochDay(startDay).withDayOfMonth(1)
        val elapsedMonths = ChronoUnit.MONTHS.between(firstMonth, enteredMonth)
        val cycleMonths = count.toLong() * if (unit == CycleUnit.YEAR) 12 else 1
        if (elapsedMonths % cycleMonths != 0L) return directEnd
        val completed = elapsedMonths / cycleMonths
        if (advance(cycleStartDay, unit, count, completed, monthEnd) != startDay) return directEnd
        return advance(cycleStartDay, unit, count, completed + 1, monthEnd)
    }

    fun rechain(state: LedgerState, subscriptionId: String, paymentId: String): LedgerState {
        require(subscriptionId in state.subscriptions) { "找不到这笔订阅" }
        val ordered = state.payments.values.filter { it.subscriptionId == subscriptionId }.sortedWith(paymentOrder)
        val startingIndex = ordered.indexOfFirst { it.id == paymentId }
        require(startingIndex >= 0) { "付费记录不存在" }
        val chain = ordered.drop(startingIndex)
        require(chain.none(Payment::lifetime)) { "终身权益的开始和结束日期需要单独核对" }
        var endDay = requireNotNull(chain.first().endDay)
        val updated = state.payments.toMutableMap()
        for (payment in chain.drop(1)) {
            val shiftedEnd = endDay + (requireNotNull(payment.endDay) - payment.startDay)
            require(!payment.onlyExpiry || payment.startDay == endDay) { "仅记录到期日的权益没有可顺延的购买期限" }
            require(payment.startDay == endDay || (payment.upgrade == null &&
                ordered.none { it.upgrade?.let { change -> change.sourcePaymentId == payment.id || payment.id in change.additionalSources } == true })) { "请在套餐变更中调整关联的服务日期" }
            updated[payment.id] = payment.copy(startDay = endDay, endDay = shiftedEnd)
            endDay = shiftedEnd
        }
        return state.copy(payments = updated)
    }

    fun allocateBundle(totalMoney: Money, items: List<BundlePart>, rule: AllocationRule = AllocationRule.COMPLETE_PRICES): BundleAllocation =
        allocateFromRules(totalMoney, rule, items.map {
            SplitRule(it.subscription.id, it.weight?.base, it.fixed?.base)
        })

    private fun allocateFromRules(totalMoney: Money, rule: AllocationRule, items: List<SplitRule>): BundleAllocation {
        val ids = items.map(SplitRule::subscriptionId)
        require(ids.distinct().size == ids.size) { "同一联合会员中的子订阅必须各不相同" }
        val fixed = items.map { it.fixed?.let { value -> nonNegative(value.trim(), "手填分摊金额") } }
        val weights = items.map { it.weight?.let { value -> nonNegative(value.trim(), "标准价") } }
        val total = totalMoney.base.toBigDecimal()
        val remaining = total - fixed.filterNotNull().sumOf { it }
        require(remaining.signum() >= 0) { "手填分摊金额不能超过联合会员总金额" }
        val baseScale = maxOf(2, total.scale(), fixed.filterNotNull().maxOfOrNull(BigDecimal::scale) ?: 0)
        val automaticWeights = weights.mapIndexed { index, weight ->
            when {
                fixed[index] != null -> BigDecimal.ZERO
                rule == AllocationRule.EQUAL -> BigDecimal.ONE
                else -> weight ?: BigDecimal.ZERO
            }
        }
        val awaitingPrices = rule == AllocationRule.COMPLETE_PRICES && items.indices.any { fixed[it] == null && weights[it] == null }
        val ready = !awaitingPrices && automaticWeights.any { it.signum() > 0 }
        val pending = if (ready) BigDecimal.ZERO else remaining
        val automatic = allocate(remaining - pending, automaticWeights, baseScale, ids)
        val allocations = fixed.mapIndexed { index, amount -> amount ?: automatic[index] }
        val originalTotal = totalMoney.amount.toBigDecimal()
        val originalWeights = when {
            total.signum() > 0 -> allocations + pending
            ready -> automaticWeights + BigDecimal.ZERO
            else -> items.map { BigDecimal.ZERO } + BigDecimal.ONE
        }
        val original = if (rule == AllocationRule.KNOWN_PRICES && totalMoney.currency == BASE_CURRENCY && originalTotal.compareTo(total) == 0) {
            allocations
        } else {
            val scale = maxOf(currencyFractionDigits(totalMoney.currency), originalTotal.scale())
            allocate(originalTotal, originalWeights, scale, ids + "")
        }
        val amounts = items.indices.map { index ->
            if (fixed[index] == null && rule != AllocationRule.EQUAL &&
                (weights[index] == null || (awaitingPrices && weights[index]?.signum() != 0))) null
            else totalMoney.allocatedPortion(original[index], allocations[index])
        }
        return BundleAllocation(amounts, pending)
    }

    fun saveBundle(state: LedgerState, bundle: Bundle, items: List<BundlePart>,
                   confirmedRefundExcesses: Map<String, String> = emptyMap()): LedgerState {
        validateBundle(bundle)
        require(items.isNotEmpty()) { "请添加子订阅" }
        require(bundle.id !in state.bundleReceipts) { "请从修改历史找回联合会员" }
        val existingPayments = state.payments.values.filter { it.bundleId == bundle.id }.associateBy(Payment::subscriptionId)
        val retainedMembers = items.mapTo(mutableSetOf()) { it.subscription.id }
        require(existingPayments.none { (id, payment) -> id !in retainedMembers && payment.refund?.amount?.toBigDecimal()?.signum() == 1 }) {
            "请先核对并移除子订阅的退款，再移除这项权益"
        }
        val subscriptions = state.subscriptions.toMutableMap()
        val members = items.map { item ->
            item.copy(subscription = subscriptions.getOrPut(item.subscription.id) { item.subscription })
        }
        val allocation = allocateBundle(bundle.total, members, bundle.allocationRule)
        val payments = state.payments.filterValues { it.bundleId != bundle.id }.toMutableMap()
        for ((index, item) in members.withIndex()) {
            val subscription = item.subscription
            val previous = existingPayments[subscription.id]
            val amount = allocation.amounts[index]
            val confirmed = if (amount == previous?.amount) previous?.confirmedRefundExcess else confirmedRefundExcesses[subscription.id]
            if (amount != previous?.amount) requireRefundPrincipal(amount, previous?.refund, confirmed)
            val id = previous?.id ?: UUID.nameUUIDFromBytes("bundle:${bundle.id.length}:${bundle.id}:${subscription.id}".toByteArray(Charsets.UTF_8)).toString()
            require(id !in payments) { "联合会员与已有付费记录标识冲突" }
            payments[id] = Payment(
                id = id,
                subscriptionId = subscription.id,
                paidDay = bundle.paidDay,
                startDay = item.startDay,
                endDay = item.endDay,
                amount = amount,
                refund = previous?.refund,
                refundDay = previous?.refundDay,
                lifetime = item.lifetime,
                confirmedRefundExcess = confirmed,
                source = PaymentSource.BUNDLE,
                bundleId = bundle.id,
                note = previous?.note.orEmpty(),
                planName = previous?.planName,
                bundleWeight = item.weight,
                bundleFixed = item.fixed,
            )
        }
        return state.copy(
            subscriptions = subscriptions,
            payments = payments,
            bundles = state.bundles + (bundle.id to bundle),
        ).also(::validate)
    }

    fun removeBundle(state: LedgerState, id: String): LedgerState {
        val bundle = state.bundles[id] ?: return state
        val relationship = bundle.relationshipId ?: bundle.id
        val purchases = state.bundles.values.filter { (it.relationshipId ?: it.id) == relationship }
        val purchaseIds = purchases.mapTo(mutableSetOf(), Bundle::id)
        val members = state.payments.values.filter { it.bundleId in purchaseIds }.groupBy(Payment::bundleId)
        val receipts = purchases.associate { purchase -> purchase.id to BundleReceipt(purchase,
            members[purchase.id].orEmpty().associate { it.id to factOf(it) }) }
        return deriveBundleShares(state.copy(
            bundles = state.bundles - purchaseIds,
            bundleReceipts = state.bundleReceipts + receipts,
            payments = state.payments.mapValues { (_, payment) ->
                if (payment.bundleId in purchaseIds) {
                    payment.copy(bundleId = null, bundleFixed = null, bundleWeight = null)
                } else {
                    payment
                }
            },
        ))
    }

    fun unallocated(bundle: Bundle, payments: Collection<Payment>): BigDecimal =
        bundle.total.base.toBigDecimal() - payments.filter { it.bundleId == bundle.id }
            .sumOf { it.amount?.base?.toBigDecimal() ?: BigDecimal.ZERO }

    private fun factOf(p: Payment) = BundleMemberFact(p.subscriptionId, p.startDay, p.endDay,
        p.bundleWeight, p.bundleFixed, p.refund, p.note, p.confirmedRefundExcess, p.lifetime, p.refundDay)

    private fun receiptAllocation(receipt: BundleReceipt): BundleAllocation = allocateFromRules(receipt.bundle.total, receipt.bundle.allocationRule,
        receipt.members.values.map { member ->
            SplitRule(member.subscriptionId, member.weight?.base, member.fixed?.base)
        })

    fun deriveBundleShares(state: LedgerState): LedgerState {
        val payments = state.payments.toMutableMap()
        val groups = state.payments.values.filter { it.bundleId != null }.groupBy { requireNotNull(it.bundleId) }
        for ((id, rows) in groups) {
            val purchase = requireNotNull(state.bundles[id]) { "找不到分摊对应的联合会员" }
            val rules = rows.map { p ->
                SplitRule(p.subscriptionId, p.bundleWeight?.base,
                    p.bundleFixed?.base)
            }
            val allocation = allocateFromRules(purchase.total, purchase.allocationRule, rules)
            rows.forEachIndexed { index, row ->
                payments[row.id] = row.copy(amount = allocation.amounts[index])
            }
        }
        for (receipt in state.bundleReceipts.values) {
            val allocation = receiptAllocation(receipt)
            receipt.memberIds.forEachIndexed { index, id ->
                val row = payments[id]
                if (row != null) payments[id] = row.copy(amount = allocation.amounts[index])
            }
        }
        return state.copy(payments = payments)
    }

    fun validate(state: LedgerState) {
        state.validateFieldTemplates()
        validatePlanning(state.serviceTemplates, state.budgets, state.categories.keys)
        for ((id, subscription) in state.subscriptions) {
            require(id == subscription.id && id.isNotBlank()) { "订阅标识无效" }
            require(subscription.name.isNotBlank()) { "请填写订阅名称" }
            require(subscription.cycleCount > 0) { "计费周期必须大于零" }
            require(subscription.remindDays.all { it >= 0 } && subscription.remindDays.distinct() == subscription.remindDays) {
                "提醒天数必须是不同的非负整数"
            }
            validDay(subscription.startDay)
            require((subscription.mode == TrackingMode.DATE_ONLY) == (subscription.expiryDay != null)) {
                "仅记录到期日的订阅需要填写到期日"
            }
            subscription.expiryDay?.let(::validDay)
            if (subscription.mode == TrackingMode.CYCLE) {
                advance(subscription.startDay, subscription.cycleUnit, subscription.cycleCount)
            }
            subscription.standardPrice?.let(::validateMoney)
        }
        for ((id, bundle) in state.bundles) {
            require(id == bundle.id) { "联合会员标识无效" }
            validateBundle(bundle)
        }
        val bundledPayments = mutableMapOf<String, MutableList<Payment>>()
        for ((id, payment) in state.payments) {
            require(id == payment.id && id.isNotBlank()) { "付费记录标识无效" }
            require(payment.subscriptionId in state.subscriptions) { "付费记录所属的订阅不存在" }
            payment.paidDay?.let(::validDay)
            (payment.cashIssue as? CashIssue.Pending)?.reminderDay?.let(::validDay)
            require(payment.paidDay != null || payment.amount == null) { "请填写付款日期" }
            require(!payment.lifetime || (!payment.onlyExpiry && payment.term == null)) { "终身权益采用独立服务期限" }
            if (payment.onlyExpiry) {
                validDay(payment.startDay)
                validDay(requireNotNull(payment.endDay) { "请填写到期日" })
                require(payment.amount == null && payment.upgrade == null && payment.term == null) { "记录实付或升级时请确认服务区间" }
            } else validServicePeriod(payment.startDay, payment.endDay, payment.lifetime)
            require(payment.planName == null || payment.planName.isNotBlank()) { "请填写套餐名称" }
            require(payment.term == null || payment.term.count > 0) { "购买期限必须大于零" }
            payment.upgrade?.merchantCredit?.let(::validateMoney)
            payment.upgrade?.sourceTransfers?.values?.forEach(::validateMoney)
            payment.amount?.let(::validateMoney)
            validateRefund(payment.refund, payment.amount != null)
            validateRefundDay(payment.lifetime, payment.paidDay, payment.refundDay, payment.refund)
            if (payment.bundleId != null) {
                val bundle = state.bundles[payment.bundleId]
                require(bundle != null && payment.source == PaymentSource.BUNDLE) {
                    "联合会员的付费记录无效"
                }
                require(payment.amount == null || payment.amount.currency == bundle.total.currency) { "子订阅与联合会员的币种必须一致" }
                require(payment.paidDay == bundle.paidDay) { "分摊记录与联合会员的付款日期不一致" }
                payment.bundleWeight?.let(::validateMoney)
                payment.bundleFixed?.let(::validateMoney)
                bundledPayments.getOrPut(bundle.id) { mutableListOf() }.add(payment)
            } else {
                require(payment.bundleWeight == null && payment.bundleFixed == null) { "分摊依据缺少对应的联合会员" }
            }
        }
        for ((id, bundle) in state.bundles) {
            val payments = bundledPayments[id].orEmpty()
            require(payments.isNotEmpty() && payments.map(Payment::subscriptionId).toSet().size == payments.size) {
                "联合会员必须包含各不相同的子订阅"
            }
            require(bundle.endDay != null || payments.all(Payment::lifetime)) { "含定期权益的联合会员需要到期日" }
            val sumOriginal = payments.sumOf { it.amount?.amount?.toBigDecimal() ?: BigDecimal.ZERO }
            require(unallocated(bundle, payments).signum() >= 0 && sumOriginal <= bundle.total.amount.toBigDecimal()) {
                "子订阅分摊之和不能超过联合会员总金额"
            }
        }
        val detachedIds = mutableSetOf<String>()
        for ((id, receipt) in state.bundleReceipts) {
            validateBundle(receipt.bundle)
            require(id == receipt.bundle.id && id !in state.bundles) { "联合会员付款凭证重复" }
            require(receipt.members.isNotEmpty()) { "联合会员付款凭证不完整" }
            val allocation = receiptAllocation(receipt)
            receipt.members.entries.forEachIndexed { index, (paymentId, member) ->
                member.weight?.let(::validateMoney)
                member.fixed?.let(::validateMoney)
                validateRefund(member.refund, allocation.amounts[index] != null)
                validServicePeriod(member.startDay, member.endDay, member.lifetime)
                validateRefundDay(member.lifetime, receipt.bundle.paidDay, member.refundDay, member.refund)
                require(member.subscriptionId.isNotBlank()) { "子订阅标识无效" }
                val row = state.payments[paymentId]
                require(paymentId.isNotBlank() && detachedIds.add(paymentId)) { "联合会员付款凭证关联冲突" }
                if (row != null) {
                    require(row.bundleId == null && row.source == PaymentSource.BUNDLE && member.subscriptionId == row.subscriptionId) {
                        "联合会员付款凭证关联冲突"
                    }
                    require(row.paidDay == receipt.bundle.paidDay && row.startDay == member.startDay && row.endDay == member.endDay &&
                        row.refund == member.refund && row.note == member.note &&
                        row.lifetime == member.lifetime && row.refundDay == member.refundDay &&
                        row.confirmedRefundExcess == member.confirmedRefundExcess) { "子订阅记录与购买凭证不一致" }
                }
            }
        }
        require(state.payments.values.none { it.source == PaymentSource.BUNDLE && it.bundleId == null && it.id !in detachedIds }) {
            "分摊记录缺少购买凭证"
        }
        state.payments.values.filter { it.upgrade != null }.map(Payment::subscriptionId).toSet().forEach { id ->
            PlanPeriods(state.subscriptions.getValue(id), state.payments.values).validateUpgrades()
        }
        state.fx.validate()
        for ((code, rate) in state.rates) {
            require(rate.currency == code && currencyCode.matches(code) && code != state.fx.baseCurrency) { "汇率币种无效" }
            positive(rate.toBase, "汇率")
        }
    }

    fun costOn(subscription: Subscription, payments: Collection<Payment>, day: Long): BigDecimal {
        return costSegments(subscription, payments, day, day + 1).sumOf { it.amountBetween(day, day + 1) }
    }

    fun costUnknownOn(subscription: Subscription, payments: Collection<Payment>, day: Long): Boolean {
        val periods = PlanPeriods(subscription, payments)
        return periods.rows.any { it.source == PaymentSource.BUNDLE && !it.lifetime && it.amount == null && periods.covers(it, day) }
    }

    internal fun costSegments(
        subscription: Subscription,
        payments: Collection<Payment>,
        startDay: Long,
        endDay: Long,
    ): List<CostSegment> {
        return PlanPeriods(subscription, payments).costs().segments.filter { it.startDay < endDay && startDay < it.endDay }
    }

    internal fun paidNet(payment: Payment): BigDecimal {
        return (payment.amount?.base?.toBigDecimal() ?: BigDecimal.ZERO) - payment.refundedBase.toBigDecimal()
    }

    internal fun receiptUnallocated(receipt: BundleReceipt): BigDecimal = receiptAllocation(receipt).unallocated

    internal fun retainReceiptFacts(state: LedgerState): LedgerState {
        if (state.bundleReceipts.isEmpty()) return deriveBundleShares(state)
        val receipts = state.bundleReceipts.mapValues { (_, receipt) ->
            receipt.copy(members = receipt.members.mapValues { (id, saved) ->
                val row = state.payments[id]
                if (row == null) saved else saved.copy(
                    refund = row.refund, startDay = row.startDay, endDay = row.endDay, note = row.note,
                    confirmedRefundExcess = row.confirmedRefundExcess, lifetime = row.lifetime, refundDay = row.refundDay)
            })
        }
        return deriveBundleShares(state.copy(bundleReceipts = receipts))
    }

    internal fun validateEdits(before: LedgerState, after: LedgerState, restored: LedgerState? = null) {
        for ((id, subscription) in after.subscriptions) {
            validateMoneyEdit(subscription.standardPrice, before.subscriptions[id]?.standardPrice, restored?.subscriptions?.get(id)?.standardPrice)
        }
        for ((id, bundle) in after.bundles) {
            val historical = restored?.bundles?.get(id)
            validateMoneyEdit(bundle.total, before.bundles[id]?.total, historical?.total)
            if (bundle.allocationRule == AllocationRule.KNOWN_PRICES) {
                require(before.bundles[id]?.allocationRule == bundle.allocationRule || historical?.allocationRule == bundle.allocationRule) {
                    "新购联合会员须选择完整标准价或平均分摊"
                }
            }
        }
        for ((id, payment) in after.payments) {
            val previous = before.payments[id]
            val historical = restored?.payments?.get(id)
            if (payment.source != PaymentSource.BUNDLE) validateMoneyEdit(payment.amount, previous?.amount, historical?.amount)
            payment.bundleWeight?.let(::validateMoney)
            validateMoneyEdit(payment.bundleFixed, previous?.bundleFixed, historical?.bundleFixed)
            validateMoneyEdit(payment.refund, previous?.refund, historical?.refund)
            validateMoneyEdit(payment.upgrade?.merchantCredit, previous?.upgrade?.merchantCredit, historical?.upgrade?.merchantCredit)
            validateRefundEdit(payment.refundFacts(), previous?.refundFacts(), historical?.refundFacts())
        }
        for ((id, receipt) in after.bundleReceipts) {
            val previous = before.bundleReceipts[id]
            if (previous == receipt) continue
            val historical = restored?.bundleReceipts?.get(id)
            validateMoneyEdit(receipt.bundle.total, previous?.bundle?.total ?: before.bundles[id]?.total,
                historical?.bundle?.total ?: restored?.bundles?.get(id)?.total)
            val allocation = receiptAllocation(receipt)
            val previousAmounts = previous?.let { it.memberIds.zip(receiptAllocation(it).amounts).toMap() }.orEmpty()
            val historicalAmounts = historical?.let { it.memberIds.zip(receiptAllocation(it).amounts).toMap() }.orEmpty()
            receipt.members.entries.forEachIndexed { index, (paymentId, member) ->
                val oldMember = previous?.members?.get(paymentId)
                val oldPayment = before.payments[paymentId]
                val historicalMember = historical?.members?.get(paymentId)
                val historicalPayment = restored?.payments?.get(paymentId)
                member.weight?.let(::validateMoney)
                validateMoneyEdit(member.fixed, oldMember?.fixed ?: oldPayment?.bundleFixed, historicalMember?.fixed ?: historicalPayment?.bundleFixed)
                validateMoneyEdit(member.refund, oldMember?.refund ?: oldPayment?.refund, historicalMember?.refund ?: historicalPayment?.refund)
                validateRefundEdit(member.refundFacts(allocation.amounts[index]),
                    oldMember?.refundFacts(previousAmounts[paymentId]) ?: oldPayment?.refundFacts(),
                    historicalMember?.refundFacts(historicalAmounts[paymentId]) ?: historicalPayment?.refundFacts())
            }
        }
    }

    private data class RefundFacts(val amount: Money?, val refund: Money?, val confirmed: String?)
    private fun Payment.refundFacts() = RefundFacts(amount, refund, confirmedRefundExcess)
    private fun BundleMemberFact.refundFacts(amount: Money?) = RefundFacts(amount, refund, confirmedRefundExcess)

    private fun validateRefundEdit(current: RefundFacts, previous: RefundFacts?, restored: RefundFacts?) {
        if (current != previous && current != restored) requireRefundPrincipal(current.amount, current.refund, current.confirmed)
    }

    private fun validateMoneyEdit(value: Money?, previous: Money?, restored: Money?) {
        if (value == null || value == previous || value == restored) return
        requireCurrencyPrecision(enteredDecimal(value.amount, "金额"), value.currency)
        value.terms.settled?.let { requireCurrencyPrecision(enteredDecimal(it, "折算金额"), value.entryCurrency) }
    }

    internal fun refundExcess(amount: Money?, refund: Money?): String? {
        if (amount == null || refund == null) return null
        val original = amount.amount.toBigDecimal()
        val principal = refundPrincipalOriginal(amount, refund)
        if (principal > original) return null
        val basis = if (original.signum() == 0) BigDecimal.ZERO else amount.base.toBigDecimal().multiply(principal)
            .divide(original, 18, RoundingMode.HALF_UP)
        return (refund.base.toBigDecimal() - basis).takeIf { it.signum() != 0 }?.plain()
    }

    internal fun refundPrincipalOriginal(amount: Money, refund: Money): BigDecimal {
        if (amount.currency == refund.currency) return refund.amount.toBigDecimal()
        val base = amount.base.toBigDecimal()
        val original = amount.amount.toBigDecimal()
        if (base.signum() == 0) return BigDecimal.ZERO
        return original.multiply(refund.base.toBigDecimal().min(base)).divide(base, currencyFractionDigits(amount.currency), RoundingMode.HALF_UP)
    }

    internal fun requireRefundPrincipal(amount: Money?, refund: Money?, confirmedExcess: String? = null) {
        validateRefund(refund, amount != null)
        if (refund != null && amount?.currency == refund.currency) {
            require(refund.amount.toBigDecimal() <= amount.amount.toBigDecimal()) { "退款金额不能超过这笔付款的原币实付金额" }
        }
        require(confirmedExcess == refundExcess(amount, refund)) {
            if (amount?.currency != refund?.currency) "请核对跨币种退款的折算差额" else "请核对退款的汇兑差额"
        }
    }

    private fun validateRefund(refund: Money?, amountKnown: Boolean) {
        if (refund == null) return
        validateMoney(refund)
        require(amountKnown || (refund.amount.toBigDecimal().signum() == 0 && refund.base.toBigDecimal().signum() == 0)) {
            "现金退款需要对应的实付金额"
        }
    }

    private fun validateMoney(money: Money) {
        require(currencyCode.matches(money.currency)) { "币种代码须为三个英文字母" }
        val amount = nonNegative(money.amount, "金额")
        nonNegative(money.base, "账本折算金额")
        val entry = nonNegative(money.entryBase, "录入时折算金额")
        require(currencyCode.matches(money.entryCurrency)) { "录入时主币种无效" }
        require(money.currency != money.entryCurrency || amount.compareTo(entry) == 0) { "主币种金额必须与原金额一致" }
    }

    private fun validateBundle(bundle: Bundle) {
        require(bundle.id.isNotBlank() && bundle.name.isNotBlank()) { "请填写联合会员名称" }
        validDay(bundle.paidDay)
        val end = bundle.endDay
        if (end == null) validDay(bundle.startDay) else validPeriod(bundle.startDay, end)
        validateMoney(bundle.total)
    }

    private fun validServicePeriod(start: Long, end: Long?, lifetime: Boolean) {
        if (!lifetime) {
            validPeriod(start, requireNotNull(end) { "请填写到期日" })
            return
        }
        validDay(start)
        if (end != null) {
            validDay(end)
            require(end >= start) { "权益结束日须在开始日当天或之后" }
        }
    }

    private fun validateRefundDay(lifetime: Boolean, paid: Long?, day: Long?, refund: Money?) {
        require(refund != null || day == null) { "请填写退款金额" }
        if (lifetime && refund != null) require(day != null) { "请填写退款日期" }
        if (day != null) {
            validDay(day)
            require(paid != null && day >= paid) { "退款日期须在付款日期当天或之后" }
        }
    }

    private fun validPeriod(start: Long, end: Long) {
        validDay(start)
        validDay(end)
        require(end > start) { "到期日必须晚于服务起始日" }
    }

    private fun validDay(day: Long) {
        require(day in LocalDate.MIN.toEpochDay()..LocalDate.MAX.toEpochDay()) { "日期无效" }
    }

    private fun nonNegative(input: String, label: String): BigDecimal {
        val decimal = input.toBigDecimalOrNull()
        require(decimal != null && decimal.signum() >= 0) { "${label}须为非负数字" }
        require(decimal.scale() in -34..18 && decimal.precision() - minOf(0, decimal.scale()) <= 34) {
            "${label}超出支持的精度"
        }
        return decimal.stripTrailingZeros()
    }

    private fun positive(input: String, label: String): BigDecimal {
        val decimal = nonNegative(input, label)
        require(decimal.signum() > 0) { "${label}必须大于零" }
        return decimal
    }

    private fun allocate(
        amount: BigDecimal,
        weights: List<BigDecimal>,
        scale: Int,
        ids: List<String>,
    ): List<BigDecimal> {
        if (amount.signum() == 0) return weights.map { BigDecimal.ZERO }
        val sum = weights.sumOf { it }
        require(sum.signum() > 0) { "尚有未分摊金额，请填写子订阅标准价或手填分摊金额" }
        val minorUnits = amount.movePointRight(scale)
        val shares = weights.map { weight -> minorUnits.multiply(weight).divideAndRemainder(sum) }
        val remainder = (minorUnits - shares.sumOf { it[0] }).intValueExact()
        val extra = shares.indices.sortedWith(compareByDescending<Int> { shares[it][1] }.thenBy { ids[it] })
            .take(remainder).toSet()
        return shares.mapIndexed { index, share ->
            (share[0] + if (index in extra) BigDecimal.ONE else BigDecimal.ZERO).movePointLeft(scale)
        }
    }

}
