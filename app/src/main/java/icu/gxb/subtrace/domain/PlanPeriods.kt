package icu.gxb.subtrace.domain

import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

data class UpgradeSource(val paymentId: String?, val planName: String, val startDay: Long, val endDay: Long)

internal data class CurrentPlan(val name: String, val term: ServiceTerm?, val standardPrice: Money? = null)

data class UpgradeBreakdown(
    val remaining: BigDecimal?,
    val transfer: BigDecimal?,
    val loss: BigDecimal?,
    val discount: BigDecimal?,
    val cost: BigDecimal?,
)

internal data class PlanCosts(val segments: List<CostSegment>, val upgrades: Map<String, UpgradeBreakdown>)

internal class PlanPeriods(private val subscription: Subscription, payments: Collection<Payment>) {
    val rows = payments.filter { it.subscriptionId == subscription.id }
    private val byId = rows.associateBy(Payment::id)
    private val upgrades = rows.filter { it.upgrade != null }
    private val links = upgrades.flatMap { payment ->
        val upgrade = requireNotNull(payment.upgrade)
        (listOf(upgrade.sourcePaymentId) + upgrade.additionalSources).map { it to payment }
    }
    private val successor = links.toMap()

    fun end(payment: Payment): Long? {
        val cutoff = successor[payment.id]?.startDay ?: return payment.endDay
        return payment.endDay?.coerceAtMost(cutoff) ?: cutoff
    }

    fun covers(payment: Payment, day: Long): Boolean = day >= payment.startDay && end(payment)?.let { day < it } != false

    fun latestLifetime(today: Long = Long.MAX_VALUE): Payment? = rows.asSequence().filter { it.startDay <= today }
        .maxWithOrNull(compareBy(Payment::startDay, Payment::lifetime, Payment::id))
        ?.takeIf(Payment::lifetime)

    fun nextLifetime(today: Long): Payment? = rows.asSequence().filter { it.lifetime && it.startDay > today }
        .minWithOrNull(compareBy(Payment::startDay, Payment::id))

    fun finiteExpiry(before: Long?): Long? = rows.asSequence().filter { !it.lifetime && (before == null || it.startDay < before) }
        .mapNotNull(::end).plus(listOfNotNull(enteredEnd())).maxOrNull()

    fun enteredEnd(): Long? = subscription.expiryDay?.let { minOf(it, successor[null]?.startDay ?: it) }

    fun explicitName(payment: Payment): String? = payment.planName
        ?: successor[payment.id]?.upgrade?.takeIf { it.sourcePaymentId == payment.id }?.previousPlan?.takeUnless { it == subscription.name }

    fun name(payment: Payment): String = explicitName(payment) ?: subscription.name

    fun currentPayment(day: Long): Payment? =
        rows.filter { it.startDay <= day && (covers(it, it.startDay) || it.onlyExpiry || it.lifetime) }
            .maxWithOrNull(compareBy({ covers(it, day) }, Payment::startDay, { it.upgrade != null }, Payment::lifetime, Payment::id))

    fun currentPlan(day: Long): CurrentPlan {
        val current = currentPayment(day)
        val active = current?.takeIf { covers(it, day) }
        val label = current?.let(::name) ?: successor[null]?.upgrade?.previousPlan ?: subscription.name
        val firstChange = upgrades.filter { it.startDay <= day }.minOfOrNull(Payment::startDay)
        val original = current?.lifetime != true && (firstChange == null || (active != null && active.startDay < firstChange))
        val term = active?.term ?: if (original && subscription.mode == TrackingMode.CYCLE)
            ServiceTerm(subscription.cycleUnit, subscription.cycleCount) else null
        return CurrentPlan(label, term, active?.upgrade?.referencePrice ?: subscription.standardPrice.takeIf { original })
    }

    fun renewalAmount(day: Long, requestedPlan: String?): Money? {
        val current = currentPlan(day)
        val target = requestedPlan ?: current.name
        val firstPlanChange = upgrades.filter { it.planName == target && it.startDay <= day }.minOfOrNull(Payment::startDay)
        val last = rows.filter { row ->
            !row.lifetime && row.amount != null && row.upgrade == null && row.source != PaymentSource.BUNDLE &&
                row.startDay <= day && name(row) == target && (firstPlanChange == null || row.startDay >= firstPlanChange ||
                    row.planName != null || successor[row.id]?.upgrade?.previousPlan == target)
        }.maxWithOrNull(compareBy(Payment::paidDay, Payment::startDay, Payment::id))
        return last?.amount ?: current.standardPrice.takeIf { current.name == target }
    }

    fun sources(day: Long, editingId: String?): List<UpgradeSource> {
        val descendants = mutableSetOf<String>()
        var next = editingId
        while (next != null && descendants.add(next)) next = successor[next]?.id
        val available = rows.filter { payment ->
            val usedBy = successor[payment.id]
            payment.id !in descendants && (usedBy == null || usedBy.id == editingId) && canSurrender(payment, day)
        }.map { UpgradeSource(it.id, name(it), it.startDay, requireNotNull(it.endDay)) }
        val entered = subscription.expiryDay
        val original = successor[null]
        val dateOnly = if (entered != null && day < entered && (original == null || original.id == editingId))
            UpgradeSource(null, original?.upgrade?.previousPlan ?: subscription.name, subscription.startDay, entered) else null
        return (available + listOfNotNull(dateOnly)).sortedWith(compareBy(UpgradeSource::startDay, UpgradeSource::endDay, UpgradeSource::paymentId))
    }

    private fun canSurrender(payment: Payment, day: Long): Boolean =
        !payment.lifetime && payment.endDay?.let { day < it } == true && (payment.startDay <= day ||
            (!payment.onlyExpiry && payment.upgrade == null && payment.paidDay?.let { it <= day } == true))

    fun validateUpgrades() {
        require(successor.size == links.size) { "同一项旧权益只能用于一次折算升级" }
        for (payment in upgrades) {
            val change = requireNotNull(payment.upgrade)
            require(!payment.planName.isNullOrBlank() && change.previousPlan.isNotBlank()) { "请填写原套餐与新套餐名称" }
            require(payment.source != PaymentSource.BUNDLE && payment.bundleId == null) { "请单独登记升级时实际支付的金额" }
            if (change.sourcePaymentId == null) {
                require(subscription.expiryDay != null && payment.startDay < subscription.expiryDay) { "原订阅的日期权益未覆盖升级日" }
            } else {
                val old = byId[change.sourcePaymentId]
                require(old != null && old.id != payment.id && canSurrender(old, payment.startDay)) { "所选旧权益无法在该日期折算升级" }
            }
            for (source in change.additionalSources) {
                val old = byId[source]
                require(old != null && old.id != payment.id && canSurrender(old, payment.startDay)) { "所选旧权益无法在该日期折算升级" }
            }
            require(change.sourceTransfers.isEmpty() || change.sourceTransfers.keys == (listOfNotNull(change.sourcePaymentId) + change.additionalSources).toSet()) { "请确认每项旧权益的转入金额" }
            when (change.compensationMethod) {
                UpgradeCompensationMethod.MONEY -> require(change.merchantCredit != null) { "请填写商户抵扣金额" }
                UpgradeCompensationMethod.DAYS -> {
                    val days = requireNotNull(change.compensatedDays) { "请填写折算天数" }
                    require(days > 0 && !payment.lifetime && payment.term != null && requireNotNull(payment.endDay) - payment.startDay >= days) { "折算时长及服务期限无效" }
                }
                UpgradeCompensationMethod.NONE, UpgradeCompensationMethod.UNKNOWN -> require(change.merchantCredit == null) { "补偿方式与抵扣金额不一致" }
            }
        }
        orderedRows()
    }

    private fun orderedRows(): List<Payment> {
        if (upgrades.isEmpty()) return rows
        val result = mutableListOf<Payment>()
        val remaining = links.filter { it.first != null }.groupingBy { it.second.id }.eachCount().toMutableMap()
        val available = ArrayDeque(rows.filter { it.id !in remaining })
        while (available.isNotEmpty()) {
            val payment = available.removeFirst()
            result.add(payment)
            successor[payment.id]?.let { target ->
                val count = remaining.getValue(target.id) - 1
                remaining[target.id] = count
                if (count == 0) available.addLast(target)
            }
        }
        require(result.size == rows.size) { "升级关联存在循环、重复或缺少原记录" }
        return result
    }

    fun costs(): PlanCosts {
        val segments = mutableListOf<CostSegment>()
        val changes = mutableMapOf<String, UpgradeBreakdown>()
        val remainder = mutableMapOf<String, BigDecimal>()
        for (payment in orderedRows()) {
            val cash = payment.amount?.let { if (payment.lifetime) it.base.toBigDecimal() else Billing.paidNet(payment) }
            var cost = cash
            payment.upgrade?.let { change ->
                val sources = listOf(change.sourcePaymentId) + change.additionalSources
                val prior = sources.map { it?.let(remainder::get) }
                val remaining = if (prior.all { it != null }) prior.filterNotNull().sumOf { it } else null
                val credit = when (change.compensationMethod) {
                    UpgradeCompensationMethod.NONE -> BigDecimal.ZERO
                    UpgradeCompensationMethod.UNKNOWN -> null
                    UpgradeCompensationMethod.MONEY -> change.merchantCredit?.base?.toBigDecimal()
                    UpgradeCompensationMethod.DAYS -> change.merchantCredit?.base?.toBigDecimal() ?: change.referencePrice?.let { price ->
                        val term = requireNotNull(payment.term)
                        val nominal = Billing.advance(payment.startDay, term.unit, term.count) - payment.startDay
                        price.base.toBigDecimal().multiply(requireNotNull(change.compensatedDays).toBigDecimal()).divide(nominal.toBigDecimal(), MathContext.DECIMAL128)
                    }
                }
                val transfer = if (change.sourceTransfers.isNotEmpty()) change.sourceTransfers.values.sumOf { it.base.toBigDecimal() }.takeIf { remaining != null }
                    else if (credit?.signum() == 0) BigDecimal.ZERO else if (credit != null && remaining != null) remaining.max(BigDecimal.ZERO).min(credit) else null
                val loss = if (remaining != null && transfer != null) remaining - transfer else null
                val discount = if (credit != null && transfer != null) credit - transfer else null
                if (transfer != null && transfer.signum() > 0) cost = (cash ?: BigDecimal.ZERO) + transfer
                changes[payment.id] = UpgradeBreakdown(remaining, transfer, loss, discount, cost)
                if (loss != null && loss.signum() != 0 && change.sourcePaymentId != null) {
                    segments += CostSegment(payment.startDay, payment.startDay + 1, loss,
                        requireNotNull(change.sourcePaymentId), change.previousPlan, upgradeLoss = true)
                }
            }
            if (payment.lifetime) continue
            val knownCost = cost ?: continue
            val effectiveEnd = requireNotNull(end(payment))
            val originalEnd = requireNotNull(payment.endDay)
            var used = BigDecimal.ZERO
            fun segment(start: Long, finish: Long, value: BigDecimal?) {
                if (value == null || start >= finish || effectiveEnd <= start) return
                val segment = CostSegment(start, minOf(effectiveEnd, finish), value, payment.id, name(payment), originalEndDay = finish)
                segments.add(segment)
                used += segment.net
            }
            if (payment.upgrade?.compensationMethod == UpgradeCompensationMethod.DAYS) {
                val creditedStart = originalEnd - requireNotNull(payment.upgrade.compensatedDays)
                segment(payment.startDay, creditedStart, cash)
                segment(creditedStart, originalEnd, changes.getValue(payment.id).transfer)
            } else segment(payment.startDay, originalEnd, knownCost)
            if (payment.id in successor) remainder[payment.id] = knownCost - used
        }
        return PlanCosts(segments, changes)
    }

    fun renewalEnd(start: Long, requestedPlan: String?, selectedTerm: ServiceTerm?, upgrade: Boolean, sourceId: String?): Long? {
        val target = requestedPlan ?: currentPlan(start).name
        val candidates = rows.filter { !it.onlyExpiry && !it.lifetime && name(it) == target && it.startDay < start && covers(it, it.startDay) }
            .sortedWith(compareByDescending<Payment> { it.startDay }.thenByDescending { it.id })
        val legacyTerm = if (subscription.mode == TrackingMode.CYCLE) ServiceTerm(subscription.cycleUnit, subscription.cycleCount) else null
        val last = if (upgrade && sourceId != null) byId[sourceId] else candidates.firstOrNull()
        if (last == null) {
            val term = selectedTerm ?: legacyTerm?.takeIf { target == subscription.name || rows.isEmpty() } ?: return null
            return if (!upgrade && term == legacyTerm) Billing.suggestedEnd(subscription.startDay, term.unit, term.count, start)
            else Billing.advance(start, term.unit, term.count)
        }
        val recordedTerm = when {
            last.term != null -> last.term
            last.planName == null && legacyTerm != null && upgrades.isEmpty() -> legacyTerm
            last.onlyExpiry || last.lifetime -> null
            else -> inferredTerm(LocalDate.ofEpochDay(last.startDay), LocalDate.ofEpochDay(requireNotNull(last.endDay)))
        }
        val term = selectedTerm ?: recordedTerm ?: return null
        if (upgrade || end(last) != start || term != recordedTerm) return Billing.advance(start, term.unit, term.count)
        var anchor = if (last.upgrade?.compensationMethod == UpgradeCompensationMethod.DAYS && last.upgrade.resetRenewalAnchor)
            requireNotNull(last.endDay) else last.startDay
        if (last.upgrade == null) {
            for (earlier in candidates.drop(1)) {
                if (earlier.endDay != anchor || end(earlier) != anchor) break
                val earlierTerm = earlier.term ?: inferredTerm(LocalDate.ofEpochDay(earlier.startDay), LocalDate.ofEpochDay(requireNotNull(earlier.endDay)))
                if (earlierTerm != term) break
                anchor = earlier.startDay
                if (earlier.upgrade != null) break
            }
            if (legacyTerm == term && subscription.startDay <= anchor && upgrades.isEmpty()) {
                anchor = subscription.startDay
            }
        }
        return Billing.suggestedEnd(anchor, term.unit, term.count, start)
    }

    private fun inferredTerm(from: LocalDate, to: LocalDate): ServiceTerm {
        val months = ChronoUnit.MONTHS.between(YearMonth.from(from), YearMonth.from(to))
        if (months in 1..Int.MAX_VALUE && (from.plusMonths(months) == to ||
                (from.dayOfMonth == from.lengthOfMonth() && to.dayOfMonth == to.lengthOfMonth()))) {
            return if (months % 12 == 0L) ServiceTerm(CycleUnit.YEAR, (months / 12).toInt())
            else ServiceTerm(CycleUnit.MONTH, months.toInt())
        }
        return ServiceTerm(CycleUnit.FIXED_DAYS, Math.toIntExact(ChronoUnit.DAYS.between(from, to)))
    }
}
