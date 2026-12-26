package icu.gxb.subtrace.data.eventlog

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import icu.gxb.subtrace.domain.currencyFractionDigits

internal object LedgerCompiler {
    fun compile(facts: CompiledFacts): CompiledLedger = LedgerCostCompiler(LedgerProjection(facts)).compile()

    fun apply(parent: CompiledLedger, revision: JournalRevision, secondary: CompiledLedger? = null, historical: CompiledLedger? = null): CompiledLedger =
        applyWithDelta(parent, revision, secondary, historical).ledger

    fun applyWithDelta(parent: CompiledLedger, revision: JournalRevision, secondary: CompiledLedger? = null, historical: CompiledLedger? = null): LedgerCompiledRevision {
        val facts = FactCompiler.apply(parent.facts, revision, secondary?.facts, historical?.facts)
        val added = compileIndependentSubscriptions(parent, facts, revision)
        return if (added == null) LedgerCompiledRevision(compile(facts)) else LedgerCompiledRevision(parent.withIndependentSubscriptions(facts, added), added)
    }

    fun replay(ledgerId: LedgerId, head: LedgerId, headers: List<RevisionHeader>, revisions: Sequence<JournalRevision>): CompiledLedger {
        val remaining = headers.flatMap(RevisionHeader::replayDependencies).groupingBy { it }.eachCount().toMutableMap()
        val states = mutableMapOf<String, CompiledLedger>()
        var selected: CompiledLedger? = null
        val input = revisions.iterator()
        for (header in headers) {
            require(input.hasNext()) { "修改版本序列不完整" }
            val revision = input.next()
            require(revision.header == header) { "修改版本元数据与索引不一致" }
            val parent = header.parents.firstOrNull()?.let(states::getValue)
            val secondary = header.parents.getOrNull(1)?.let(states::getValue)
            val historical = header.source?.takeIf { header.action == JournalAction.RESTORE }?.let(states::getValue)
            val compiled = try {
                if (parent == null) compile(FactCompiler.apply(CompiledFacts(ledgerId), revision))
                else apply(parent, revision, secondary, historical)
            } catch (error: FactCompileException) { throw error }
            catch (error: IllegalArgumentException) { throw FactCompileException(header.id, null, error.message ?: "历史版本事实无效") }
            if (compiled.facts.head == head) selected = compiled
            if (remaining.getOrDefault(header.id, 0) > 0) states[header.id] = compiled
            for (dependency in header.replayDependencies()) {
                val count = remaining.getValue(dependency) - 1
                if (count == 0) { remaining.remove(dependency); states.remove(dependency) } else remaining[dependency] = count
            }
        }
        require(!input.hasNext()) { "修改版本序列包含索引之外的版本" }
        return requireNotNull(selected) { "找不到所选账本版本" }
    }
}

private class LedgerCostCompiler(private val projection: LedgerProjection) {
    private val facts = projection.facts
    private val exchange = projection.exchange
    private val timelines = projection.timelines()
    private val cash = linkedMapOf<LedgerId, LedgerCash>()
    private val refunds = linkedMapOf<LedgerId, LedgerRefund>()
    private val allocations = mutableListOf<LedgerAllocation>()
    private val costs = mutableListOf<EntitlementCost>()
    private val entries = mutableListOf<LedgerCostEntry>()
    private val upgrades = mutableListOf<LedgerUpgrade>()
    private val merchantBalances = linkedMapOf<LedgerId, LedgerMerchantBalance>()
    private val pendingCash = mutableMapOf<LedgerId, LedgerValue>()
    private val changes = facts.mapNotNull { fact -> (fact.payload as? LedgerEventPayload.EntitlementChange)?.let { fact.id to it } }
    private val dayCompensation = changes.mapNotNull { (_, change) ->
        (change.compensation as? UpgradeCompensation.DaysCredit)?.let { change.target to it.days.toLong() }
    }.toMap()
    private val prices = projection.state.effectivePlanPrices()

    fun compile(): CompiledLedger {
        backupPolicy(projection.settings)
        reminderPolicy(projection.settings)
        presentationPreferences(projection.settings)
        for (fact in facts) {
            val price = fact.payload as? LedgerEventPayload.PlanPrice ?: continue
            require(price.plan in projection.plans) { "标准价引用的套餐不存在" }
            exchange.value(fact.id, price.amount, price.booking)
        }
        collectCash()
        collectDeclaredCosts()
        allocateCash()
        allocateBundles()
        collectMerchantBalances()
        applyDatedChanges()
        completeUndeclaredEntitlements()
        finishEndedEntitlements()
        for ((id, amount) in pendingCash) if (amount.known.signum() != 0 || !amount.complete) {
            val payment = cash.getValue(id)
            entries.add(LedgerCostEntry(id, payment.subscription, payment.on, amount, AllocationTargetKind.UNALLOCATED))
        }
        validateConservation()
        return CompiledLedger(projection.state, projection.subscriptions.toMap(), projection.categories.toMap(), projection.plans.toMap(),
            exchange, projection.timezone, projection.settings.toMap(), projection.templates.toMap(), projection.icons.toMap(), timelines, cash.toMap(), refunds.toMap(), allocations.toList(),
            costs.toList(), entries.toList(), upgrades.toList(), merchantBalances.toMap(), projection.diagnostics.toList(),
            projection.serviceTemplates.toMap(), projection.budgets.toMap())
    }

    private fun collectCash() {
        for (fact in facts) {
            val payment = fact.payload as? LedgerEventPayload.CashPay ?: continue
            val amount = exchange.value(fact.id, payment.amount, payment.booking)
            cash[fact.id] = LedgerCash(fact.id, projection.cashOwner(fact.id, payment.subscription), payment.bundle,
                payment.on.day.toEpochDay(), payment.amount, amount, payment.source)
            pendingCash[fact.id] = amount
        }
        val usedPrincipal = mutableMapOf<LedgerId, BigDecimal>()
        val records = facts.mapNotNull { fact -> (fact.payload as? LedgerEventPayload.CashRefund)?.let { fact.id to it } }
        for ((id, refund) in records) {
            val payment = requireNotNull(cash[refund.payment]) { "退款引用的付款不存在" }
            require(refund.on.day.toEpochDay() >= payment.on) { "退款日期早于付款日期" }
            val amount = exchange.value(id, refund.amount, refund.booking)
            val original = payment.original as? RecordedAmount.Known
            val returned = refund.amount as? RecordedAmount.Known
            val principal = refund.principalReduction?.number ?: returned?.takeIf { original?.currency == it.currency }?.value?.number
            val principalValue = if (original != null && principal != null) {
                val before = usedPrincipal.getOrDefault(payment.id, BigDecimal.ZERO)
                val used = before + principal
                require(used <= original.value.number) { "累计退款本金超过原付款" }
                usedPrincipal[payment.id] = used
                principalPortion(payment.value, original.value.number, before, used)
            } else {
                require(original == null || returned == null || original.currency == returned.currency) { "跨币种退款需要确认原币本金" }
                LedgerValue.unknown(id, UnknownReason.PENDING)
            }
            val difference = amount - principalValue
            if (difference.complete && difference.known.signum() != 0) {
                require(refund.confirmedExchangeDifference?.number?.compareTo(difference.known) == 0) { "退款的汇兑差额需要确认" }
            }
            refunds[id] = LedgerRefund(id, refund.payment, refund.on.day.toEpochDay(), refund.amount, amount, principalValue,
                difference, refund.purpose, refund.entitlement)
        }
    }

    private fun validateConservation() {
        val declarations = timelines.values.mapNotNull { timeline -> timeline.definition.declaredAmount?.let { timeline.id to exchange.value(timeline.id, it) } }.toMap()
        val declared = declarations.values.totalValue()
        val paid = cash.values.map { it.value }.totalValue()
        val returned = refunds.values.filter { it.purpose != RefundPurpose.MERCHANT_BALANCE }.map { it.value }.totalValue()
        val funding = paid + declared - returned
        val amortized = costs.map { it.between(Long.MIN_VALUE, Long.MAX_VALUE) }.totalValue()
        val expenseKinds = setOf(AllocationTargetKind.LIFETIME, AllocationTargetKind.LOSS, AllocationTargetKind.REFUND_ADJUSTMENT,
            AllocationTargetKind.EXCHANGE_ADJUSTMENT, AllocationTargetKind.UNALLOCATED)
        val recognized = entries.filter { it.kind in expenseKinds }.map { it.value }.totalValue()
        val balances = merchantBalances.values.map { it.balance }.totalValue()
        val uses = amortized + recognized + balances
        if (funding.complete && uses.complete) require(funding.known.compareTo(uses.known) == 0) { "账本资金来源与对价分配不守恒" }
        else validateKnownFundingComponents(facts, cash.values, refunds.values, allocations, costs, entries.filter { it.kind in expenseKinds }, merchantBalances.values, declarations)
    }

    private fun collectDeclaredCosts() {
        for (timeline in timelines.values) {
            val amount = timeline.definition.declaredAmount ?: continue
            val value = exchange.value(timeline.id, amount)
            if (timeline.definition.unknownStart && timeline.plannedAmortization.isEmpty()) {
                val hold = projection.state.facts.getValue(timeline.id).payload as LedgerEventPayload.EntitlementHold
                if (amount is RecordedAmount.Known && (value.known.signum() != 0 || !value.complete)) {
                    entries.add(LedgerCostEntry(timeline.id, timeline.subscription, hold.registeredOn.day.toEpochDay(), value,
                        AllocationTargetKind.UNALLOCATED, timeline.id))
                }
            } else placeEntitlement(timeline.id, timeline.id, value, false)
        }
    }

    private fun allocateCash() {
        val assignments = facts.mapNotNull { fact -> (fact.payload as? LedgerEventPayload.AllocationAssign)?.let { fact.id to it } }
        val adjustments = facts.mapNotNull { fact -> (fact.payload as? LedgerEventPayload.AllocationAdjust)?.let { fact.id to it } }
            .groupBy { it.second.allocation }
        require(adjustments.keys.all { key -> assignments.any { it.first == key } }) { "调整引用的分配不存在" }
        for ((id, assignment) in assignments) {
            val payment = requireNotNull(cash[assignment.cash]) { "分配引用的付款不存在" }
            var destination = assignment.destination
            var amount = assignment.amount
            for ((_, adjustment) in adjustments[id].orEmpty()) {
                require(projection.matchesVersion(projection.state.facts[id]?.version, adjustment.expected)) { "分配依据已改变" }
                destination = adjustment.destination
                amount = adjustment.amount
            }
            val available = pendingCash.getValue(payment.id)
            val allocated = when (amount) {
                AllocationAmount.Full -> available
                is AllocationAmount.Fixed -> exchange.value(id, amount.amount, amount.booking)
            }
            allocate(id, payment, destination, allocated)
            if (amount == AllocationAmount.Full) pendingCash[payment.id] = LedgerValue.ZERO
        }
    }

    private fun allocate(id: LedgerId, payment: LedgerCash, destination: AllocationDestination, amount: LedgerValue,
        original: RecordedAmount.Known? = null) {
        val available = pendingCash.getValue(payment.id)
        if (available.complete && amount.complete) require(amount.known <= available.known) { "付款分配超过可用金额" }
        pendingCash[payment.id] = available - amount
        allocations.add(LedgerAllocation(id, payment.id, destination, amount, original))
        when (destination.kind) {
            AllocationTargetKind.ENTITLEMENT, AllocationTargetKind.LIFETIME -> {
                val target = requireNotNull(destination.reference) { "费用分配缺少权益" }
                val entitlement = requireNotNull(timelines[target]) { "费用分配引用的权益不存在" }
                require(entitlement.lifetime == (destination.kind == AllocationTargetKind.LIFETIME)) { "费用分配的权益类型不一致" }
                require(payment.subscription == null || payment.subscription == entitlement.subscription) { "付款与权益属于不同订阅" }
                placeEntitlement(target, payment.id, amount, false)
            }
            else -> entries.add(LedgerCostEntry(id, payment.subscription, payment.on, amount, destination.kind, destination.reference))
        }
    }

    private fun allocateBundles() {
        val defined = facts.mapNotNull { (it.payload as? BundleDefine)?.bundle }.toSet()
        for (member in facts.mapNotNull { it.payload as? BundleMember }) {
            require(member.bundle in defined) { "成员引用的联合会员不存在" }
            projection.subscription(member.subscription)
        }
        val purchases = facts.mapNotNull { fact -> (fact.payload as? BundlePurchase)?.let { fact.id to it } }
        require(purchases.map { it.second.purchase }.distinct().size == purchases.size && purchases.map { it.second.cash }.distinct().size == purchases.size) { "联合购买身份或付款重复" }
        val memberIds = purchases.flatMap { it.second.members }
        require(memberIds.distinct().size == memberIds.size) { "同一权益不能属于多个联合购买" }
        val rules = facts.mapNotNull { fact -> (fact.payload as? BundleAllocate)?.let { fact.id to it } }.groupBy { it.second.purchase }
        require(rules.keys.all { id -> purchases.any { it.second.purchase == id } }) { "联合会员分配引用的购买不存在" }
        for ((id, purchase) in purchases) {
            require(purchase.bundle in defined) { "联合购买引用的联合会员不存在" }
            val payment = requireNotNull(cash[purchase.cash]) { "联合购买缺少付款" }
            require(payment.bundle == purchase.bundle && payment.on == purchase.on.day.toEpochDay()) { "联合购买付款依据不一致" }
            require(purchase.members.all { it in timelines }) { "联合购买成员权益不存在" }
            val rule = rules[purchase.purchase]?.lastOrNull()
            if (rule == null) {
                for (member in purchase.members) placeEntitlement(member, payment.id, LedgerValue.unknown(id, UnknownReason.ALLOCATION), false)
                continue
            }
            val (ruleId, allocation) = rule
            require(allocation.members.map { it.entitlement }.toSet() == purchase.members.toSet()) { "联合会员分配与购买成员不一致" }
            val fixed = allocation.members.filter { it.fixed != null || it.gifted }
            val automatic = allocation.members.filter { it.fixed == null && !it.gifted }
            val originalPayment = payment.original as? RecordedAmount.Known
            var originalRemaining = originalPayment?.value?.number
            val fixedShares = fixed.associate { member ->
                val share = member.fixed ?: originalPayment?.copy(value = DecimalValue("0"))
                require(share == null || originalPayment == null || share.currency == originalPayment.currency) { "手填分摊必须使用购买原币" }
                if (originalRemaining != null && share != null) {
                    val balance = requireNotNull(originalRemaining) - share.value.number
                    require(balance.signum() >= 0) { "手填分摊超过购买原币总额" }
                    originalRemaining = balance
                }
                member.entitlement to share
            }
            val canonicalFixed = if (originalPayment != null && payment.value.complete && originalPayment.value.number.signum() > 0) {
                require(purchase.purchase !in fixedShares) { "购买标识与成员权益重复" }
                apportion(payment.value.known, fixedShares.mapValues { requireNotNull(it.value).value.number } +
                    (purchase.purchase to requireNotNull(originalRemaining)), maxOf(2, payment.value.known.stripTrailingZeros().scale()))
            } else emptyMap()
            for (member in fixed) {
                val share = fixedShares[member.entitlement]
                val value = when {
                    share == null || share.value.number.signum() == 0 -> LedgerValue.ZERO
                    member.entitlement in canonicalFixed -> LedgerValue(canonicalFixed.getValue(member.entitlement))
                    originalPayment != null -> originalShare(payment, share.value.number)
                    else -> exchange.value(ruleId, share)
                }
                allocate(ruleId, payment, target(member.entitlement), value, share)
            }
            val weights = automatic.associate { member -> member.entitlement to if (allocation.method == BundleAllocationMethod.EQUAL) BigDecimal.ONE
                else member.weight?.number ?: standardWeight(member) }
            val available = pendingCash.getValue(payment.id)
            val completeWeights = weights.values.all { it != null } && weights.values.filterNotNull().sumOf { it }.signum() > 0
            if (originalRemaining?.signum() == 0 || available.complete && available.known.signum() == 0 && originalPayment == null) {
                automatic.forEach { allocate(ruleId, payment, target(it.entitlement), LedgerValue.ZERO, originalPayment?.copy(value = DecimalValue("0"))) }
            } else if (completeWeights && automatic.isNotEmpty() && originalRemaining != null && originalPayment != null) {
                val originals = apportion(requireNotNull(originalRemaining), weights.mapValues { requireNotNull(it.value) }, currencyFractionDigits(originalPayment.currency.value))
                val shares = if (available.complete) apportion(available.known, originals, maxOf(2, available.known.stripTrailingZeros().scale())) else emptyMap()
                automatic.forEach { member ->
                    val original = originalPayment.copy(value = DecimalValue(originals.getValue(member.entitlement).stripTrailingZeros().toPlainString()))
                    val value = if (available.complete) LedgerValue(shares.getValue(member.entitlement))
                        else if (original.value.number.signum() == 0) LedgerValue.ZERO else LedgerValue(BigDecimal.ZERO, available.unknown)
                    allocate(ruleId, payment, target(member.entitlement), value, original)
                }
                pendingCash[payment.id] = LedgerValue.ZERO
            } else {
                require(!allocation.frozen || automatic.isEmpty()) { "已冻结的联合购买缺少完整分摊依据" }
                automatic.forEach { placeEntitlement(it.entitlement, payment.id, LedgerValue.unknown(ruleId, UnknownReason.ALLOCATION), false) }
            }
        }
    }

    private fun originalShare(payment: LedgerCash, original: BigDecimal): LedgerValue {
        val amount = (payment.original as RecordedAmount.Known).value.number
        require(original.signum() >= 0 && original <= amount) { "分摊份额超出原币付款" }
        return if (amount.signum() == 0) LedgerValue.ZERO else LedgerValue(payment.value.known.multiply(original).divide(amount, 18, RoundingMode.HALF_UP), payment.value.unknown)
    }

    private fun standardWeight(member: BundleAllocationMember): BigDecimal? {
        val priceId = member.price ?: return null
        val price = projection.state.facts[priceId]?.takeIf { it.active }?.payload as? LedgerEventPayload.PlanPrice ?: return null
        val timeline = timelines.getValue(member.entitlement)
        require(timeline.definition.plan == price.plan) { "联合会员权重引用的套餐价格不一致" }
        val value = exchange.value(priceId, price.amount, price.booking)
        if (!value.complete || timeline.lifetime) return null
        val days = timeline.plannedAmortization.sumOf { it.days }
        val startDate = LocalDate.ofEpochDay(timeline.definition.start)
        val periodDays = price.term.endFrom(startDate).toEpochDay() - timeline.definition.start
        return value.known.multiply(BigDecimal.valueOf(days)).divide(BigDecimal.valueOf(periodDays), 18, RoundingMode.HALF_UP)
    }

    private fun target(entitlement: LedgerId): AllocationDestination = AllocationDestination(
        if (timelines.getValue(entitlement).lifetime) AllocationTargetKind.LIFETIME else AllocationTargetKind.ENTITLEMENT, entitlement)

    private fun placeEntitlement(target: LedgerId, source: LedgerId, value: LedgerValue, transferred: Boolean) {
        val timeline = timelines.getValue(target)
        if (timeline.lifetime) {
            entries.add(LedgerCostEntry(source, timeline.subscription, timeline.definition.start, value, AllocationTargetKind.LIFETIME, target))
            return
        }
        val planned = timeline.plannedAmortization
        val extensionDays = dayCompensation[target]
        val selected = if (extensionDays == null) planned else {
            val days = planned.sumOf { it.days }
            require(extensionDays <= days) { "赠送时长超出目标权益期限" }
            if (transferred) planned.sliceDays(days - extensionDays, days) else planned.sliceDays(0, days - extensionDays)
        }
        if (selected.isEmpty()) {
            require(value.complete && value.known.signum() == 0) { "对价缺少可以分配的服务日" }
            return
        }
        val current = selected.flatMap { range -> timeline.amortizationDays.mapNotNull { range.intersection(it) } }
        costs.add(EntitlementCost(target, source, value, selected, current))
    }

    private fun applyDatedChanges() {
        val dated = facts.mapNotNull { fact ->
            val day = when (val event = fact.payload) {
                is LedgerEventPayload.CashRefund -> event.on.day.toEpochDay()
                is LedgerEventPayload.EntitlementChange -> event.on.day.toEpochDay()
                is LedgerEventPayload.AllocationTransfer -> event.on.day.toEpochDay()
                is MerchantSpend -> event.on.day.toEpochDay()
                is MerchantWithdraw -> event.on.day.toEpochDay()
                is MerchantExpire -> event.on.day.toEpochDay()
                else -> null
            }
            day?.let { it to fact }
        }.sortedWith(compareBy({ it.first }, {
            when (it.second.payload) {
                is LedgerEventPayload.CashRefund -> 0
                is MerchantSpend, is MerchantWithdraw -> 1
                is MerchantExpire -> 3
                else -> 2
            }
        }))
        for ((day, fact) in dated) {
            when (val payload = fact.payload) {
                is LedgerEventPayload.EntitlementChange -> applyUpgrade(fact.id, day, payload)
                is LedgerEventPayload.CashRefund -> applyRefund(refunds.getValue(fact.id))
                is LedgerEventPayload.AllocationTransfer -> applyTransfer(fact.id, day, payload)
                is MerchantSpend -> spendMerchantBalance(fact.id, payload)
                is MerchantWithdraw -> withdrawMerchantBalance(fact.id, payload)
                is MerchantExpire -> expireMerchantBalance(fact.id, payload)
                else -> Unit
            }
        }
    }

    private val settledEnds = mutableSetOf<LedgerId>()

    private fun collectMerchantBalances() {
        val refundCredits = mutableSetOf<LedgerId>()
        for (fact in facts) {
            val credit = fact.payload as? MerchantCredit ?: continue
            val owner = projection.creditOwner(fact.id, credit.subscription)
            val value = exchange.value(fact.id, credit.amount, credit.booking)
            val cost = when (credit.source) {
                CreditSource.GIFT -> LedgerValue.ZERO
                CreditSource.PREDEPOSIT -> {
                    val payment = requireNotNull(credit.reference?.let(cash::get)) { "预存余额缺少现金付款" }
                    require(payment.subscription == owner && payment.source == CashSource.PREDEPOSIT && payment.on <= credit.on.day.toEpochDay()) { "预存余额付款依据无效" }
                    val allocated = allocations.filter { it.cash == payment.id && it.destination.kind == AllocationTargetKind.MERCHANT_BALANCE && it.destination.reference == fact.id }
                    if (allocated.isEmpty()) {
                        val available = pendingCash.getValue(payment.id)
                        require(!value.complete || !available.complete || value.known <= available.known) { "预存余额超过付款金额" }
                        pendingCash[payment.id] = available - value
                        allocations.add(LedgerAllocation(fact.id, payment.id, AllocationDestination(AllocationTargetKind.MERCHANT_BALANCE, fact.id), value))
                    } else {
                        require(allocated.map { it.amount }.totalValue().known.compareTo(value.known) == 0) { "预存余额分配金额不一致" }
                    }
                    value
                }
                CreditSource.REFUND -> {
                    val refund = requireNotNull(credit.reference?.let(refunds::get)) { "退款余额缺少退款依据" }
                    require(refund.purpose == RefundPurpose.MERCHANT_BALANCE && refund.on <= credit.on.day.toEpochDay()) { "退款余额来源无效" }
                    require(!refund.principal.complete || !value.complete || refund.principal.known.compareTo(value.known) == 0) { "退款余额与退款本金不一致" }
                    require(refundCredits.add(refund.id)) { "同一退款不能重复登记余额" }
                    require(!refund.exchangeDifference.complete || refund.exchangeDifference.known.signum() == 0) { "退款转余额需要确认相同的本金与余额价值" }
                    value
                }
            }
            merchantBalances[fact.id] = LedgerMerchantBalance(fact.id, owner, credit.on.day.toEpochDay(),
                credit.expires?.day?.toEpochDay(), credit.source, credit.amount, cost,
                (credit.amount as? RecordedAmount.Known)?.takeIf { credit.source == CreditSource.GIFT })
        }
        require(refunds.values.filter { it.purpose == RefundPurpose.MERCHANT_BALANCE }.all { it.id in refundCredits }) { "退款缺少对应的商户余额" }
    }

    private fun spendMerchantBalance(id: LedgerId, spend: MerchantSpend) {
        val credit = requireNotNull(merchantBalances[spend.credit]) { "找不到商户余额批次" }
        val day = spend.on.day.toEpochDay()
        require(day >= credit.on && (credit.expires == null || day < credit.expires)) { "余额使用日期超出有效期" }
        require(timelines[spend.entitlement]?.subscription == credit.subscription) { "商户余额与权益属于不同订阅" }
        if (credit.source == CreditSource.GIFT) {
            val gift = credit.giftRemaining
            val spent = spend.amount as? RecordedAmount.Known
            require(gift != null && spent != null && gift.currency == spent.currency) { "赠金权益需要确认同币种已使用金额" }
            require(spent.value.number <= gift.value.number) { "赠金使用超过余额" }
            val remaining = gift.copy(value = DecimalValue((gift.value.number - spent.value.number).stripTrailingZeros().toPlainString()))
            merchantBalances[credit.id] = credit.copy(giftRemaining = remaining, remainingOriginal = remaining)
            placeEntitlement(spend.entitlement, id, LedgerValue.ZERO, false)
        } else {
            val spent = spend.amount as? RecordedAmount.Known
            val original = credit.remainingOriginal
            val value = if (original != null) {
                require(spent != null && spent.currency == original.currency) { "余额消费须确认原余额币种和金额" }
                consumeCredit(credit, spent.value.number)
            } else {
                val unavailable = exchange.value(id, spend.amount, spend.booking)
                require(!unavailable.complete || !credit.balance.complete || unavailable.known <= credit.balance.known) { "消费超过商户余额" }
                merchantBalances[credit.id] = credit.copy(balance = credit.balance - unavailable)
                unavailable
            }
            placeEntitlement(spend.entitlement, id, value, false)
        }
    }

    private fun consumeCredit(credit: LedgerMerchantBalance, principal: BigDecimal): LedgerValue {
        val original = credit.original as? RecordedAmount.Known ?: error("余额本金尚未确认")
        val remaining = requireNotNull(credit.remainingOriginal)
        require(principal.signum() >= 0 && principal <= remaining.value.number) { "消费超过商户余额" }
        val used = original.value.number - remaining.value.number
        val value = principalPortion(credit.principal, original.value.number, used, used + principal)
        val remainingAmount = remaining.value.number - principal
        merchantBalances[credit.id] = credit.copy(balance = if (remainingAmount.signum() == 0) LedgerValue.ZERO else credit.balance - value,
            remainingOriginal = remaining.copy(value = DecimalValue(remainingAmount.stripTrailingZeros().toPlainString())))
        return value
    }

    private fun withdrawMerchantBalance(id: LedgerId, withdraw: MerchantWithdraw) {
        val credit = requireNotNull(merchantBalances[withdraw.credit]) { "找不到商户余额批次" }
        require(credit.source != CreditSource.GIFT) { "商户赠金不能登记现金提取" }
        val day = withdraw.on.day.toEpochDay()
        require(day >= credit.on && (credit.expires == null || day < credit.expires)) { "余额提取日期超出有效期" }
        val original = requireNotNull(credit.remainingOriginal) { "请先确认原余额本金" }
        val returned = withdraw.amount as? RecordedAmount.Known
        val principal = withdraw.principalReduction?.number ?: returned?.takeIf { it.currency == original.currency }?.value?.number
        val value = exchange.value(id, withdraw.amount, withdraw.booking)
        val withdrawn = consumeCredit(credit, requireNotNull(principal) { "余额提取须确认原币本金" })
        val difference = value - withdrawn
        if (difference.complete && difference.known.signum() != 0) require(withdraw.confirmedExchangeDifference?.number?.compareTo(difference.known) == 0) { "余额提取汇兑差额需要确认" }
        val source = projection.state.facts.getValue(credit.id).payload as MerchantCredit
        val payment = if (credit.source == CreditSource.PREDEPOSIT) requireNotNull(source.reference)
            else refunds.getValue(requireNotNull(source.reference)).payment
        refunds[id] = LedgerRefund(id, payment, day, withdraw.amount, value, withdrawn, difference, RefundPurpose.MERCHANT_WITHDRAWAL, null, credit.subscription)
        if (difference.known.signum() != 0 || !difference.complete) entries.add(LedgerCostEntry(id, credit.subscription, day,
            LedgerValue.ZERO - difference, AllocationTargetKind.EXCHANGE_ADJUSTMENT))
    }

    private val expiredCredits = mutableSetOf<LedgerId>()

    private fun expireMerchantBalance(id: LedgerId, expire: MerchantExpire) {
        val credit = requireNotNull(merchantBalances[expire.credit]) { "找不到商户余额批次" }
        require(expiredCredits.add(credit.id)) { "商户余额已确认过期" }
        val day = expire.on.day.toEpochDay()
        require(credit.expires != null && day >= credit.expires) { "商户余额尚未到期" }
        if (credit.source != CreditSource.GIFT) entries.add(LedgerCostEntry(id, credit.subscription, day, credit.balance, AllocationTargetKind.LOSS))
        merchantBalances[credit.id] = credit.copy(balance = LedgerValue.ZERO, giftRemaining = credit.giftRemaining?.copy(value = DecimalValue("0")),
            remainingOriginal = credit.remainingOriginal?.copy(value = DecimalValue("0")))
    }

    private fun applyTransfer(id: LedgerId, day: Long, transfer: LedgerEventPayload.AllocationTransfer) {
        require(transfer.entitlement in timelines && settledEnds.add(transfer.entitlement)) { "转出权益不存在或已交回" }
        val source = timelines.getValue(transfer.entitlement)
        require(source.actualEnd == day) { "转出权益结束日与分配日期不一致" }
        val available = remaining(transfer.entitlement, day)
        val value = exchange.value(id, transfer.amount, transfer.booking)
        require(!available.complete || !value.complete || value.known <= available.known) { "转出金额超过权益余值" }
        val target = transfer.destination
        if (target.kind == AllocationTargetKind.ENTITLEMENT || target.kind == AllocationTargetKind.LIFETIME) {
            placeEntitlement(requireNotNull(target.reference), id, value, true)
        } else entries.add(LedgerCostEntry(id, source.subscription, day, value, target.kind, target.reference))
        val loss = available - value
        if (loss.known.signum() != 0 || !loss.complete) entries.add(LedgerCostEntry(id, source.subscription, day, loss, AllocationTargetKind.LOSS, source.id))
    }

    private fun completeUndeclaredEntitlements() {
        val assigned = costs.map { it.entitlement }.toSet() + entries.mapNotNull { it.entitlement }
        for (timeline in timelines.values) {
            if (timeline.id !in assigned && (timeline.lifetime || timeline.plannedAmortization.isNotEmpty())) {
                placeEntitlement(timeline.id, timeline.id, LedgerValue.unknown(timeline.id, UnknownReason.USER), false)
            }
        }
    }

    private fun applyUpgrade(id: LedgerId, day: Long, change: LedgerEventPayload.EntitlementChange) {
        val target = timelines.getValue(change.target)
        val remainders = change.sources.associateWith { source ->
            require(settledEnds.add(source)) { "同一权益不能重复折算" }
            remaining(source, day)
        }
        val oldTotal = remainders.values.totalValue()
        val merchant = when (val credit = change.compensation) {
            UpgradeCompensation.None -> LedgerValue.ZERO
            is UpgradeCompensation.MoneyCredit -> exchange.value(id, credit.amount, credit.booking)
            is UpgradeCompensation.DaysCredit -> if (credit.confirmedValue != null) exchange.value(id, credit.confirmedValue, credit.booking)
                else dayCredit(id, target, day, credit)
        }
        val assigned = change.sourceTransfers.associate { allocation -> allocation.source to exchange.value(id, allocation.amount, allocation.booking) }
        val assignedTotal = assigned.values.totalValue()
        require(!merchant.complete || !assignedTotal.complete || assignedTotal.known <= merchant.known) { "指定转入金额合计超过商户补偿金额" }
        var budget = merchant
        val sources = remainders.map { (source, remainder) ->
            val explicit = assigned[source]
            if (explicit?.complete == true && remainder.complete) require(explicit.known <= remainder.known) { "指定转入金额超过旧权益剩余成本" }
            val limit = explicit ?: budget
            val transferred = when {
                limit.complete && limit.known.signum() == 0 || remainder.complete && remainder.known.signum() == 0 -> LedgerValue.ZERO
                limit.complete && remainder.complete -> LedgerValue(minOf(remainder.known, limit.known))
                else -> LedgerValue(BigDecimal.ZERO, remainder.unknown + limit.unknown + UnknownValue(id, UnknownReason.COMPENSATION))
            }
            if (assigned.isEmpty()) budget = if (budget.complete && transferred.complete) budget - transferred
                else LedgerValue(BigDecimal.ZERO, budget.unknown + transferred.unknown)
            val loss = if (!transferred.complete) LedgerValue(BigDecimal.ZERO, remainder.unknown + transferred.unknown) else remainder - transferred
            LedgerUpgradeSource(source, remainder, transferred, loss)
        }
        val transfer = sources.map { it.transferred }.totalValue()
        val loss = sources.map { it.loss }.totalValue()
        val discount = if (merchant.complete && transfer.complete) LedgerValue(maxOf(BigDecimal.ZERO, merchant.known - transfer.known))
            else LedgerValue(BigDecimal.ZERO, merchant.unknown + transfer.unknown)
        placeEntitlement(change.target, id, transfer, true)
        entries.add(LedgerCostEntry(id, target.subscription, day, loss, AllocationTargetKind.LOSS))
        upgrades.add(LedgerUpgrade(id, change.target, oldTotal, transfer, loss, discount, sources))
    }

    private fun dayCredit(id: LedgerId, timeline: EntitlementTimeline, day: Long, credit: UpgradeCompensation.DaysCredit): LedgerValue {
        val term = timeline.definition.period ?: return LedgerValue.unknown(id, UnknownReason.COMPENSATION)
        val reference = credit.referencePrice
        val value = if (reference != null) exchange.value(id, reference, credit.referenceBooking) else {
            val price = prices.priceOn(timeline.definition.plan, term, day) ?: return LedgerValue.unknown(id, UnknownReason.COMPENSATION)
            exchange.value(price.fact.id, price.price.amount, price.price.booking)
        }
        val start = LocalDate.ofEpochDay(timeline.definition.start)
        val nominalDays = term.endFrom(start, timeline.definition.anchor).toEpochDay() - timeline.definition.start
        return LedgerValue(value.known.multiply(BigDecimal.valueOf(credit.days.toLong())).divide(BigDecimal.valueOf(nominalDays), 18, RoundingMode.HALF_UP), value.unknown)
    }

    private fun remaining(entitlement: LedgerId, day: Long): LedgerValue {
        val timeline = timelines.getValue(entitlement)
        return if (timeline.lifetime) entries.filter { it.entitlement == entitlement && it.kind == AllocationTargetKind.LIFETIME }.map { it.value }.totalValue()
        else costs.filter { it.entitlement == entitlement }.map { it.remaining(day) }.totalValue()
    }

    private val memberRefundPrincipal = mutableMapOf<Pair<LedgerId, LedgerId>, BigDecimal>()

    private fun applyRefund(refund: LedgerRefund) {
        val payment = cash.getValue(refund.payment)
        val candidates = allocations.filter { it.cash == refund.payment }.mapNotNull { it.destination.reference?.takeIf(timelines::containsKey) }.distinct()
        val entitlement = refund.entitlement ?: candidates.singleOrNull()
        require(entitlement == null || entitlement in candidates) { "退款对应的权益与原付款分配不一致" }
        if (entitlement != null && payment.bundle != null) {
            val source = projection.state.facts.getValue(refund.id).payload as LedgerEventPayload.CashRefund
            val original = payment.original as? RecordedAmount.Known
            val returned = source.amount as? RecordedAmount.Known
            val principal = source.principalReduction?.number ?: returned?.takeIf { it.currency == original?.currency }?.value?.number
            val allocated = allocations.filter { it.cash == payment.id && it.destination.reference == entitlement }.mapNotNull { it.original }
            if (principal != null && allocated.isNotEmpty() && allocated.all { it.currency == original?.currency }) {
                val key = payment.id to entitlement
                val total = memberRefundPrincipal.getOrDefault(key, BigDecimal.ZERO) + principal
                require(total <= allocated.sumOf { it.value.number }) { "成员累计退款本金超过原始分摊份额" }
                memberRefundPrincipal[key] = total
            }
        }
        val subscription = entitlement?.let { timelines.getValue(it).subscription } ?: payment.subscription
        var unadjusted = refund.principal
        if (entitlement == null && unadjusted.complete) {
            val pending = pendingCash.getValue(payment.id)
            if (pending.complete && pending.known.signum() > 0) {
                val reduction = LedgerValue(minOf(unadjusted.known, pending.known))
                pendingCash[payment.id] = pending - reduction
                unadjusted -= reduction
            }
        }
        if (entitlement != null && entitlement !in settledEnds && refund.purpose != RefundPurpose.PAST_SERVICE) {
            val timeline = timelines.getValue(entitlement)
            val basisDay = if (refund.purpose == RefundPurpose.EARLY_END) requireNotNull(timeline.actualEnd) { "提前终止退款须确认权益结束" } else refund.on
            if (timeline.lifetime) {
                entries.add(LedgerCostEntry(refund.id, subscription, refund.on, LedgerValue.ZERO - refund.principal, AllocationTargetKind.LIFETIME, entitlement))
                unadjusted = LedgerValue.ZERO
            } else {
                val selected = costs.filter { it.entitlement == entitlement && it.source == refund.payment && !it.retired }
                val replacements = mutableListOf<EntitlementCost>()
                for (cost in selected) {
                    if (!unadjusted.complete || !cost.amount.complete) continue
                    val future = cost.remaining(basisDay)
                    if (future.known.signum() <= 0) continue
                    val reduction = minOf(future.known, unadjusted.known)
                    val before = cost.currentDays.mapNotNull { it.intersection(DayRange(Long.MIN_VALUE, basisDay)) }
                    val after = cost.plannedDays.mapNotNull { it.intersection(DayRange(basisDay, Long.MAX_VALUE)) }
                    replacements.add(cost.copy(currentDays = before, retired = true))
                    if (after.isNotEmpty()) {
                        val effectiveAfter = cost.currentDays.mapNotNull { it.intersection(DayRange(basisDay, Long.MAX_VALUE)) }
                        replacements.add(EntitlementCost(entitlement, refund.payment, LedgerValue(future.known - reduction), after, effectiveAfter))
                    }
                    costs.remove(cost)
                    unadjusted -= LedgerValue(reduction)
                    if (unadjusted.known.signum() == 0) break
                }
                costs.addAll(replacements)
            }
        }
        if (unadjusted.known.signum() != 0 || !unadjusted.complete) {
            entries.add(LedgerCostEntry(refund.id, subscription, refund.on, LedgerValue.ZERO - unadjusted, AllocationTargetKind.REFUND_ADJUSTMENT, entitlement))
        }
        if (refund.exchangeDifference.known.signum() != 0 || !refund.exchangeDifference.complete) {
            entries.add(LedgerCostEntry(refund.id, subscription, refund.on, LedgerValue.ZERO - refund.exchangeDifference, AllocationTargetKind.EXCHANGE_ADJUSTMENT))
        }
    }

    private fun finishEndedEntitlements() {
        val endDates = facts.mapNotNull { fact -> (fact.payload as? LedgerEventPayload.EntitlementEnd)?.let { it.entitlement to it.on.day.toEpochDay() } }.toMap()
        for (timeline in timelines.values) {
            val end = timeline.actualEnd ?: continue
            val planned = timeline.plannedEnd ?: continue
            if (end >= planned || timeline.lifetime || timeline.id in settledEnds) continue
            val lost = remaining(timeline.id, end)
            entries.add(LedgerCostEntry(timeline.id, timeline.subscription, endDates[timeline.id] ?: end, lost, AllocationTargetKind.LOSS, timeline.id))
        }
    }
}

private fun List<DayRange>.sliceDays(from: Long, to: Long): List<DayRange> {
    var offset = 0L
    val result = mutableListOf<DayRange>()
    for (range in this) {
        val first = maxOf(0, from - offset)
        val last = minOf(range.days, to - offset)
        if (first < last) result.add(DayRange(range.start + first, range.start + last))
        offset += range.days
    }
    return result
}

private fun apportion(amount: BigDecimal, weights: Map<LedgerId, BigDecimal>, minimumScale: Int): Map<LedgerId, BigDecimal> {
    require(amount.signum() >= 0 && weights.values.all { it.signum() >= 0 }) { "分配金额或权重无效" }
    val scale = maxOf(minimumScale, amount.stripTrailingZeros().scale())
    val total = weights.values.sumOf { it }
    require(total.signum() > 0) { "分配权重总和需要大于零" }
    val units = amount.movePointRight(scale).toBigIntegerExact()
    val partial = weights.mapValues { (_, weight) -> BigDecimal(units).multiply(weight).divide(total, 0, RoundingMode.DOWN).toBigIntegerExact() }
    val remainingUnits = units - partial.values.fold(java.math.BigInteger.ZERO, java.math.BigInteger::add)
    require(remainingUnits.signum() >= 0 && remainingUnits <= java.math.BigInteger.valueOf(weights.size.toLong())) { "分配尾差超出有效范围" }
    val remaining = remainingUnits.toInt()
    val winners = weights.keys.sortedWith(compareByDescending<LedgerId> { key -> BigDecimal(units).multiply(weights.getValue(key)) - BigDecimal(partial.getValue(key)).multiply(total) }.thenBy { it.value }).take(remaining).toSet()
    return partial.mapValues { (key, share) -> BigDecimal(share + if (key in winners) java.math.BigInteger.ONE else java.math.BigInteger.ZERO, scale) }
}
