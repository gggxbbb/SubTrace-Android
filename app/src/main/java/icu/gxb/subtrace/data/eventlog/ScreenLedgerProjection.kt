package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.AllocationRule
import icu.gxb.subtrace.domain.BookingTerms
import icu.gxb.subtrace.domain.BusinessSettings
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundleMemberFact
import icu.gxb.subtrace.domain.BundleReceipt
import icu.gxb.subtrace.domain.CurrencySwitch
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.CashIssue
import icu.gxb.subtrace.domain.FxSettings
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.MarketQuoteEvidence
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.PlanUpgrade
import icu.gxb.subtrace.domain.UpgradeCompensationMethod
import icu.gxb.subtrace.domain.Rate
import icu.gxb.subtrace.domain.ServiceTerm
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.SubscriptionIcon
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.domainFieldTemplate

/** 现有列表和表单的视图数据由事件编译结果生成。 */
internal class ScreenLedgerProjection(private val ledger: CompiledLedger, private val today: Long) {
    private val facts = ledger.facts.activeFacts.toList()
    private val queries = LedgerQueries(ledger)
    private val switches = facts.mapNotNull { fact -> (fact.payload as? LedgerEventPayload.FxSwitch)?.let { fact.id to CurrencySwitch(it.to.value, it.oldUnitsPerNew.value) } }
    private val prices = ledger.facts.effectivePlanPrices()
    private val schedules = facts.mapNotNull { fact -> (fact.payload as? LedgerEventPayload.PlanSchedule)?.let { fact.position to it } }
        .groupBy { it.second.subscription }
    private val plans = ledger.plans.values.groupBy { it.subscription }
    private val purchases = facts.mapNotNull { (it.payload as? BundlePurchase) }
    private val purchaseByEntitlement = purchases.flatMap { purchase -> purchase.members.map { it to purchase } }.toMap()
    private val refundsByCash = ledger.refunds.values.groupBy { it.payment }
    private val changesByTarget = facts.mapNotNull { it.payload as? LedgerEventPayload.EntitlementChange }.associateBy { it.target }
    private val bundleRules = facts.mapNotNull { (it.payload as? BundleAllocate) }.groupBy { it.purchase }
    private val bundleNames = facts.mapNotNull { (it.payload as? BundleDefine) }.associate { it.bundle to it.name }
    private val dissolved = facts.mapNotNull { (it.payload as? BundleDissolve)?.bundle }.toSet()
    private val allocationOwners = ledger.allocations.filter { it.destination.kind in setOf(AllocationTargetKind.ENTITLEMENT, AllocationTargetKind.LIFETIME) }
        .filter { it.destination.reference != null }.groupBy { requireNotNull(it.destination.reference) }

    fun state(): LedgerState {
        val subscriptions = ledger.subscriptions.values.filter { !it.removed }.associate { record -> record.id.value to subscription(record) }
        val payments = ledger.entitlements.values.filter { it.subscription.value in subscriptions }.associate { timeline -> timeline.id.value to payment(timeline) }
        val bundles = linkedMapOf<String, Bundle>()
        val receipts = linkedMapOf<String, BundleReceipt>()
        for (purchase in purchases) {
            val cash = ledger.cash.getValue(purchase.cash)
            val cashPayload = ledger.facts.facts.getValue(cash.id).payload as LedgerEventPayload.CashPay
            val total = money(cash.original, cashPayload.booking) ?: continue
            val members = purchase.members.map { payment(ledger.entitlements.getValue(it), keepBundleEvidence = true) }
            if (members.isEmpty()) continue
            val rule = bundleRules[purchase.purchase]?.lastOrNull()
            val bundle = Bundle(purchase.purchase.value, bundleNames.getValue(purchase.bundle), total, cash.on,
                members.minOf { it.startDay }, if (members.any { it.endDay == null }) null else members.maxOf { requireNotNull(it.endDay) },
                archived = purchase.archived, allocationRule = if (rule?.method == BundleAllocationMethod.EQUAL) AllocationRule.EQUAL else AllocationRule.COMPLETE_PRICES,
                relationshipId = purchase.bundle.value.takeUnless { it == purchase.purchase.value })
            if (purchase.bundle in dissolved) {
                receipts[bundle.id] = BundleReceipt(bundle, members.associate { member -> member.id to BundleMemberFact(
                    member.subscriptionId, member.startDay, member.endDay, member.bundleWeight, member.bundleFixed, member.refund,
                    note = member.note, confirmedRefundExcess = member.confirmedRefundExcess, lifetime = member.lifetime, refundDay = member.refundDay) })
            } else bundles[bundle.id] = bundle
        }
        val fx = FxSettings((ledger.settings["fx.source"] as? SettingValue.TextValue)?.value ?: FxSettings().apiTemplate, switches.map { it.second })
        val rates = ledger.settings.entries.mapNotNull { (key, setting) ->
            if (!key.startsWith("fx.rate.")) return@mapNotNull null
            val id = (setting as? SettingValue.TextValue)?.value?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val quote = ledger.facts.facts[LedgerId(id)]?.takeIf { it.active }?.payload as? LedgerEventPayload.FxQuote ?: return@mapNotNull null
            val code = quote.from.value
            code to Rate(code, quote.rate.value, (ledger.settings["fx.auto.${code.lowercase()}"] as? SettingValue.BooleanValue)?.value == true,
                quote.to.value, switchesAt(quote.currencyVersion), quote.foreignUnitsPerBase, quote.marketEvidence())
        }.toMap()
        val templates = if (facts.any { (it.payload as? TemplateDefine)?.template?.id == domainFieldTemplate.id }) ledger.templates
            else ledger.templates - domainFieldTemplate.id
        return LedgerState(subscriptions, payments, bundles, rates, fx, receipts,
            ledger.categories.values.associate { it.id.value to SubscriptionCategory(it.id.value, it.name) }, templates,
            backupPolicy(ledger.settings), reminderPolicy(ledger.settings), BusinessSettings(ledger.timezone.id), presentationPreferences(ledger.settings))
    }

    private fun subscription(record: LedgerSubscription): Subscription {
        val profile = record.profile
        val ownPlans = plans[record.id].orEmpty()
        val plan = ownPlans.firstOrNull { it.implicit } ?: ownPlans.firstOrNull()
        val rule = schedules[record.id].orEmpty().filter { it.second.from.day.toEpochDay() <= today }
            .maxWithOrNull(compareBy({ it.second.from.day }, { it.first }))?.second
        val price = plan?.let { prices.priceOn(it.id, rule?.term ?: BillingPeriod(PeriodUnit.MONTH, 1), today)?.price }
        val icon = when (val reference = record.icon) {
            is IconReference.Brand -> SubscriptionIcon.Brand(reference.brand, reference.tone)
            is IconReference.Symbol -> SubscriptionIcon.Symbol(reference.symbol, reference.tone)
            is IconReference.Image -> ledger.icons[reference.hash]
            is IconReference.LinkedApp, null -> null
        }
        return Subscription(record.id.value, profile.name, category = profile.category?.let { ledger.categories[it]?.name }.orEmpty(),
            startDay = profile.registeredOn.day.toEpochDay(), mode = profile.trackingMode,
            cycleUnit = rule?.term?.unit?.screenUnit() ?: CycleUnit.MONTH, cycleCount = rule?.term?.count ?: 1,
            standardPrice = price?.let { money(it.amount, it.booking) },
            status = if (record.archived) SubscriptionStatus.ARCHIVED else if (!queries.renewalEnabled(record.id, today)) SubscriptionStatus.CANCELLED else SubscriptionStatus.ACTIVE,
            remindDays = profile.remindDays, linkedPackage = profile.linkedPackage, icon = icon,
            estimateFirstRenewal = rule?.estimated == true, reportIncluded = profile.reportIncluded,
            categoryId = profile.category?.value, templateId = record.template, fieldValues = record.fieldValues,
            merchant = profile.merchant, account = profile.account, url = profile.url, note = profile.note, aliases = record.aliases)
    }

    private fun payment(timeline: EntitlementTimeline, keepBundleEvidence: Boolean = false): Payment {
        val definition = timeline.definition
        val allocations = allocationOwners[timeline.id].orEmpty()
        val purchase = purchaseByEntitlement[timeline.id]
        val payment = (purchase?.cash ?: allocations.firstOrNull()?.cash)?.let(ledger.cash::get)
        val member = purchase?.let { bundleRules[it.purchase]?.lastOrNull()?.members?.firstOrNull { row -> row.entitlement == timeline.id } }
        val showBundleEvidence = keepBundleEvidence || purchase?.bundle !in dissolved
        val payload = payment?.let { ledger.facts.facts[it.id]?.payload as? LedgerEventPayload.CashPay }
        val amount = if (purchase != null) {
            val allocation = allocations.firstOrNull()
            allocation?.original?.let { original -> allocation.amount.takeIf { it.complete }?.let { value ->
                Money(original.value.value, original.currency.value, BookingTerms("CNY", settled = value.known.stripTrailingZeros().toPlainString()))
            } }
        } else payload?.let { money(it.amount, it.booking) }
        val cashIssue = if (purchase == null && amount == null && payload != null) when (val original = payload.amount) {
            RecordedAmount.Pending -> CashIssue.Pending(payload.pendingReminder?.day?.toEpochDay())
            is RecordedAmount.Known -> CashIssue.Unconverted(original.value.value, original.currency.value)
            RecordedAmount.UserUnknown -> null
        } else null
        val refund = refundsByCash[payment?.id].orEmpty().filter { (it.entitlement == null || it.entitlement == timeline.id) &&
            it.purpose == RefundPurpose.PRICE_REDUCTION }.maxWithOrNull(compareBy({ it.on }, { ledger.facts.facts.getValue(it.id).position }))
        val refundPayload = refund?.let { ledger.facts.facts[it.id]?.payload as? LedgerEventPayload.CashRefund }
        val change = changesByTarget[timeline.id]
        val upgrade = change?.let {
            val source = ledger.entitlements.getValue(it.sources.first())
            val name = ledger.plans.getValue(source.definition.plan).name
            val additional = it.sources.drop(1).map(LedgerId::value)
            val transfers = it.sourceTransfers.associate { transfer -> transfer.source.value to requireNotNull(money(transfer.amount, transfer.booking)) }
            when (val credit = it.compensation) {
                is UpgradeCompensation.MoneyCredit -> {
                    val value = money(credit.amount, credit.booking)
                    PlanUpgrade(source.id.value, name, value, if (value != null) UpgradeCompensationMethod.MONEY else UpgradeCompensationMethod.UNKNOWN,
                        additionalSources = additional, sourceTransfers = transfers)
                }
                is UpgradeCompensation.DaysCredit -> PlanUpgrade(source.id.value, name, credit.confirmedValue?.let { value -> money(value, credit.booking) },
                    UpgradeCompensationMethod.DAYS, credit.days, credit.referencePrice?.let { value -> money(value, credit.referenceBooking) },
                    credit.resetRenewalAnchor, additional, transfers)
                UpgradeCompensation.None -> PlanUpgrade(source.id.value, name, compensationMethod = UpgradeCompensationMethod.NONE, additionalSources = additional)
            }
        }
        val source = if (purchase != null) PaymentSource.BUNDLE else when (payload?.source) {
            CashSource.AUTOMATIC -> PaymentSource.AUTO
            CashSource.PROMOTION -> PaymentSource.PROMO
            else -> PaymentSource.MANUAL
        }
        val plan = ledger.plans.getValue(definition.plan)
        val service = ledger.facts.facts.getValue(timeline.id).payload as ServiceRecord
        return Payment(timeline.id.value, timeline.subscription.value, payment?.on,
            definition.start, timeline.plannedEnd, amount, refundPayload?.let { money(it.amount, it.booking) }, source,
            bundleId = purchase?.purchase?.value?.takeIf { purchase.bundle !in dissolved },
            note = service.note.ifEmpty { payload?.note.orEmpty() },
            bundleWeight = member?.weight?.takeIf { showBundleEvidence }?.let { Money(it.value, "CNY") },
            bundleFixed = member?.fixed?.takeIf { showBundleEvidence }?.let { money(it, null) },
            confirmedRefundExcess = refundPayload?.confirmedExchangeDifference?.value,
            planName = plan.name.takeUnless { plan.implicit && upgrade == null }, upgrade = upgrade,
            onlyExpiry = definition.source == EntitlementSource.HOLD, term = definition.period?.let { ServiceTerm(it.unit.screenUnit(), it.count) },
            lifetime = timeline.lifetime, refundDay = refund?.on, cashIssue = cashIssue)
    }

    fun money(amount: RecordedAmount, booking: BookingEvidence?): Money? {
        val known = amount as? RecordedAmount.Known ?: return null
        if (booking == null) return when {
            known.currency.value == "CNY" -> Money(known.value.value, known.currency.value)
            known.value.number.signum() == 0 -> Money(known.value.value, known.currency.value, BookingTerms("CNY", settled = "0"))
            else -> null
        }
        val prior = switchesAt(booking.currencyVersion)
        val quote = booking.quote?.let { id -> (ledger.facts.facts[id]?.payload as? LedgerEventPayload.FxQuote)?.let { rate ->
            Rate(rate.from.value, rate.rate.value, false, rate.to.value, switchesAt(rate.currencyVersion), rate.foreignUnitsPerBase, rate.marketEvidence())
        } }
        if (booking.settled == null && quote == null && known.currency != booking.currency) return null
        return Money(known.value.value, known.currency.value, BookingTerms(booking.currency.value, prior, quote, booking.fractionDigits, booking.settled?.value))
    }

    private fun switchesAt(version: LedgerId?): List<CurrencySwitch> = if (version == null) emptyList()
        else switches.take(switches.indexOfFirst { it.first == version }.also { require(it >= 0) } + 1).map { it.second }
}

private fun LedgerEventPayload.FxQuote.marketEvidence(): MarketQuoteEvidence? =
    source.takeUnless { it == "确认报价" }?.let { MarketQuoteEvidence(quotedAt, fetchedAt, it) }

internal fun PeriodUnit.screenUnit(): CycleUnit = when (this) {
    PeriodUnit.DAY -> CycleUnit.DAY
    PeriodUnit.WEEK -> CycleUnit.WEEK
    PeriodUnit.MONTH -> CycleUnit.MONTH
    PeriodUnit.YEAR -> CycleUnit.YEAR
    PeriodUnit.FIXED_DAYS -> CycleUnit.FIXED_DAYS
}
