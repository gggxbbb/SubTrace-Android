package com.gggxbbb.subtrace.domain

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.DateTimeException
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

data class BundlePart(
    val subscription: Subscription,
    val startDay: Long,
    val endDay: Long,
    val weightBase: String? = null,
    val fixedBase: String? = null,
)

internal data class CostSegment(
    val startDay: Long,
    val endDay: Long,
    val net: BigDecimal,
) {
    val daily: BigDecimal get() = net.divide((endDay - startDay).toBigDecimal(), MathContext.DECIMAL128)
}

object Billing {
    const val BASE_CURRENCY = "CNY"

    private val zone = ZoneId.of("Asia/Shanghai")
    private val currencyCode = Regex("[A-Z]{3}")
    private val paymentOrder = compareBy(Payment::startDay, Payment::endDay, Payment::id)

    fun today(): Long = LocalDate.now(zone).toEpochDay()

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
        val subscription = state.subscriptions.getValue(subscriptionId)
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
        return state.copy(
            payments = updated,
            subscriptions = state.subscriptions + (subscriptionId to withPaymentAnchor(subscription, updated.values)),
        )
    }

    fun money(amount: String, currency: String, manualBase: String?, rates: Map<String, Rate>): Money {
        val original = nonNegative(amount.trim(), "金额")
        val code = currency.trim().uppercase(Locale.ROOT).ifEmpty { BASE_CURRENCY }
        require(currencyCode.matches(code)) { "币种代码须为三个英文字母" }
        val base = when {
            code == BASE_CURRENCY -> original
            !manualBase.isNullOrBlank() -> nonNegative(manualBase.trim(), "折算金额")
            else -> {
                val rate = rates[code] ?: throw IllegalArgumentException("请填写 $code 汇率或折算金额")
                original.multiply(positive(rate.toBase, "汇率")).setScale(2, RoundingMode.HALF_UP)
            }
        }
        return Money(original.canonical(), code, base.canonical()).also(::validateMoney)
    }

    fun saveBundle(state: LedgerState, bundle: Bundle, items: List<BundlePart>): LedgerState {
        validateBundle(bundle)
        require(items.isNotEmpty()) { "请添加子订阅" }
        require(items.map { it.subscription.id }.toSet().size == items.size) { "同一联合会员中的子订阅必须各不相同" }
        items.forEach { require(it.endDay > it.startDay) { "子订阅到期日必须晚于服务起始日" } }

        val priorBundle = state.bundles[bundle.id]
        val existingPayments = state.payments.values.filter { it.bundleId == bundle.id }.associateBy(Payment::subscriptionId)
        val subscriptions = state.subscriptions.toMutableMap()
        val members = items.map { item ->
            subscriptions.getOrPut(item.subscription.id) { item.subscription }
        }
        val ids = members.map(Subscription::id)
        val fixed = items.map { it.fixedBase?.let { value -> nonNegative(value.trim(), "手填分摊金额") } }
        val weights = items.mapIndexed { index, item ->
            (item.weightBase ?: members[index].standardPrice?.base)?.let { nonNegative(it.trim(), "分摊权重") }
        }
        val total = bundle.total.base.toBigDecimal()
        val remaining = total - fixed.filterNotNull().sumOf { it }
        require(remaining.signum() >= 0) { "手填分摊金额不能超过联合会员总金额" }
        val baseScale = maxOf(2, total.scale(), fixed.filterNotNull().maxOfOrNull(BigDecimal::scale) ?: 0)
        val automaticWeights = weights.mapIndexed { index, weight ->
            if (fixed[index] == null) weight ?: BigDecimal.ZERO else BigDecimal.ZERO
        }
        val automatic = allocate(remaining, automaticWeights, baseScale, ids)
        val allocations = fixed.mapIndexed { index, amount -> amount ?: automatic[index] }
        val originalTotal = bundle.total.amount.toBigDecimal()
        val originalWeights = when {
            total.signum() > 0 -> allocations
            automaticWeights.any { it.signum() > 0 } -> automaticWeights
            else -> items.map { BigDecimal.ONE }
        }
        val original = if (bundle.total.currency == BASE_CURRENCY) allocations else {
            allocate(originalTotal, originalWeights, maxOf(2, originalTotal.scale()), ids)
        }

        val payments = state.payments.filterValues { it.bundleId != bundle.id }.toMutableMap()
        for ((index, item) in items.withIndex()) {
            val subscription = members[index]
            val previous = existingPayments[subscription.id]
            val id = previous?.id ?: newId()
            payments[id] = Payment(
                id = id,
                subscriptionId = subscription.id,
                paidDay = bundle.paidDay,
                startDay = item.startDay,
                endDay = item.endDay,
                amount = Money(original[index].canonical(), bundle.total.currency, allocations[index].canonical()),
                refundedBase = previous?.refundedBase ?: "0",
                source = PaymentSource.BUNDLE,
                bundleId = bundle.id,
                note = previous?.note?.takeUnless { it == priorBundle?.name } ?: bundle.name,
                bundleWeightBase = weights[index]?.canonical(),
                bundleFixedBase = fixed[index]?.canonical(),
            )
        }
        for (id in existingPayments.keys + ids) {
            subscriptions[id] = withPaymentAnchor(subscriptions.getValue(id), payments.values)
        }
        return state.copy(
            subscriptions = subscriptions,
            payments = payments,
            bundles = state.bundles + (bundle.id to bundle),
        ).also(::validate)
    }

    fun removeBundle(state: LedgerState, id: String): LedgerState {
        return state.copy(
            bundles = state.bundles - id,
            payments = state.payments.mapValues { (_, payment) ->
                if (payment.bundleId == id) {
                    payment.copy(bundleId = null, bundleWeightBase = null, bundleFixedBase = null)
                } else {
                    payment
                }
            },
        )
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
            val refund = nonNegative(payment.refundedBase, "退款金额")
            require(payment.amount != null || refund.signum() == 0) { "请先补录付费金额，再填写退款金额" }
            if (payment.bundleId != null) {
                val bundle = state.bundles[payment.bundleId]
                require(bundle != null && payment.source == PaymentSource.BUNDLE && payment.amount != null) {
                    "联合会员的付费记录无效"
                }
                require(payment.amount.currency == bundle.total.currency) { "子订阅与联合会员的币种必须一致" }
                payment.bundleWeightBase?.let { nonNegative(it, "分摊权重") }
                payment.bundleFixedBase?.let { nonNegative(it, "手填分摊金额") }
                bundledPayments.getOrPut(bundle.id) { mutableListOf() }.add(payment)
            }
        }
        for ((id, bundle) in state.bundles) {
            val payments = bundledPayments[id].orEmpty()
            require(payments.isNotEmpty() && payments.map(Payment::subscriptionId).toSet().size == payments.size) {
                "联合会员必须包含各不相同的子订阅"
            }
            val sumBase = payments.sumOf { requireNotNull(it.amount).base.toBigDecimal() }
            val sumOriginal = payments.sumOf { requireNotNull(it.amount).amount.toBigDecimal() }
            require(sumBase.compareTo(bundle.total.base.toBigDecimal()) == 0 &&
                sumOriginal.compareTo(bundle.total.amount.toBigDecimal()) == 0) { "子订阅分摊金额之和必须等于联合会员总金额" }
        }
        for ((code, rate) in state.rates) {
            require(rate.currency == code && currencyCode.matches(code) && code != BASE_CURRENCY) { "汇率币种无效" }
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
        val estimates = buildList {
            val first = records.minOfOrNull(Payment::startDay)
            if (first != null) {
                addAll(estimatedSegments(subscription, subscription.startDay, startDay, endDay, standard, first))
            }
            val tailAnchor = records.maxOfOrNull(Payment::endDay) ?: subscription.anchorDay
            addAll(estimatedSegments(subscription, tailAnchor, startDay, endDay, standard))
        }
        return actual + estimates
    }

    internal fun paidNet(payment: Payment): BigDecimal {
        return (payment.amount?.base?.toBigDecimal() ?: BigDecimal.ZERO) - payment.refundedBase.toBigDecimal()
    }

    internal fun withPaymentAnchor(subscription: Subscription, payments: Collection<Payment>): Subscription {
        if (subscription.mode != TrackingMode.CYCLE) return subscription
        val anchor = payments.filter { it.subscriptionId == subscription.id }.maxOfOrNull(Payment::endDay)
            ?: subscription.startDay
        return subscription.copy(anchorDay = anchor)
    }

    private fun validateMoney(money: Money) {
        require(currencyCode.matches(money.currency)) { "币种代码须为三个英文字母" }
        val amount = nonNegative(money.amount, "金额")
        val base = nonNegative(money.base, "折算金额")
        require(money.currency != BASE_CURRENCY || amount.compareTo(base) == 0) { "主币种金额必须与原金额一致" }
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

    private fun BigDecimal.canonical(): String = stripTrailingZeros().toPlainString()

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
                add(CostSegment(start, end, net))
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
