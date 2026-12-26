package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.AllocationRule
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundleReceipt
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.CashIssue
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.Rate
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionIcon
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.UpgradeCompensationMethod
import icu.gxb.subtrace.domain.withCategoryIdentities
import icu.gxb.subtrace.platform.newId
import java.time.LocalDate
import java.time.OffsetDateTime

/** 将现有表单产生的业务变更翻译为领域事件。视图数据仅用于生成此次操作。 */
internal class ScreenEventPlanner(private val ledger: CompiledLedger, private val on: LocalDate, private val recordedAt: OffsetDateTime) {
    private val facts = ledger.facts.activeFacts.toList()
    private val screen = ScreenLedgerProjection(ledger, on.toEpochDay()).state()
    private val events = mutableListOf<FactEvent>()
    private val voided = mutableSetOf<LedgerId>()
    private val plans = ledger.plans.toMutableMap()
    private val quotes = facts.mapNotNull { fact -> (fact.payload as? LedgerEventPayload.FxQuote)?.let { fact.id to it } }.toMutableList()
    private val switches = facts.mapNotNull { fact -> (fact.payload as? LedgerEventPayload.FxSwitch)?.let { fact.id to icu.gxb.subtrace.domain.CurrencySwitch(it.to.value, it.oldUnitsPerNew.value) } }.toMutableList()
    private val previousPrices = ledger.facts.effectivePlanPrices()
    private val queries by lazy { LedgerQueries(ledger) }

    fun planPriceChange(plan: LedgerId, effectiveDay: Long, term: BillingPeriod, original: RecordedAmount, value: Money?): List<FactEvent> {
        require(plan in plans) { "找不到套餐" }
        require(value == null || original == amount(value)) { "标准价与入账金额不一致" }
        appendPrice(LedgerEventPayload.PlanPrice(plan, date(effectiveDay), original, term, value?.let(::booking)))
        return events.toList()
    }

    fun command(command: LedgerCommand): List<FactEvent> {
        val subscription = requireNotNull(screen.subscriptions[command.subscription.value]) { "找不到订阅" }
        when (command) {
            is LedgerCommand.RegisterService -> registerService(subscription, command)
            is LedgerCommand.Pause -> {
                val timeline = ownedEntitlement(command.subscription, command.entitlement)
                add(LedgerEventPayload.EntitlementPause(timeline.id, date(command.start), date(command.end), command.mode))
                if (command.shiftFollowing && command.mode == PauseMode.EXTEND && !timeline.lifetime) shiftFollowing(timeline, command.end - command.start)
            }
            is LedgerCommand.Resume -> {
                val fact = requireNotNull(ledger.facts.facts[command.pause]?.takeIf { it.active }) { "找不到暂停记录" }
                val pause = fact.payload as? LedgerEventPayload.EntitlementPause ?: error("所选记录不是暂停权益")
                val timeline = ownedEntitlement(command.subscription, pause.entitlement)
                require(command.day <= on.toEpochDay()) { "请填写实际恢复日期" }
                val previousResume = current { it is LedgerEventPayload.EntitlementResume && it.pause == command.pause }
                val previousEnd = (previousResume?.payload as? LedgerEventPayload.EntitlementResume)?.on?.day?.toEpochDay() ?: pause.end.day.toEpochDay()
                replace(previousResume, LedgerEventPayload.EntitlementResume(fact.id, fact.version, date(command.day)))
                if (command.shiftFollowing && pause.mode == PauseMode.EXTEND && !timeline.lifetime) shiftFollowing(timeline, command.day - previousEnd)
            }
            is LedgerCommand.End -> {
                val timeline = ownedEntitlement(command.subscription, command.entitlement)
                val fact = ledger.facts.facts.getValue(timeline.id)
                require(command.day <= on.toEpochDay()) { "请填写实际权益结束日期" }
                replace(current { it is LedgerEventPayload.EntitlementEnd && it.entitlement == timeline.id },
                    LedgerEventPayload.EntitlementEnd(timeline.id, fact.version, date(command.day)))
            }
            is LedgerCommand.SchedulePlan -> {
                require(command.day >= on.toEpochDay()) { "计划变更须在今日或以后生效" }
                val plan = planFor(subscription, command.planName.trim().takeUnless { it == subscription.name })
                add(LedgerEventPayload.PlanSchedule(command.subscription, plan, date(command.day), command.term, anchor(command.day, command.term)))
            }
            is LedgerCommand.Renewal -> {
                val change = if (command.enabled) LedgerEventPayload.RenewalResume(command.subscription, date(command.day))
                    else LedgerEventPayload.RenewalCancel(command.subscription, date(command.day))
                add(change)
            }
            is LedgerCommand.MergeSubscriptions -> mergeSubscriptions(subscription, command)
            is LedgerCommand.SplitSubscription -> splitSubscription(subscription, command)
            is LedgerCommand.CorrectCash -> correctCash(command)
            is LedgerCommand.Refund -> registerRefund(command)
            is LedgerCommand.AddCredit -> addCredit(command)
            is LedgerCommand.SpendCredit -> {
                ownedCredit(command.subscription, command.credit)
                ownedEntitlement(command.subscription, command.entitlement)
                requireActualDay(command.amount.paidDay)
                add(MerchantSpend(command.credit, command.entitlement, date(command.amount.paidDay), command.amount.original, command.amount.booked?.let(::booking)))
            }
            is LedgerCommand.WithdrawCredit -> withdrawCredit(command)
            is LedgerCommand.ExpireCredit -> {
                ownedCredit(command.subscription, command.credit)
                requireActualDay(command.day)
                replace(current { it is MerchantExpire && it.credit == command.credit }, MerchantExpire(command.credit, date(command.day)))
            }
        }
        return events.toList()
    }

    private fun mergeSubscriptions(source: Subscription, command: LedgerCommand.MergeSubscriptions) {
        requireActualDay(command.day)
        val target = requireNotNull(screen.subscriptions[command.target.value]) { "找不到目标订阅" }
        require(source.id != target.id) { "请选择另一项订阅" }
        val entitlements = ledger.entitlements.values.filter { it.subscription == command.subscription }.map { it.id }
        val cash = ledger.cash.values.filter { it.subscription == command.subscription }.map { it.id }
        val credits = ledger.merchantBalances.values.filter { it.subscription == command.subscription }.map { it.id }
        for (purchase in facts.mapNotNull { it.payload as? BundlePurchase }) {
            val owners = purchase.members.map { ledger.entitlements.getValue(it).subscription }
            require(command.subscription !in owners || command.target !in owners) { "两项订阅属于同一笔联合购买，请先确认成员分摊" }
        }
        val mappings = transferPlans(entitlements, target, copySchedules = false)
        if (command.useSourceCategory) {
            val targetRecord = ledger.subscriptions.getValue(command.target)
            val updated = targetRecord.profile.copy(category = source.categoryId?.let(::LedgerId))
            if (updated != targetRecord.profile) add(SubscriptionEdit(command.target, targetRecord.profileVersion, updated))
        }
        add(SubscriptionMerge(command.subscription, command.target, date(command.day), entitlements, cash, credits, mappings, (source.aliases + source.name).distinct()))
    }

    private fun splitSubscription(source: Subscription, command: LedgerCommand.SplitSubscription) {
        requireActualDay(command.day)
        require(command.target !in ledger.subscriptions && command.name.isNotBlank()) { "请提供新订阅名称及身份" }
        val entitlements = command.entitlements.toMutableSet()
        val cash = command.cash.toMutableSet()
        val credits = command.credits.toMutableSet()
        require(entitlements.isNotEmpty() || cash.isNotEmpty() || credits.isNotEmpty()) { "请选择要移交的记录" }
        val ownedCash = ledger.cash.values.filter { it.subscription == command.subscription }.mapTo(mutableSetOf()) { it.id }
        val ownedEntitlements = ledger.entitlements.values.filter { it.subscription == command.subscription }.mapTo(mutableSetOf()) { it.id }
        val ownedCredits = ledger.merchantBalances.values.filter { it.subscription == command.subscription }.mapTo(mutableSetOf()) { it.id }
        require(ownedEntitlements.containsAll(entitlements) && ownedCash.containsAll(cash) && ownedCredits.containsAll(credits)) { "所选记录属于其他订阅" }
        do {
            val previousCount = entitlements.size + cash.size + credits.size
            for (allocation in ledger.allocations) {
                val destination = allocation.destination.reference
                if (allocation.cash in ownedCash && destination in entitlements) cash.add(allocation.cash)
                if (allocation.cash in cash && destination in ownedEntitlements) entitlements.add(requireNotNull(destination))
            }
            for (fact in facts) when (val payload = fact.payload) {
                is LedgerEventPayload.EntitlementChange -> if (payload.target in entitlements || payload.sources.any { it in entitlements }) {
                    entitlements.add(payload.target); entitlements.addAll(payload.sources)
                }
                is LedgerEventPayload.AllocationTransfer -> if (payload.entitlement in entitlements || payload.destination.reference in entitlements) {
                    entitlements.add(payload.entitlement)
                    payload.destination.reference?.takeIf { it in ownedEntitlements }?.let(entitlements::add)
                }
                is MerchantSpend -> if (payload.credit in credits || payload.entitlement in entitlements) {
                    credits.add(payload.credit); entitlements.add(payload.entitlement)
                }
                is MerchantCredit -> {
                    val refund = payload.reference?.let(ledger.refunds::get)
                    val payment = if (payload.source == CreditSource.PREDEPOSIT) payload.reference else refund?.payment?.takeIf { it in ownedCash }
                    if (payment in cash || refund?.entitlement in entitlements || fact.id in credits) {
                        credits.add(fact.id)
                        payment?.let(cash::add)
                        refund?.entitlement?.let(entitlements::add)
                    }
                }
                else -> Unit
            }
        } while (previousCount != entitlements.size + cash.size + credits.size)
        require(ownedEntitlements.containsAll(entitlements) && ownedCash.containsAll(cash) && ownedCredits.containsAll(credits)) { "关联权益跨越其他订阅，无法同时移交" }
        val target = source.copy(id = command.target.value, name = command.name.trim(), status = SubscriptionStatus.ACTIVE,
            standardPrice = null, aliases = emptyList(), templateId = null, fieldValues = emptyMap(), merchant = null, account = null, url = null, note = "", icon = null, linkedPackage = null)
        saveSubscription(target, null)
        val mappings = transferPlans(entitlements.toList(), target, copySchedules = true)
        add(SubscriptionSplit(command.subscription, command.target, date(command.day), entitlements.toList(), cash.toList(), credits.toList(), mappings))
    }

    private fun transferPlans(entitlements: List<LedgerId>, target: Subscription, copySchedules: Boolean): Map<LedgerId, LedgerId> {
        val sources = entitlements.flatMap { id ->
            val definition = ledger.entitlements.getValue(id).definition
            listOfNotNull(definition.plan, definition.conversionPlan)
        }.distinct()
        return sources.associateWith { source ->
            val original = plans.getValue(source)
            val occupied = plans.values.filter { it.subscription.value == target.id }.mapTo(mutableSetOf()) { it.name }
            val baseName = if (original.name !in occupied) original.name else "${original.name}（${ledger.subscriptions.getValue(original.subscription).profile.name}）"
            var name = baseName
            var suffix = 2
            while (name in occupied) name = "$baseName $suffix".also { suffix++ }
            val plan = planFor(target, name)
            for (row in previousPrices.filter { it.price.plan == source }) add(row.price.copy(plan = plan))
            if (copySchedules) for (schedule in facts.mapNotNull { it.payload as? LedgerEventPayload.PlanSchedule }.filter { it.plan == source })
                add(schedule.copy(subscription = LedgerId(target.id), plan = plan))
            plan
        }
    }

    private fun ownedEntitlement(subscription: LedgerId, entitlement: LedgerId): EntitlementTimeline =
        requireNotNull(ledger.entitlements[entitlement]?.takeIf { it.subscription == subscription }) { "找不到所属权益" }

    private fun ownedCredit(subscription: LedgerId, credit: LedgerId): LedgerMerchantBalance =
        requireNotNull(ledger.merchantBalances[credit]?.takeIf { it.subscription == subscription }) { "找不到所属商户余额" }

    private fun requireActualDay(day: Long) = require(day <= on.toEpochDay()) { "实际资金日期不能晚于今日" }

    private fun draftValue(id: LedgerId, draft: CashDraft): LedgerValue = draft.booked?.let { LedgerValue(it.base.toBigDecimal()) }
        ?: ledger.exchange.value(id, draft.original)

    private fun correctCash(command: LedgerCommand.CorrectCash) {
        val cash = requireNotNull(ledger.cash[command.cash]?.takeIf { it.subscription == command.subscription }) { "找不到所属付款" }
        val fact = ledger.facts.facts.getValue(cash.id)
        val previous = fact.payload as LedgerEventPayload.CashPay
        val change = command.change
        requireActualDay(change.paidDay)
        replace(fact, previous.copy(on = date(change.paidDay), amount = change.original, booking = change.booked?.let(::booking),
            pendingReminder = change.pendingReminderDay?.let(::date)))
        for (credit in facts.filter { (it.payload as? MerchantCredit)?.reference == cash.id && (it.payload as MerchantCredit).source == CreditSource.PREDEPOSIT }) {
            val prior = credit.payload as MerchantCredit
            replace(credit, prior.copy(amount = change.original, booking = change.booked?.let(::booking),
                on = if (prior.on == previous.on) date(change.paidDay) else prior.on))
        }
    }

    private fun registerRefund(command: LedgerCommand.Refund) {
        val payment = requireNotNull(ledger.cash[command.payment]) { "找不到原付款" }
        val previousFact = ledger.facts.facts[command.refund]?.takeIf { it.active }
        val previous = previousFact?.payload as? LedgerEventPayload.CashRefund
        if (command.correcting) require(previous != null && previous.payment == command.payment && previous.purpose == command.purpose && previous.entitlement == command.entitlement) { "退款依据已改变，请重新打开资金明细" }
        else require(previousFact == null) { "退款身份已经登记" }
        val entitlement = command.entitlement?.let { ownedEntitlement(command.subscription, it) }
        require(payment.subscription == command.subscription || entitlement != null && ledger.allocations.any { it.cash == payment.id && it.destination.reference == entitlement.id }) {
            "退款与原付款的订阅归属不一致"
        }
        val draft = command.returned
        requireActualDay(draft.paidDay)
        val value = draftValue(command.refund, draft)
        val refundPrincipal = ledger.refundPrincipal(payment, draft.original, command.principalReduction, command.refund)
        val difference = value - refundPrincipal
        val confirmed = confirmedDifference(difference, command.confirmExchangeDifference)
        if (command.purpose == RefundPurpose.EARLY_END) {
            val target = requireNotNull(entitlement) { "请确认提前结束的权益" }
            val day = requireNotNull(command.actualEnd) { "请填写实际权益结束日" }
            requireActualDay(day)
            val fact = ledger.facts.facts.getValue(target.id)
            replace(current { it is LedgerEventPayload.EntitlementEnd && it.entitlement == target.id }, LedgerEventPayload.EntitlementEnd(target.id, fact.version, date(day)))
        }
        val evidence = draft.booked?.let(::booking)
        replace(previousFact, LedgerEventPayload.CashRefund(payment.id, date(draft.paidDay), draft.original, evidence,
            command.principalReduction, command.purpose, entitlement?.id, confirmed), command.refund)
        if (command.purpose == RefundPurpose.MERCHANT_BALANCE) {
            val oldCredit = current { it is MerchantCredit && it.reference == command.refund && it.source == CreditSource.REFUND }
            replace(oldCredit, MerchantCredit(command.subscription, draft.original, date(draft.paidDay), command.balanceExpiry?.let(::date),
                CreditSource.REFUND, command.refund, evidence))
        }
    }

    private fun confirmedDifference(difference: LedgerValue, confirmed: Boolean): DecimalValue? {
        if (!difference.complete || difference.known.signum() == 0) return null
        require(confirmed) { "请确认退款或提取的汇兑差额" }
        return DecimalValue(difference.known.stripTrailingZeros().toPlainString())
    }

    private fun addCredit(command: LedgerCommand.AddCredit) {
        val draft = command.amount
        requireActualDay(draft.paidDay)
        require(command.source != CreditSource.REFUND) { "退款余额须关联原付款" }
        require(command.source != CreditSource.GIFT || draft.original is RecordedAmount.Known) { "赠金须确认原币及金额" }
        val evidence = draft.booked?.let(::booking)
        val payment = if (command.source == CreditSource.PREDEPOSIT) add(LedgerEventPayload.CashPay(command.subscription, on = date(draft.paidDay),
            amount = draft.original, booking = evidence, source = CashSource.PREDEPOSIT, note = draft.note, pendingReminder = draft.pendingReminderDay?.let(::date))) else null
        add(MerchantCredit(command.subscription, draft.original, date(draft.paidDay), command.expiry?.let(::date), command.source, payment, evidence), command.credit)
    }

    private fun withdrawCredit(command: LedgerCommand.WithdrawCredit) {
        val credit = ownedCredit(command.subscription, command.credit)
        require(credit.source != CreditSource.GIFT) { "商户赠金不能登记现金提取" }
        val draft = command.amount
        requireActualDay(draft.paidDay)
        val withdrawn = ledger.withdrawPrincipal(credit, draft.original, command.principalReduction, draft.paidDay)
        val confirmed = confirmedDifference(draftValue(command.credit, draft) - withdrawn, command.confirmExchangeDifference)
        add(MerchantWithdraw(credit.id, date(draft.paidDay), draft.original, draft.booked?.let(::booking), command.principalReduction, confirmed))
    }

    private fun anchor(day: Long, term: BillingPeriod): CycleAnchor = LocalDate.ofEpochDay(day).let { start ->
        CycleAnchor(date(start), start.dayOfMonth, start.monthValue.takeIf { term.unit == PeriodUnit.YEAR }, start.dayOfMonth == start.lengthOfMonth())
    }

    private fun registerService(subscription: Subscription, command: LedgerCommand.RegisterService) {
        require(command.end > command.start) { "服务结束日期须晚于开始日期" }
        val plan = planFor(subscription, command.planName.trim().takeUnless { it.isEmpty() || it == subscription.name })
        val owner = command.subscription
        val zero = RecordedAmount.Known(DecimalValue("0"), ledger.exchange.initial.code)
        val previous = ledger.facts.facts[command.entitlement]?.takeIf { it.active }
        val oldAllocation = current { it is LedgerEventPayload.AllocationAssign && it.destination.reference == command.entitlement }
        val oldCash = (oldAllocation?.payload as? LedgerEventPayload.AllocationAssign)?.cash?.let(ledger.facts.facts::get)
        val otherFunding = ledger.costs.any { it.entitlement == command.entitlement && it.source != command.entitlement && it.source != oldCash?.id }
        val payload = when (command.kind) {
            ServiceRegistrationKind.TRIAL -> LedgerEventPayload.EntitlementTrial(owner, plan, date(command.start), date(command.end),
                convertsTo = command.convertsTo?.takeIf(String::isNotBlank)?.let { planFor(subscription, it.takeUnless { name -> name == subscription.name }) },
                firstChargeDate = command.firstChargeDay?.let(::date), firstCharge = command.firstCharge)
            ServiceRegistrationKind.GRACE -> LedgerEventPayload.EntitlementGrace(owner, plan, date(command.start), date(command.end),
                if (command.free || command.cash != null) zero else RecordedAmount.UserUnknown)
            else -> {
                val coverage = when (command.kind) {
                    ServiceRegistrationKind.ADDON -> CoverageKind.ADDON
                    ServiceRegistrationKind.PARALLEL -> CoverageKind.PARALLEL
                    else -> CoverageKind.PRIMARY
                }
                LedgerEventPayload.EntitlementGrant(owner, plan, EntitlementKind.FINITE, date(command.start), date(command.end),
                    command.term, command.term?.let { anchor(command.start, it) }, coverage,
                    declaredAmount = zero.takeIf { command.cash == null && command.free && !otherFunding })
            }
        }
        if (previous != null) ownedEntitlement(owner, command.entitlement)
        replace(previous, payload, command.entitlement)
        val cash = command.cash
        if (cash != null) {
            require(cash.paidDay <= on.toEpochDay()) { "实际付款日期不能晚于今日" }
            val paid = replace(oldCash, LedgerEventPayload.CashPay(owner, on = date(cash.paidDay), amount = cash.original,
                booking = cash.booked?.let(::booking), source = cash.source, note = cash.note, pendingReminder = cash.pendingReminderDay?.let(::date)))
            replace(oldAllocation, LedgerEventPayload.AllocationAssign(paid, AllocationDestination(AllocationTargetKind.ENTITLEMENT, command.entitlement), AllocationAmount.Full))
        } else if (previous != null) {
            void(oldAllocation)
            void(oldCash)
        }
        if (command.kind == ServiceRegistrationKind.SWITCH) {
            require(command.replaces.isNotEmpty()) { "请选择交回的旧权益" }
            command.replaces.forEach { ownedEntitlement(owner, it) }
            val replacement = LedgerEventPayload.EntitlementChange(command.replaces, command.entitlement, date(command.start), UpgradeCompensation.None)
            replace(current { it is LedgerEventPayload.EntitlementChange && it.target == command.entitlement }, replacement)
            command.term?.let { add(LedgerEventPayload.PlanSchedule(owner, plan, date(command.start), it, anchor(command.start, it))) }
        }
    }

    private fun shiftFollowing(timeline: EntitlementTimeline, days: Long) {
        if (days == 0L) return
        var nextDay = timeline.plannedEnd ?: return
        val following = ledger.entitlements.values.filter { it.subscription == timeline.subscription && it.id != timeline.id &&
            it.definition.coverage == CoverageKind.PRIMARY && it.definition.start >= nextDay }.sortedBy { it.definition.start }
        for (next in following) {
            if (next.definition.start != nextDay) break
            val fact = ledger.facts.facts.getValue(next.id)
            val payload = fact.payload as? LedgerEventPayload.EntitlementGrant ?: throw IllegalArgumentException("后续权益类型需要单独确认日期")
            require(next.actualEnd == next.plannedEnd && next.definition.end == next.plannedEnd) { "后续权益已有期限调整，请分别确认日期" }
            val end = payload.end?.day?.toEpochDay()
            replace(fact, payload.copy(start = date(next.definition.start + days), end = end?.let { date(it + days) }, adjustmentReason = "暂停权益后同步顺延"))
            nextDay = end ?: break
        }
    }

    private fun appendPrice(price: LedgerEventPayload.PlanPrice) {
        val previous = previousPrices.firstOrNull { it.price.plan == price.plan && it.price.term == price.term && it.price.from == price.from }
        if (previous?.price != price) add(price)
    }

    fun plan(requested: LedgerState): List<FactEvent> {
        val normalizedPayments = requested.payments.toMutableMap()
        for (payment in requested.payments.values) {
            val upgrade = payment.upgrade ?: continue
            val source = normalizedPayments[upgrade.sourcePaymentId] ?: continue
            val subscription = requested.subscriptions.getValue(source.subscriptionId)
            val previous = screen.payments[payment.id]?.upgrade
            val sourceNameEdited = source.planName != screen.payments[source.id]?.planName
            if (source.planName == null || previous != null && previous.previousPlan != upgrade.previousPlan && !sourceNameEdited) {
                normalizedPayments[source.id] = source.copy(planName = upgrade.previousPlan.takeUnless { it == subscription.name })
            }
        }
        val target = requested.copy(payments = normalizedPayments).withCategoryIdentities()
        if (target == screen) return emptyList()
        applyCurrency(target)
        val previousPolicy = screen.backupPolicy
        val policy = target.backupPolicy
        if (policy.enabled != previousPolicy.enabled) add(SettingSet(BACKUP_ENABLED, SettingValue.BooleanValue(policy.enabled)))
        if (policy.intervalDays != previousPolicy.intervalDays) add(SettingSet(BACKUP_INTERVAL, SettingValue.IntegerValue(policy.intervalDays)))
        if (policy.retention != previousPolicy.retention) add(SettingSet(BACKUP_RETENTION, SettingValue.IntegerValue(policy.retention)))
        if (policy.encrypted != previousPolicy.encrypted) add(SettingSet(BACKUP_ENCRYPTED, SettingValue.BooleanValue(policy.encrypted)))
        val previousReminder = screen.reminderPolicy
        val reminder = target.reminderPolicy
        if (reminder.secondsOfDay != previousReminder.secondsOfDay) add(SettingSet(REMINDER_TIME, SettingValue.IntegerValue(reminder.secondsOfDay)))
        if (reminder.afterExpiry != previousReminder.afterExpiry) add(SettingSet(REMINDER_AFTER_EXPIRY, SettingValue.BooleanValue(reminder.afterExpiry)))
        if (target.businessSettings != screen.businessSettings) add(SettingSet("business.timezone", SettingValue.TextValue(target.businessSettings.timezone)))
        if (target.presentation.reports != screen.presentation.reports) {
            require(target.presentation.reports.validInterval) { "结束日期必须在开始日期当天或之后" }
        }
        val previousPresentation = screen.presentation.settings()
        for ((key, value) in target.presentation.settings()) if (previousPresentation[key] != value) add(SettingSet(key, value))
        applyMetadata(target)
        val initialRecords = target.payments.values.filter { it.subscriptionId !in screen.subscriptions }.groupBy { it.subscriptionId }
        for ((id, subscription) in target.subscriptions) {
            val old = screen.subscriptions[id]
            if (old != subscription) {
                val opening = initialRecords[id]?.singleOrNull()?.takeIf {
                    it.startDay == subscription.startDay && it.upgrade == null && it.bundleId == null
                }
                saveSubscription(subscription, old, opening?.planName)
            }
        }
        for (id in screen.subscriptions.keys - target.subscriptions.keys) {
            add(SubscriptionRemove(LedgerId(id), date(on), false))
        }
        for ((id, payment) in target.payments) {
            val old = screen.payments[id]
            if (payment != old) saveEntitlement(payment, target.subscriptions.getValue(payment.subscriptionId), old)
        }
        val targetBundles = target.bundles + target.bundleReceipts.mapValues { it.value.bundle }
        for ((id, bundle) in targetBundles) {
            val previous = screen.bundles[id] ?: screen.bundleReceipts[id]?.bundle
            val members = target.payments.values.filter { it.bundleId == id || target.bundleReceipts[id]?.memberIds?.contains(it.id) == true }
            val previousMembers = screen.bundleReceipts[id]?.memberIds ?: screen.payments.values.filter { it.bundleId == id }.mapTo(mutableSetOf()) { it.id }
            if (bundle != previous || members.mapTo(mutableSetOf()) { it.id } != previousMembers || members.any { it != screen.payments[it.id] } ||
                (id in target.bundleReceipts) != (id in screen.bundleReceipts)) {
                saveBundle(bundle, members, target.bundleReceipts[id])
            }
        }
        removePurchases((screen.bundles.keys + screen.bundleReceipts.keys) - targetBundles.keys)
        for ((id, payment) in target.payments) if (payment != screen.payments[id]) savePaymentFacts(payment, target)
        val retained = target.bundleReceipts.values.flatMap { it.memberIds }.toSet()
        for (id in screen.payments.keys - target.payments.keys - retained) removePayment(LedgerId(id))
        return events.toList()
    }

    private fun add(payload: LedgerEventPayload, id: LedgerId = LedgerId(newId())): LedgerId {
        events.add(LedgerEventCodec.encode(id, payload))
        return id
    }

    private fun current(predicate: (LedgerEventPayload) -> Boolean): EffectiveFact? = facts.lastOrNull { predicate(it.payload) }

    private fun replace(old: EffectiveFact?, payload: LedgerEventPayload, new: LedgerId = LedgerId(newId())): LedgerId {
        if (old == null) return add(payload, new)
        if (old.payload == payload) return old.id
        val encoded = LedgerEventCodec.encode(old.id, payload)
        add(FactCorrect(old.id, old.version, encoded.data, encoded.type.takeIf { it != old.eventType }))
        return old.id
    }

    private fun void(old: EffectiveFact?) { if (old != null && voided.add(old.id)) add(FactVoid(old.id, old.version, "移除记录")) }

    private fun saveSubscription(subscription: Subscription, old: Subscription?, initialPlan: String? = null) {
        val id = LedgerId(subscription.id)
        val recorded = ledger.subscriptions[id]
        val profile = SubscriptionProfile(subscription.name, date(subscription.startDay), subscription.categoryId?.let(::LedgerId),
            subscription.mode, merchant = subscription.merchant, account = subscription.account, url = subscription.url,
            note = subscription.note, linkedPackage = subscription.linkedPackage, remindDays = subscription.remindDays,
            reportIncluded = subscription.reportIncluded ?: false.takeIf { old == null && subscription.status == SubscriptionStatus.ARCHIVED })
        if (recorded == null) add(SubscriptionCreate(id, profile))
        else if (profile != recorded.profile) add(SubscriptionEdit(id, recorded.profileVersion, profile))
        if (old?.status != subscription.status) {
            when (subscription.status) {
                SubscriptionStatus.ARCHIVED -> add(SubscriptionArchive(id, date(on)))
                SubscriptionStatus.CANCELLED -> {
                    if (old?.status == SubscriptionStatus.ARCHIVED) add(SubscriptionUnarchive(id, date(on)))
                    add(LedgerEventPayload.RenewalCancel(id, date(on)))
                }
                SubscriptionStatus.ACTIVE -> {
                    if (old?.status == SubscriptionStatus.ARCHIVED) add(SubscriptionUnarchive(id, date(on)))
                    if (old?.status == SubscriptionStatus.CANCELLED) add(LedgerEventPayload.RenewalResume(id, date(on)))
                }
            }
        }
        val defaultPlan = planFor(subscription, null)
        val plan = if (old == null && initialPlan != null) planFor(subscription, initialPlan)
            else queries.billingRuleOn(id, subscription.startDay)?.plan ?: defaultPlan
        if (old == null || old.cycleUnit != subscription.cycleUnit || old.cycleCount != subscription.cycleCount || old.estimateFirstRenewal != subscription.estimateFirstRenewal) {
            val start = LocalDate.ofEpochDay(subscription.startDay)
            add(LedgerEventPayload.PlanSchedule(id, plan, date(start), BillingPeriod(subscription.cycleUnit.eventUnit(), subscription.cycleCount),
                CycleAnchor(date(start), start.dayOfMonth, start.monthValue.takeIf { subscription.cycleUnit == CycleUnit.YEAR }, start.dayOfMonth == start.lengthOfMonth()), subscription.estimateFirstRenewal))
        }
        if (subscription.standardPrice != old?.standardPrice || (subscription.standardPrice != null && old != null &&
                (old.cycleUnit != subscription.cycleUnit || old.cycleCount != subscription.cycleCount))) {
            val value = subscription.standardPrice
            appendPrice(LedgerEventPayload.PlanPrice(plan, date(on), value?.let(::amount) ?: RecordedAmount.UserUnknown,
                BillingPeriod(subscription.cycleUnit.eventUnit(), subscription.cycleCount), value?.let(::booking)))
        }
        if (subscription.templateId != old?.templateId) add(TemplateSelect(id, subscription.templateId))
        for ((group, values) in subscription.fieldValues) {
            val prior = old?.fieldValues?.get(group).orEmpty()
            for ((key, value) in values) if (prior[key] != value) add(FieldValue(id, group, key, value))
            for (key in prior.keys - values.keys) add(FieldValue(id, group, key, null))
        }
        for ((group, values) in old?.fieldValues.orEmpty()) if (group !in subscription.fieldValues) values.keys.forEach { add(FieldValue(id, group, it, null)) }
        if (subscription.icon != old?.icon) {
            val reference = when (val icon = subscription.icon) {
                is SubscriptionIcon.Brand -> IconReference.Brand(icon.brand, icon.tone)
                is SubscriptionIcon.Symbol -> IconReference.Symbol(icon.symbol, icon.tone)
                is SubscriptionIcon.Photo -> {
                    val hash = icon.argbZlib.encodeToByteArray().sha256()
                    if (hash !in ledger.icons && events.none { it.type == "icon.define" && (LedgerEventCodec.decode(it) as IconDefine).hash == hash }) add(IconDefine(hash, icon.argbZlib))
                    IconReference.Image(hash)
                }
                null -> null
            }
            add(IconSelect(id, reference))
        }
    }

    private fun planFor(subscription: Subscription, name: String?): LedgerId {
        val owner = LedgerId(subscription.id)
        val existing = plans.values.firstOrNull { it.subscription == owner && if (name == null) it.implicit else !it.implicit && it.name == name }
        if (existing != null) {
            if (name == null && existing.name != subscription.name) {
                add(LedgerEventPayload.PlanRename(existing.id, existing.version, subscription.name))
                plans[existing.id] = existing.copy(name = subscription.name)
            }
            return existing.id
        }
        val id = LedgerId(newId())
        val version = add(LedgerEventPayload.PlanDefine(owner, id, name ?: subscription.name, name == null))
        plans[id] = LedgerPlan(id, owner, version, name ?: subscription.name, name == null)
        return id
    }

    private fun saveEntitlement(payment: Payment, subscription: Subscription, old: Payment?) {
        val id = LedgerId(payment.id)
        val plan = planFor(subscription, payment.planName)
        val previous = ledger.facts.facts[id]?.takeIf { it.active }
        val previousGrant = previous?.payload as? LedgerEventPayload.EntitlementGrant
        val durationOnly = payment.upgrade?.let { change -> change.compensationMethod == UpgradeCompensationMethod.DAYS &&
            payment.endDay?.minus(payment.startDay) == change.compensatedDays?.toLong() } == true
        val declared = when {
            payment.paidDay != null -> null
            payment.upgrade != null && !durationOnly -> RecordedAmount.UserUnknown
            else -> previousGrant?.declaredAmount
        }
        val serviceNote = if (payment.paidDay == null || payment.source == PaymentSource.BUNDLE) payment.note else ""
        val payload = if (payment.onlyExpiry) {
            val hold = previous?.payload as? LedgerEventPayload.EntitlementHold
            val end = date(requireNotNull(payment.endDay))
            hold?.copy(plan = plan, end = end, note = serviceNote)
                ?: LedgerEventPayload.EntitlementHold(LedgerId(subscription.id), plan, date(payment.startDay),
                    null, end, note = serviceNote)
        } else {
            val term = payment.term?.let { BillingPeriod(it.unit.eventUnit(), it.count) }
            val coverage = ledger.entitlements[id]?.definition?.coverage ?: CoverageKind.PRIMARY
            when (val original = previous?.payload) {
                is LedgerEventPayload.EntitlementTrial -> original.copy(plan = plan, start = date(payment.startDay), end = date(requireNotNull(payment.endDay)), note = serviceNote)
                is LedgerEventPayload.EntitlementGrace -> original.copy(plan = plan, start = date(payment.startDay), end = date(requireNotNull(payment.endDay)), note = serviceNote)
                else -> LedgerEventPayload.EntitlementGrant(LedgerId(subscription.id), plan,
                    if (payment.lifetime) EntitlementKind.LIFETIME else EntitlementKind.FINITE, date(payment.startDay), payment.endDay?.let(::date), term,
                    previousGrant?.anchor?.takeUnless { payment.lifetime }, coverage,
                    adjustmentReason = if (payment.upgrade?.compensationMethod == UpgradeCompensationMethod.DAYS) "商户折算时长" else previousGrant?.adjustmentReason,
                    declaredAmount = declared, note = serviceNote)
            }
        }
        if (old == null || old.startDay != payment.startDay || old.endDay != payment.endDay || old.planName != payment.planName || old.term != payment.term || old.lifetime != payment.lifetime || old.onlyExpiry != payment.onlyExpiry ||
            old.upgrade?.compensationMethod != payment.upgrade?.compensationMethod || previousGrant != null && previousGrant.declaredAmount != declared ||
            (previous?.payload as? ServiceRecord)?.note != serviceNote) {
            replace(previous, payload, id)
        }
    }

    private fun savePaymentFacts(payment: Payment, target: LedgerState) {
        val entitlement = LedgerId(payment.id)
        val bundle = payment.bundleId ?: target.bundleReceipts.values.firstOrNull { payment.id in it.memberIds }?.bundle?.id
        val previousAllocation = ledger.allocations.firstOrNull { it.destination.reference == entitlement && it.destination.kind in setOf(AllocationTargetKind.ENTITLEMENT, AllocationTargetKind.LIFETIME) }
        val oldCash = previousAllocation?.cash?.let { ledger.facts.facts[it]?.takeIf { fact -> fact.active } }
        val oldAssignment = current { it is LedgerEventPayload.AllocationAssign && it.destination.reference == entitlement }
        val previousPayment = screen.payments[payment.id]
        val cashChanged = previousPayment == null || previousPayment.paidDay != payment.paidDay || previousPayment.amount != payment.amount ||
            previousPayment.cashIssue != payment.cashIssue || previousPayment.note != payment.note || previousPayment.source != payment.source ||
            previousPayment.onlyExpiry != payment.onlyExpiry || previousPayment.lifetime != payment.lifetime
        val cash = if (bundle != null) bundleCash.getValue(bundle) else if (!cashChanged) oldCash?.id else if (payment.onlyExpiry || payment.paidDay == null) {
            void(oldAssignment)
            void(oldCash)
            null
        } else {
            val original = when (val issue = payment.cashIssue) {
                is CashIssue.Pending -> RecordedAmount.Pending
                is CashIssue.Unconverted -> RecordedAmount.Known(DecimalValue(issue.amount), CurrencyCode(issue.currency))
                null -> payment.amount?.let(::amount) ?: RecordedAmount.UserUnknown
            }
            val paid = replace(oldCash, LedgerEventPayload.CashPay(subscription = LedgerId(payment.subscriptionId), on = date(payment.paidDay),
                amount = original, booking = payment.amount?.let(::booking), source = payment.source.eventSource(), note = payment.note,
                pendingReminder = (payment.cashIssue as? CashIssue.Pending)?.reminderDay?.let(::date)))
            replace(oldAssignment, LedgerEventPayload.AllocationAssign(paid, AllocationDestination(
                if (payment.lifetime) AllocationTargetKind.LIFETIME else AllocationTargetKind.ENTITLEMENT, entitlement), AllocationAmount.Full))
            paid
        }
        val previousRefund = facts.filter { (it.payload as? LedgerEventPayload.CashRefund)?.let { refund ->
            refund.entitlement == entitlement && refund.purpose == RefundPurpose.PRICE_REDUCTION } == true
        }.maxWithOrNull(compareBy({ (it.payload as LedgerEventPayload.CashRefund).on.day }, { it.position }))
        val refund = payment.refund
        val refundChanged = previousPayment?.refund != refund || previousPayment?.refundDay != payment.refundDay || previousPayment?.confirmedRefundExcess != payment.confirmedRefundExcess
        if (refundChanged && refund == null) void(previousRefund) else if (refundChanged && refund != null) {
            require(cash != null) { "退款缺少原付款" }
            val original = requireNotNull(payment.amount) { "退款缺少原币本金" }
            val principal = if (original.currency == refund.currency) null else DecimalValue(Billing.refundPrincipalOriginal(original, refund).stripTrailingZeros().toPlainString())
            replace(previousRefund, LedgerEventPayload.CashRefund(cash, date(requireNotNull(payment.refundDay) { "请填写实际退款日期" }), amount(refund), booking(refund), principal,
                RefundPurpose.PRICE_REDUCTION, entitlement, payment.confirmedRefundExcess?.let(::DecimalValue)))
        }
        val previousChange = current { it is LedgerEventPayload.EntitlementChange && it.target == entitlement }
        val upgrade = payment.upgrade
        if (upgrade == null) void(previousChange) else {
            if (previousPayment?.upgrade == upgrade && previousPayment?.startDay == payment.startDay) return
            val source = requireNotNull(upgrade.sourcePaymentId) { "请选择原服务记录" }
            val sources = (listOf(source) + upgrade.additionalSources).map(::LedgerId)
            val existingCredit = (previousChange?.payload as? LedgerEventPayload.EntitlementChange)?.compensation.takeIf { previousPayment?.upgrade == upgrade }
            val credit = existingCredit ?: when (upgrade.compensationMethod) {
                UpgradeCompensationMethod.MONEY -> requireNotNull(upgrade.merchantCredit) { "请填写商户抵扣金额" }.let { UpgradeCompensation.MoneyCredit(amount(it), booking(it)) }
                UpgradeCompensationMethod.DAYS -> UpgradeCompensation.DaysCredit(requireNotNull(upgrade.compensatedDays) { "请填写折算天数" },
                    upgrade.merchantCredit?.let(::amount), upgrade.merchantCredit?.let(::booking), upgrade.referencePrice?.let(::amount),
                    upgrade.referencePrice?.let(::booking), upgrade.resetRenewalAnchor)
                UpgradeCompensationMethod.NONE -> UpgradeCompensation.None
                UpgradeCompensationMethod.UNKNOWN -> UpgradeCompensation.MoneyCredit(RecordedAmount.Pending)
            }
            val sourceTransfers = upgrade.sourceTransfers.map { (sourceId, value) -> UpgradeSourceTransfer(LedgerId(sourceId), amount(value), booking(value)) }
            replace(previousChange, LedgerEventPayload.EntitlementChange(sources, entitlement, date(payment.startDay), credit, sourceTransfers))
        }
    }

    private val bundleCash = facts.mapNotNull { fact -> (fact.payload as? BundlePurchase)?.let { it.purchase.value to it.cash } }.toMap().toMutableMap()
    private val dissolvedBundles = facts.mapNotNull { (it.payload as? BundleDissolve)?.bundle }.toMutableSet()

    private fun saveBundle(bundle: Bundle, payments: List<Payment>, receipt: BundleReceipt?) {
        if (payments.isEmpty() && receipt == null) return
        val id = LedgerId(bundle.id)
        val oldPurchase = current { it is BundlePurchase && it.purchase == id }
        val existingPurchase = oldPurchase?.payload as? BundlePurchase
        val bundleId = existingPurchase?.bundle ?: bundle.relationshipId?.let(::LedgerId) ?: id
        val definition = current { it is BundleDefine && it.bundle == bundleId }
        if (existingPurchase == null && bundle.relationshipId != null) {
            require(definition != null && current { it is BundleDissolve && it.bundle == bundleId } == null) { "联合会员关系已解散" }
        }
        replace(definition, BundleDefine(bundleId, bundle.name))
        val oldCash = existingPurchase?.cash?.let { ledger.facts.facts[it] }
        val cash = replace(oldCash, LedgerEventPayload.CashPay(bundle = bundleId, on = date(bundle.paidDay), amount = amount(bundle.total), booking = booking(bundle.total), source = CashSource.BUNDLE))
        bundleCash[bundle.id] = cash
        val members = receipt?.memberIds?.toList() ?: payments.map { it.id }
        replace(oldPurchase, BundlePurchase(bundleId, id, cash, members.map(::LedgerId), date(bundle.paidDay), bundle.archived))
        if (receipt == null) {
            val history = facts.mapNotNull { it.payload as? BundlePurchase }.filter { it.bundle == bundleId && it.purchase != id }
            val latest = history.maxByOrNull { it.on.day }
            if (latest == null || latest.on.day <= LocalDate.ofEpochDay(bundle.paidDay)) {
                val previous = (existingPurchase ?: latest)?.members.orEmpty().mapNotNull { ledger.entitlements[it]?.subscription }.toSet()
                val next = payments.mapTo(mutableSetOf()) { LedgerId(it.subscriptionId) }
                (next - previous).forEach { add(BundleMember(bundleId, it, date(bundle.paidDay), BundleMembershipAction.JOIN)) }
                (previous - next).forEach { add(BundleMember(bundleId, it, date(bundle.paidDay), BundleMembershipAction.LEAVE)) }
            }
        }
        val previousRule = current { it is BundleAllocate && it.purchase == id }
        val previous = previousRule?.payload as? BundleAllocate
        val paymentsById = payments.associateBy(Payment::id)
        val proposedMembers = members.map { memberId ->
            val entitlement = LedgerId(memberId)
            val row = paymentsById[memberId]
            val historical = receipt?.members?.get(memberId)
            val fixed = if (historical != null) historical.fixed else row?.bundleFixed
            val weight = if (historical != null) historical.weight else row?.bundleWeight
            val price = previous?.members?.firstOrNull { it.entitlement == entitlement }?.price?.takeIf { fixed == null && weight == null }
            BundleAllocationMember(entitlement, fixed?.let(::amount), price,
                weight?.base?.let(::DecimalValue), fixed?.amount?.toBigDecimal()?.signum() == 0)
        }
        val method = if (bundle.allocationRule == AllocationRule.EQUAL) BundleAllocationMethod.EQUAL else BundleAllocationMethod.COMPLETE_PRICES
        val same = previous?.members == proposedMembers && method == previous?.method
        if (!same) replace(previousRule, BundleAllocate(id, method, proposedMembers,
            proposedMembers.all { method == BundleAllocationMethod.EQUAL || it.fixed != null || it.price != null || it.weight != null || it.gifted }))
        if (receipt != null && dissolvedBundles.add(bundleId)) add(BundleDissolve(bundleId, date(on)))
    }

    private fun removePayment(id: LedgerId) {
        val related = ledger.allocations.filter { it.destination.reference == id }.map { it.cash }
        facts.filter { fact -> when (val payload = fact.payload) {
            is LedgerEventPayload.AllocationAssign -> payload.destination.reference == id
            is LedgerEventPayload.CashRefund -> payload.entitlement == id
            is LedgerEventPayload.EntitlementChange -> payload.target == id
            else -> false
        } }.forEach(::void)
        related.forEach { cash -> ledger.cash[cash]?.takeIf { it.bundle == null }?.let { void(ledger.facts.facts[cash]) } }
        void(ledger.facts.facts[id])
    }

    private fun removePurchases(ids: Set<String>) {
        if (ids.isEmpty()) return
        val purchases = facts.mapNotNull { fact -> (fact.payload as? BundlePurchase)?.let { fact to it } }
        val removed = purchases.filter { (_, purchase) -> purchase.purchase.value in ids }
        val removedBundles = removed.map { it.second.bundle }.toSet() - (purchases - removed.toSet()).map { it.second.bundle }.toSet()
        val removedCash = removed.mapTo(mutableSetOf()) { it.second.cash }
        val removedPurchaseIds = removed.mapTo(mutableSetOf()) { it.second.purchase }
        val removedAllocations = facts.filter { (it.payload as? LedgerEventPayload.AllocationAssign)?.cash in removedCash }.mapTo(mutableSetOf()) { it.id }
        removed.forEach { (fact, purchase) -> void(fact); void(ledger.facts.facts[purchase.cash]) }
        facts.filter { fact -> when (val payload = fact.payload) {
            is BundleAllocate -> payload.purchase in removedPurchaseIds
            is BundleDefine -> payload.bundle in removedBundles
            is BundleMember -> payload.bundle in removedBundles
            is BundleDissolve -> payload.bundle in removedBundles
            is LedgerEventPayload.CashRefund -> payload.payment in removedCash
            is LedgerEventPayload.AllocationAssign -> payload.cash in removedCash
            is LedgerEventPayload.AllocationAdjust -> payload.allocation in removedAllocations
            else -> false
        } }.forEach(::void)
    }

    private fun applyMetadata(target: LedgerState) {
        for ((id, category) in target.categories) {
            val key = LedgerId(id)
            val existing = ledger.categories[key]
            if (existing == null) add(CategoryCreate(key, category.name))
            else if (existing.name != category.name) add(CategoryRename(key, existing.version, category.name))
        }
        for (id in screen.categories.keys - target.categories.keys) add(CategoryRemove(LedgerId(id), ledger.categories.getValue(LedgerId(id)).version))
        for ((id, template) in target.fieldTemplates) if (screen.fieldTemplates[id] != template) {
            val current = current { it is TemplateDefine && it.template.id == id || it is TemplateEdit && it.template.id == id }
            if (current == null) add(TemplateDefine(template)) else add(TemplateEdit(template, current.version))
        }
        syncDefinitions(screen.serviceTemplates, target.serviceTemplates, ::ServiceTemplateDefine)
        syncDefinitions(screen.budgets, target.budgets, ::BudgetDefine)
    }

    private fun <T> syncDefinitions(before: Map<String, T>, after: Map<String, T>, define: (T) -> LedgerEventPayload) {
        for ((id, value) in after) if (value != before[id]) {
            val key = LedgerId(id)
            val old = if (id in before) ledger.facts.facts.getValue(key) else null
            replace(old, define(value), key)
        }
        for (id in before.keys - after.keys) void(ledger.facts.facts.getValue(LedgerId(id)))
    }

    private fun applyCurrency(target: LedgerState) {
        require(target.fx.switches.take(switches.size) == switches.map { it.second }) { "主币种历史切换需要通过历史恢复操作" }
        for (next in target.fx.switches.drop(switches.size)) {
            val previous = switches.lastOrNull()?.second?.currency ?: "CNY"
            val id = add(LedgerEventPayload.FxSwitch(CurrencyCode(previous), CurrencyCode(next.currency), DecimalValue(next.oldUnitsPerNew)))
            switches.add(id to next)
        }
        if (target.fx.apiTemplate != screen.fx.apiTemplate) add(SettingSet("fx.source", SettingValue.TextValue(target.fx.apiTemplate)))
        for ((code, rate) in target.rates) if (rate != screen.rates[code]) {
            val id = quote(rate)
            add(SettingSet("fx.rate.${code.lowercase()}", SettingValue.TextValue(id.value)))
            add(SettingSet("fx.auto.${code.lowercase()}", SettingValue.BooleanValue(rate.automatic)))
        }
        for (code in screen.rates.keys - target.rates.keys) add(SettingSet("fx.rate.${code.lowercase()}", SettingValue.TextValue("")))
    }

    private fun quote(rate: Rate): LedgerId {
        val version = switches.take(rate.switches.size).also { require(it.map { step -> step.second } == rate.switches) { "报价依据不在当前币种历史中" } }.lastOrNull()?.first
        val evidence = rate.marketEvidence
        val source = evidence?.source ?: "确认报价"
        return quotes.lastOrNull { (_, quote) -> quote.from.value == rate.currency && quote.to.value == rate.quotedIn && quote.rate.number.compareTo(rate.quote.toBigDecimal()) == 0 &&
            quote.currencyVersion == version && quote.foreignUnitsPerBase == rate.foreignUnitsPerBase && quote.source == source &&
            (evidence == null || quote.quotedAt == evidence.quotedAt && quote.fetchedAt == evidence.fetchedAt) }?.first
            ?: LedgerEventPayload.FxQuote(CurrencyCode(rate.currency), CurrencyCode(rate.quotedIn), DecimalValue(rate.quote), evidence?.quotedAt,
                evidence?.fetchedAt ?: recordedAt.toString(), source, version, rate.foreignUnitsPerBase).let { payload ->
                add(payload).also { quotes.add(it to payload) }
            }
    }

    private fun booking(money: Money): BookingEvidence {
        val terms = money.terms
        val version = switches.take(terms.switches.size).also { require(it.map { step -> step.second } == terms.switches) { "金额入账依据不在当前币种历史中" } }.lastOrNull()?.first
        return BookingEvidence(CurrencyCode(terms.currency), terms.fractionDigits, terms.settled?.let(::DecimalValue), terms.quote?.let(::quote), version)
    }

    private fun amount(money: Money): RecordedAmount.Known = RecordedAmount.Known(DecimalValue(money.amount), CurrencyCode(money.currency))
    private fun date(day: Long) = date(LocalDate.ofEpochDay(day))
    private fun date(day: LocalDate) = BusinessDate(day.toString())
}

internal fun CycleUnit.eventUnit(): PeriodUnit = when (this) {
    CycleUnit.DAY -> PeriodUnit.DAY
    CycleUnit.WEEK -> PeriodUnit.WEEK
    CycleUnit.MONTH -> PeriodUnit.MONTH
    CycleUnit.YEAR -> PeriodUnit.YEAR
    CycleUnit.FIXED_DAYS -> PeriodUnit.FIXED_DAYS
}

private fun PaymentSource.eventSource(): CashSource = when (this) {
    PaymentSource.MANUAL -> CashSource.MANUAL
    PaymentSource.AUTO -> CashSource.AUTOMATIC
    PaymentSource.PROMO -> CashSource.PROMOTION
    PaymentSource.BUNDLE -> CashSource.BUNDLE
}
