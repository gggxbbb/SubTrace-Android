package icu.gxb.subtrace.domain

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.DateTimeException
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID

data class BundlePart(
    val subscription: Subscription,
    val startDay: Long,
    val endDay: Long,
    val weight: Money? = null,
    val fixed: Money? = null,
)

data class BundleAllocation(val amounts: List<Money?>, val unallocated: BigDecimal)

private data class SplitRule(val subscriptionId: String, val weight: String?, val fixed: String?)

internal data class CostSegment(
    val startDay: Long,
    val endDay: Long,
    val net: BigDecimal,
    val estimated: Boolean = false,
) {
    val daily: BigDecimal get() = net.divide((endDay - startDay).toBigDecimal(), MathContext.DECIMAL128)
}

object Billing {
    const val BASE_CURRENCY = "CNY"

    private val currencyCode = Regex("[A-Z]{3}")
    private val paymentOrder = compareBy(Payment::startDay, Payment::endDay, Payment::id)

    fun advance(anchorDay: Long, unit: CycleUnit, count: Int, steps: Long = 1): Long {
        require(count > 0) { "计费周期必须大于零" }
        val anchor = LocalDate.ofEpochDay(anchorDay)
        val units = Math.multiplyExact(steps, count.toLong())
        return try {
            when (unit) {
                CycleUnit.DAY, CycleUnit.FIXED_DAYS -> anchor.plusDays(units)
                CycleUnit.WEEK -> anchor.plusWeeks(units)
                CycleUnit.MONTH -> anchor.plusMonths(units)
                CycleUnit.YEAR -> anchor.plusYears(units)
            }.toEpochDay()
        } catch (error: DateTimeException) {
            throw IllegalArgumentException("计费周期超出可保存的日期范围", error)
        }
    }

    fun expiry(subscription: Subscription, payments: Collection<Payment>, today: Long): Long? {
        val lastEnd = payments.filter { it.subscriptionId == subscription.id }.maxOfOrNull(Payment::endDay)
        if (lastEnd != null) return lastEnd
        if (subscription.mode == TrackingMode.MANUAL) return null
        if (subscription.status != SubscriptionStatus.ACTIVE && today >= (subscription.inactiveSinceDay ?: subscription.startDay)) return null

        val anchor = subscription.anchorDay
        val unit = subscription.cycleUnit
        val count = subscription.cycleCount
        val completed = maxOf(0, cycleAtOrBefore(anchor, unit, count, today))
        val boundary = advance(anchor, unit, count, completed)
        return if (completed > 0 && boundary == today) boundary else advance(anchor, unit, count, completed + 1)
    }

    fun nextPaymentStart(subscription: Subscription, payments: Collection<Payment>, today: Long): Long {
        return payments.filter { it.subscriptionId == subscription.id }.maxOfOrNull(Payment::endDay)
            ?: if (subscription.mode == TrackingMode.CYCLE) subscription.anchorDay else minOf(today, subscription.startDay)
    }

    fun rechain(state: LedgerState, subscriptionId: String, paymentId: String): LedgerState {
        require(subscriptionId in state.subscriptions) { "找不到这笔订阅" }
        val ordered = state.payments.values.filter { it.subscriptionId == subscriptionId }.sortedWith(paymentOrder)
        val startingIndex = ordered.indexOfFirst { it.id == paymentId }
        require(startingIndex >= 0) { "付费记录不存在" }
        var endDay = ordered[startingIndex].endDay
        val updated = state.payments.toMutableMap()
        for (payment in ordered.drop(startingIndex + 1)) {
            val shiftedEnd = endDay + (payment.endDay - payment.startDay)
            updated[payment.id] = payment.copy(startDay = endDay, endDay = shiftedEnd)
            endDay = shiftedEnd
        }
        return state.copy(payments = updated)
    }

    fun allocateBundle(totalMoney: Money, items: List<BundlePart>): BundleAllocation =
        allocateFromRules(totalMoney, items.map {
            SplitRule(it.subscription.id, (it.weight ?: it.subscription.standardPrice)?.base, it.fixed?.base)
        })

    private fun allocateFromRules(totalMoney: Money, items: List<SplitRule>): BundleAllocation {
        val ids = items.map(SplitRule::subscriptionId)
        require(ids.distinct().size == ids.size) { "同一联合会员中的子订阅必须各不相同" }
        val fixed = items.map { it.fixed?.let { value -> nonNegative(value.trim(), "手填分摊金额") } }
        val weights = items.map { it.weight?.let { value -> nonNegative(value.trim(), "标准价") } }
        val total = totalMoney.base.toBigDecimal()
        val remaining = total - fixed.filterNotNull().sumOf { it }
        require(remaining.signum() >= 0) { "手填分摊金额不能超过联合会员总金额" }
        val baseScale = maxOf(2, total.scale(), fixed.filterNotNull().maxOfOrNull(BigDecimal::scale) ?: 0)
        val automaticWeights = weights.mapIndexed { index, weight ->
            if (fixed[index] == null) weight ?: BigDecimal.ZERO else BigDecimal.ZERO
        }
        val hasWeights = automaticWeights.any { it.signum() > 0 }
        val pending = if (hasWeights) BigDecimal.ZERO else remaining
        val automatic = allocate(remaining - pending, automaticWeights, baseScale, ids)
        val allocations = fixed.mapIndexed { index, amount -> amount ?: automatic[index] }
        val originalTotal = totalMoney.amount.toBigDecimal()
        val originalWeights = when {
            total.signum() > 0 -> allocations + pending
            hasWeights -> automaticWeights + BigDecimal.ZERO
            else -> items.map { BigDecimal.ZERO } + BigDecimal.ONE
        }
        val original = if (totalMoney.currency == BASE_CURRENCY && originalTotal.compareTo(total) == 0) {
            allocations
        } else {
            val scale = maxOf(currencyFractionDigits(totalMoney.currency), originalTotal.scale())
            allocate(originalTotal, originalWeights, scale, ids + "")
        }
        val amounts = items.indices.map { index ->
            if (fixed[index] == null && weights[index] == null) null
            else totalMoney.allocatedPortion(original[index], allocations[index])
        }
        return BundleAllocation(amounts, pending)
    }

    fun saveBundle(state: LedgerState, bundle: Bundle, items: List<BundlePart>): LedgerState {
        validateBundle(bundle)
        require(items.isNotEmpty()) { "请添加子订阅" }
        require(bundle.id !in state.bundleReceipts) { "请从修改历史找回联合会员" }
        val existingPayments = state.payments.values.filter { it.bundleId == bundle.id }.associateBy(Payment::subscriptionId)
        val subscriptions = state.subscriptions.toMutableMap()
        val members = items.map { item ->
            item.copy(subscription = subscriptions.getOrPut(item.subscription.id) { item.subscription })
        }
        val allocation = allocateBundle(bundle.total, members)
        val payments = state.payments.filterValues { it.bundleId != bundle.id }.toMutableMap()
        for ((index, item) in members.withIndex()) {
            val subscription = item.subscription
            val previous = existingPayments[subscription.id]
            val id = previous?.id ?: UUID.nameUUIDFromBytes("bundle:${bundle.id.length}:${bundle.id}:${subscription.id}".toByteArray(Charsets.UTF_8)).toString()
            require(id !in payments) { "联合会员与已有付费记录标识冲突" }
            payments[id] = Payment(
                id = id,
                subscriptionId = subscription.id,
                paidDay = bundle.paidDay,
                startDay = item.startDay,
                endDay = item.endDay,
                amount = allocation.amounts[index],
                refund = previous?.refund,
                source = PaymentSource.BUNDLE,
                bundleId = bundle.id,
                note = previous?.note.orEmpty(),
                bundleWeight = item.weight ?: subscription.standardPrice,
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
        val members = state.payments.values.filter { it.bundleId == id }
        val receipt = BundleReceipt(
            bundle = bundle,
            members = members.associate { p ->
                p.id to factOf(p).copy(weight = p.bundleWeight ?: state.subscriptions[p.subscriptionId]?.standardPrice)
            },
        )
        return deriveBundleShares(state.copy(
            bundles = state.bundles - id,
            bundleReceipts = state.bundleReceipts + (id to receipt),
            payments = state.payments.mapValues { (_, payment) ->
                if (payment.bundleId == id) {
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
        p.bundleWeight, p.bundleFixed, p.refund, p.note)

    private fun receiptAllocation(receipt: BundleReceipt): BundleAllocation = allocateFromRules(receipt.bundle.total,
        receipt.members.values.map { member ->
            SplitRule(member.subscriptionId, member.weight?.base, member.fixed?.base)
        })

    fun deriveBundleShares(state: LedgerState): LedgerState {
        val payments = state.payments.toMutableMap()
        val groups = state.payments.values.filter { it.bundleId != null }.groupBy { requireNotNull(it.bundleId) }
        for ((id, rows) in groups) {
            val purchase = requireNotNull(state.bundles[id]) { "找不到分摊对应的联合会员" }
            val rules = rows.map { p ->
                SplitRule(p.subscriptionId, (p.bundleWeight ?: state.subscriptions[p.subscriptionId]?.standardPrice)?.base,
                    p.bundleFixed?.base)
            }
            val allocation = allocateFromRules(purchase.total, rules)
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
        for ((id, subscription) in state.subscriptions) {
            require(id == subscription.id && id.isNotBlank()) { "订阅标识无效" }
            require(subscription.name.isNotBlank()) { "请填写订阅名称" }
            require(subscription.cycleCount > 0) { "计费周期必须大于零" }
            require(subscription.remindDays.all { it >= 0 } && subscription.remindDays.distinct() == subscription.remindDays) {
                "提醒天数必须是不同的非负整数"
            }
            validDay(subscription.startDay)
            validDay(subscription.anchorDay)
            if (subscription.mode == TrackingMode.CYCLE) {
                advance(subscription.anchorDay, subscription.cycleUnit, subscription.cycleCount)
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
            validDay(payment.paidDay)
            validPeriod(payment.startDay, payment.endDay)
            payment.amount?.let(::validateMoney)
            validateRefund(payment.refund, payment.amount != null)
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
                validPeriod(member.startDay, member.endDay)
                require(member.subscriptionId.isNotBlank()) { "子订阅标识无效" }
                val row = state.payments[paymentId]
                require(paymentId.isNotBlank() && detachedIds.add(paymentId)) { "联合会员付款凭证关联冲突" }
                if (row != null) {
                    require(row.bundleId == null && row.source == PaymentSource.BUNDLE && member.subscriptionId == row.subscriptionId) {
                        "联合会员付款凭证关联冲突"
                    }
                    require(row.paidDay == receipt.bundle.paidDay && row.startDay == member.startDay && row.endDay == member.endDay &&
                        row.refund == member.refund && row.note == member.note) { "子订阅记录与购买凭证不一致" }
                }
            }
        }
        require(state.payments.values.none { it.source == PaymentSource.BUNDLE && it.bundleId == null && it.id !in detachedIds }) {
            "分摊记录缺少购买凭证"
        }
        state.fx.validate()
        for ((code, rate) in state.rates) {
            require(rate.currency == code && currencyCode.matches(code) && code != state.fx.baseCurrency) { "汇率币种无效" }
            positive(rate.toBase, "汇率")
        }
    }

    fun costOn(subscription: Subscription, payments: Collection<Payment>, day: Long): BigDecimal {
        val lastEnd = payments.filter { it.subscriptionId == subscription.id }.maxOfOrNull(Payment::endDay)
        return if (lastEnd == day) BigDecimal.ZERO else costSegments(subscription, payments, day, day + 1)
            .sumOf(CostSegment::daily)
    }

    fun costUnknownOn(subscription: Subscription, payments: Collection<Payment>, day: Long): Boolean {
        return payments.any { it.subscriptionId == subscription.id && it.amount == null && day in it.startDay until it.endDay }
    }

    internal fun costSegments(
        subscription: Subscription,
        payments: Collection<Payment>,
        startDay: Long,
        endDay: Long,
    ): List<CostSegment> {
        val records = payments.filter { it.subscriptionId == subscription.id }
        val actual = records.filter { it.startDay < endDay && startDay < it.endDay }.map {
            CostSegment(it.startDay, it.endDay, paidNet(it))
        }
        val standard = subscription.standardPrice?.base?.toBigDecimal()
        if (subscription.mode == TrackingMode.MANUAL || standard == null) return actual
        val cutoff = if (subscription.status == SubscriptionStatus.ACTIVE) null else
            subscription.inactiveSinceDay ?: records.maxOfOrNull(Payment::endDay) ?: subscription.startDay
        val estimates = buildList {
            val first = records.minOfOrNull(Payment::startDay)
            if (first != null) {
                addAll(estimatedSegments(subscription, subscription.startDay, startDay, endDay, standard, minOf(first, cutoff ?: first)))
            }
            val tailAnchor = records.maxOfOrNull(Payment::endDay) ?: subscription.anchorDay
            addAll(estimatedSegments(subscription, tailAnchor, startDay, endDay, standard, cutoff))
        }
        return actual + estimates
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
                val weight = saved.weight ?: state.subscriptions[saved.subscriptionId]?.standardPrice
                if (row == null) saved.copy(weight = weight) else saved.copy(
                    weight = weight, refund = row.refund, startDay = row.startDay, endDay = row.endDay, note = row.note)
            })
        }
        return deriveBundleShares(state.copy(bundleReceipts = receipts))
    }

    private fun validateRefund(refund: Money?, amountKnown: Boolean) {
        if (refund == null) return
        validateMoney(refund)
        require(amountKnown || (refund.amount.toBigDecimal().signum() == 0 && refund.base.toBigDecimal().signum() == 0)) {
            "请先补录付费金额，再填写退款金额"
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
        validPeriod(bundle.startDay, bundle.endDay)
        validateMoney(bundle.total)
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

    private fun estimatedSegments(
        subscription: Subscription,
        anchor: Long,
        from: Long,
        until: Long,
        standard: BigDecimal,
        serviceEnd: Long? = null,
    ): List<CostSegment> {
        val lastDay = minOf(until, serviceEnd ?: until)
        if (lastDay <= from || lastDay <= anchor) return emptyList()
        val unit = subscription.cycleUnit
        val count = subscription.cycleCount
        var steps = maxOf(0, cycleAtOrBefore(anchor, unit, count, from))
        var start = advance(anchor, unit, count, steps)
        return buildList {
            while (start < lastDay) {
                val next = advance(anchor, unit, count, ++steps)
                val end = minOf(next, serviceEnd ?: next)
                val net = if (end == next) standard else standard.multiply((end - start).toBigDecimal())
                    .divide((next - start).toBigDecimal(), MathContext.DECIMAL128)
                add(CostSegment(start, end, net, estimated = true))
                start = next
            }
        }
    }

    private fun cycleAtOrBefore(anchor: Long, unit: CycleUnit, count: Int, target: Long): Long {
        require(count > 0) { "计费周期必须大于零" }
        if (target <= anchor) return 0
        val reference = LocalDate.ofEpochDay(anchor)
        val day = LocalDate.ofEpochDay(target)
        val units = when (unit) {
            CycleUnit.DAY, CycleUnit.FIXED_DAYS -> target - anchor
            CycleUnit.WEEK -> Math.floorDiv(target - anchor, 7L)
            CycleUnit.MONTH -> ChronoUnit.MONTHS.between(reference.withDayOfMonth(1), day.withDayOfMonth(1))
            CycleUnit.YEAR -> (day.year - reference.year).toLong()
        }
        val steps = Math.floorDiv(units, count.toLong())
        return if (advance(anchor, unit, count, steps) > target) steps - 1 else steps
    }
}
