package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.AllocationRule
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundleReceipt
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.Rate
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionIcon
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.UpgradeCompensationMethod
import icu.gxb.subtrace.domain.domainFieldTemplate
import icu.gxb.subtrace.domain.withCategoryIdentities
import icu.gxb.subtrace.platform.newId
import java.math.RoundingMode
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
        }
        return events.toList()
    }

    private fun ownedEntitlement(subscription: LedgerId, entitlement: LedgerId): EntitlementTimeline =
        requireNotNull(ledger.entitlements[entitlement]?.takeIf { it.subscription == subscription }) { "找不到所属权益" }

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
                    declaredAmount = RecordedAmount.UserUnknown.takeIf { command.cash == null && !command.free && !otherFunding })
            }
        }
        if (previous != null) ownedEntitlement(owner, command.entitlement)
        replace(previous, payload, command.entitlement)
        val cash = command.cash ?: if (command.free && command.kind in setOf(ServiceRegistrationKind.ADDON, ServiceRegistrationKind.PARALLEL, ServiceRegistrationKind.SWITCH)) {
            CashDraft(on.toEpochDay(), zero)
        } else null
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
        val target = requested.withCategoryIdentities()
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
        val previousPresentation = screen.presentation.settings()
        for ((key, value) in target.presentation.settings()) if (previousPresentation[key] != value) add(SettingSet(key, value))
        applyMetadata(target)
        for ((id, subscription) in target.subscriptions) {
            val old = screen.subscriptions[id]
            if (old != subscription) saveSubscription(subscription, old)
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

    private fun saveSubscription(subscription: Subscription, old: Subscription?) {
        val id = LedgerId(subscription.id)
        val recorded = ledger.subscriptions[id]
        val profile = SubscriptionProfile(subscription.name, date(subscription.startDay), subscription.categoryId?.let(::LedgerId),
            subscription.mode, merchant = recorded?.profile?.merchant, account = recorded?.profile?.account, url = recorded?.profile?.url,
            note = recorded?.profile?.note.orEmpty(), linkedPackage = subscription.linkedPackage, remindDays = subscription.remindDays,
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
        val plan = planFor(subscription, null)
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
        val payload = if (payment.onlyExpiry) LedgerEventPayload.EntitlementHold(LedgerId(subscription.id), plan, date(payment.startDay),
            null, date(requireNotNull(payment.endDay))) else {
            val term = payment.term?.let { BillingPeriod(it.unit.eventUnit(), it.count) }
            val coverage = ledger.entitlements[id]?.definition?.coverage ?: CoverageKind.PRIMARY
            LedgerEventPayload.EntitlementGrant(LedgerId(subscription.id), plan,
                if (payment.lifetime) EntitlementKind.LIFETIME else EntitlementKind.FINITE, date(payment.startDay), payment.endDay?.let(::date), term,
                coverage = coverage, adjustmentReason = if (payment.upgrade?.compensationMethod == UpgradeCompensationMethod.DAYS) "商户折算时长" else null)
        }
        if (old == null || old.startDay != payment.startDay || old.endDay != payment.endDay || old.planName != payment.planName || old.term != payment.term || old.lifetime != payment.lifetime || old.onlyExpiry != payment.onlyExpiry ||
            old.upgrade?.compensationMethod != payment.upgrade?.compensationMethod) {
            replace(previous, payload, id)
        }
    }

    private fun savePaymentFacts(payment: Payment, target: LedgerState) {
        val entitlement = LedgerId(payment.id)
        val bundle = payment.bundleId ?: target.bundleReceipts.values.firstOrNull { payment.id in it.memberIds }?.bundle?.id
        val previousAllocation = ledger.allocations.firstOrNull { it.destination.reference == entitlement && it.destination.kind in setOf(AllocationTargetKind.ENTITLEMENT, AllocationTargetKind.LIFETIME) }
        val oldCash = previousAllocation?.cash?.let { ledger.facts.facts[it]?.takeIf { fact -> fact.active } }
        val oldAssignment = current { it is LedgerEventPayload.AllocationAssign && it.destination.reference == entitlement }
        val cash = if (bundle != null) bundleCash.getValue(bundle) else if (payment.onlyExpiry || payment.paidDay == null) {
            void(oldAssignment)
            void(oldCash)
            null
        } else {
            val paid = replace(oldCash, LedgerEventPayload.CashPay(subscription = LedgerId(payment.subscriptionId), on = date(payment.paidDay),
                amount = payment.amount?.let(::amount) ?: RecordedAmount.UserUnknown, booking = payment.amount?.let(::booking), source = payment.source.eventSource(), note = payment.note))
            replace(oldAssignment, LedgerEventPayload.AllocationAssign(paid, AllocationDestination(
                if (payment.lifetime) AllocationTargetKind.LIFETIME else AllocationTargetKind.ENTITLEMENT, entitlement), AllocationAmount.Full))
            paid
        }
        val previousRefund = current { it is LedgerEventPayload.CashRefund && it.entitlement == entitlement }
        val refund = payment.refund
        if (refund == null) void(previousRefund) else {
            require(cash != null) { "退款缺少原付款" }
            val original = requireNotNull(payment.amount) { "退款缺少原币本金" }
            val principal = if (original.currency == refund.currency) null else DecimalValue(
                refund.base.toBigDecimal().divide(original.base.toBigDecimal(), 18, RoundingMode.HALF_UP).multiply(original.amount.toBigDecimal()).stripTrailingZeros().toPlainString())
            replace(previousRefund, LedgerEventPayload.CashRefund(cash, date(requireNotNull(payment.refundDay) { "请填写实际退款日期" }), amount(refund), booking(refund), principal,
                RefundPurpose.PRICE_REDUCTION, entitlement, payment.confirmedRefundExcess?.let(::DecimalValue)))
        }
        val previousChange = current { it is LedgerEventPayload.EntitlementChange && it.target == entitlement }
        val upgrade = payment.upgrade
        val previousPayment = screen.payments[payment.id]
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
            replace(previousChange, LedgerEventPayload.EntitlementChange(sources, entitlement, date(payment.startDay), credit))
        }
    }

    private val bundleCash = facts.mapNotNull { fact -> (fact.payload as? BundlePurchase)?.let { it.purchase.value to it.cash } }.toMap().toMutableMap()

    private fun saveBundle(bundle: Bundle, payments: List<Payment>, receipt: BundleReceipt?) {
        if (payments.isEmpty() && receipt == null) return
        val id = LedgerId(bundle.id)
        val oldPurchase = current { it is BundlePurchase && it.purchase == id }
        val existingPurchase = oldPurchase?.payload as? BundlePurchase
        val bundleId = existingPurchase?.bundle ?: id
        replace(current { it is BundleDefine && it.bundle == bundleId }, BundleDefine(bundleId, bundle.name))
        val oldCash = existingPurchase?.cash?.let { ledger.facts.facts[it] }
        val cash = replace(oldCash, LedgerEventPayload.CashPay(bundle = bundleId, on = date(bundle.paidDay), amount = amount(bundle.total), booking = booking(bundle.total), source = CashSource.BUNDLE))
        bundleCash[bundle.id] = cash
        val members = receipt?.memberIds?.toList() ?: payments.map { it.id }
        replace(oldPurchase, BundlePurchase(bundleId, id, cash, members.map(::LedgerId), date(bundle.paidDay)))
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
        if (receipt != null && current { it is BundleDissolve && it.bundle == bundleId } == null) add(BundleDissolve(bundleId, date(on)))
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
        for ((id, template) in target.fieldTemplates) if (id != domainFieldTemplate.id && screen.fieldTemplates[id] != template) {
            val current = current { it is TemplateDefine && it.template.id == id || it is TemplateEdit && it.template.id == id }
            if (current == null) add(TemplateDefine(template)) else add(TemplateEdit(template, current.version))
        }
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
