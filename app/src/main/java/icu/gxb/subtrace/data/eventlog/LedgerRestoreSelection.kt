package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.data.RecordRef

/** 单项恢复包含账目自身及编译该账目所需的关联事实。 */
internal class LedgerRestoreSelection(private val current: CompiledLedger, private val historical: CompiledLedger) {
    private val facts = (current.facts.activeFacts + historical.facts.activeFacts).distinct().toList()
    private val selected = linkedSetOf<LedgerId>()
    private val entitlementIds = linkedSetOf<LedgerId>()
    private val cashIds = linkedSetOf<LedgerId>()
    private val purchaseIds = linkedSetOf<LedgerId>()

    fun select(record: RecordRef): Set<LedgerId> {
        when (record.kind) {
            RecordKind.SUBSCRIPTION -> subscription(LedgerId(record.id))
            RecordKind.PAYMENT -> entitlementIds.add(LedgerId(record.id))
            RecordKind.BUNDLE, RecordKind.BUNDLE_RECEIPT -> purchaseIds.add(LedgerId(record.id))
            RecordKind.CATEGORY -> {
                category(LedgerId(record.id))
                if (LedgerId(record.id) !in historical.categories) {
                    selectFacts { it is BudgetDefine && it.budget.category?.id == record.id }
                }
            }
            RecordKind.FIELD_TEMPLATE -> template(record.id)
            RecordKind.SERVICE_TEMPLATE -> selectFacts { it is ServiceTemplateDefine && it.template.id == record.id }
            RecordKind.BUDGET -> selectFacts { it is BudgetDefine && it.budget.id == record.id }
            RecordKind.RATE -> settings(setOf("fx.rate.${record.id.lowercase()}", "fx.auto.${record.id.lowercase()}"))
            RecordKind.FX_SETTINGS -> {
                selectFacts { it is LedgerEventPayload.FxSwitch || it is SettingSet && it.key.startsWith("fx.") }
            }
            RecordKind.BACKUP_SETTINGS -> settings(setOf(BACKUP_ENABLED, BACKUP_INTERVAL, BACKUP_RETENTION, BACKUP_ENCRYPTED))
            RecordKind.PLAN_PRICE -> selectFacts { it is LedgerEventPayload.PlanPrice && it.recordKey() == record.id }
            RecordKind.REMINDER_SETTINGS -> settings(setOf(REMINDER_TIME, REMINDER_AFTER_EXPIRY))
            RecordKind.BUSINESS_SETTINGS -> settings(setOf("business.timezone"))
            RecordKind.PRESENTATION_SETTINGS -> settings(icu.gxb.subtrace.domain.PresentationPreferences().settings().keys)
            RecordKind.FACT -> {
                val id = LedgerId(record.id)
                selected.add(id)
                when ((historical.facts.facts[id] ?: current.facts.facts[id])?.payload) {
                    is LedgerEventPayload.EntitlementGrant, is LedgerEventPayload.EntitlementTrial, is LedgerEventPayload.EntitlementGrace -> entitlementIds.add(id)
                    is LedgerEventPayload.CashPay -> cashIds.add(id)
                    else -> Unit
                }
            }
        }
        financialFacts()
        dependencies()
        return selected
    }

    private fun selectFacts(predicate: (LedgerEventPayload) -> Boolean) {
        for (fact in facts) if (predicate(fact.payload)) selected.add(fact.id)
    }

    private fun subscription(id: LedgerId) {
        subscriptionMetadata(id)
        val wasRemoved = current.subscriptions[id]?.removed != false
        val willRemove = historical.subscriptions[id]?.removed != false
        if (wasRemoved || willRemove) {
            for (ledger in listOf(current, historical)) {
                entitlementIds.addAll(ledger.entitlements.values.filter { it.subscription == id }.map { it.id })
                cashIds.addAll(ledger.cash.values.filter { it.subscription == id }.map { it.id })
            }
            for (ownedPlan in (current.plans.values + historical.plans.values).filter { it.subscription == id }) plan(ownedPlan.id)
        }
    }

    private fun subscriptionMetadata(id: LedgerId) {
        selectFacts { payload -> when (payload) {
            is SubscriptionCreate -> payload.subscription == id
            is SubscriptionEdit -> payload.subscription == id
            is SubscriptionArchive -> payload.subscription == id
            is SubscriptionUnarchive -> payload.subscription == id
            is SubscriptionRemove -> payload.subscription == id
            is SubscriptionMerge -> payload.from == id || payload.into == id
            is SubscriptionSplit -> payload.from == id || payload.into == id
            is TemplateSelect -> payload.subscription == id
            is FieldValue -> payload.subscription == id
            is IconSelect -> payload.subscription == id
            is LedgerEventPayload.RenewalCancel -> payload.subscription == id
            is LedgerEventPayload.RenewalResume -> payload.subscription == id
            else -> false
        } }
        val openingPlans = (current.plans.values + historical.plans.values).filter { it.subscription == id && it.implicit }
            .mapTo(mutableSetOf()) { it.id }
        for (ledger in listOf(current, historical)) {
            val registration = ledger.subscriptions[id]?.profile?.registeredOn ?: continue
            for (fact in ledger.facts.activeFacts) {
                val schedule = fact.payload as? LedgerEventPayload.PlanSchedule ?: continue
                if (schedule.subscription == id && schedule.from == registration) openingPlans.add(schedule.plan)
            }
        }
        for (planId in openingPlans) plan(planId)
    }

    private fun category(id: LedgerId) = selectFacts { when (it) {
        is CategoryCreate -> it.category == id
        is CategoryRename -> it.category == id
        is CategoryRemove -> it.category == id
        is CategoryMerge -> it.from == id
        else -> false
    } }

    private fun template(id: String) = selectFacts { when (it) {
        is TemplateDefine -> it.template.id == id
        is TemplateEdit -> it.template.id == id
        else -> false
    } }

    private fun plan(id: LedgerId) = selectFacts { when (it) {
        is LedgerEventPayload.PlanDefine -> it.plan == id
        is LedgerEventPayload.PlanRename -> it.plan == id
        is LedgerEventPayload.PlanPrice -> it.plan == id
        is LedgerEventPayload.PlanSchedule -> it.plan == id
        else -> false
    } }

    private fun settings(keys: Set<String>) = selectFacts { it is SettingSet && it.key in keys }

    private fun financialFacts() {
        do {
            val counts = entitlementIds.size + cashIds.size + purchaseIds.size
            for (fact in facts) when (val payload = fact.payload) {
                is SubscriptionMerge -> if (fact.id in selected || payload.entitlements.any { it in entitlementIds } || payload.cash.any { it in cashIds }) {
                    selected.add(fact.id); entitlementIds.addAll(payload.entitlements); cashIds.addAll(payload.cash); selected.addAll(payload.credits)
                }
                is SubscriptionSplit -> if (fact.id in selected || payload.entitlements.any { it in entitlementIds } || payload.cash.any { it in cashIds }) {
                    selected.add(fact.id); entitlementIds.addAll(payload.entitlements); cashIds.addAll(payload.cash); selected.addAll(payload.credits)
                }
                is LedgerEventPayload.EntitlementChange -> if (payload.target in entitlementIds || payload.sources.any { it in entitlementIds }) {
                    entitlementIds.add(payload.target)
                    entitlementIds.addAll(payload.sources)
                }
                is LedgerEventPayload.AllocationTransfer -> if (payload.entitlement in entitlementIds || payload.destination.reference in entitlementIds) {
                    entitlementIds.add(payload.entitlement)
                    if (payload.destination.kind in setOf(AllocationTargetKind.ENTITLEMENT, AllocationTargetKind.LIFETIME)) {
                        payload.destination.reference?.let(entitlementIds::add)
                    }
                }
                is LedgerEventPayload.AllocationAssign -> if (payload.destination.reference in entitlementIds || payload.cash in cashIds) {
                    cashIds.add(payload.cash)
                    if (payload.destination.kind in setOf(AllocationTargetKind.ENTITLEMENT, AllocationTargetKind.LIFETIME)) {
                        payload.destination.reference?.let(entitlementIds::add)
                    }
                }
                is BundlePurchase -> if (payload.purchase in purchaseIds || payload.cash in cashIds || payload.members.any { it in entitlementIds }) {
                    purchaseIds.add(payload.purchase)
                    cashIds.add(payload.cash)
                    entitlementIds.addAll(payload.members)
                }
                else -> Unit
            }
        } while (counts != entitlementIds.size + cashIds.size + purchaseIds.size)
        selected.addAll(entitlementIds)
        selected.addAll(cashIds)
        for (fact in facts) when (val payload = fact.payload) {
            is LedgerEventPayload.EntitlementChange -> if (payload.target in entitlementIds) selected.add(fact.id)
            is LedgerEventPayload.EntitlementEnd -> if (payload.entitlement in entitlementIds) selected.add(fact.id)
            is LedgerEventPayload.EntitlementPause -> if (payload.entitlement in entitlementIds) selected.add(fact.id)
            is LedgerEventPayload.AllocationAssign -> if (payload.cash in cashIds || payload.destination.reference in entitlementIds) selected.add(fact.id)
            is LedgerEventPayload.AllocationTransfer -> if (payload.entitlement in entitlementIds) selected.add(fact.id)
            is LedgerEventPayload.CashRefund -> if (payload.payment in cashIds || payload.entitlement in entitlementIds) selected.add(fact.id)
            is BundlePurchase -> if (payload.purchase in purchaseIds) {
                selected.add(fact.id)
                selectFacts { it is BundleDefine && it.bundle == payload.bundle || it is BundleDissolve && it.bundle == payload.bundle ||
                    it is BundleMember && it.bundle == payload.bundle }
            }
            is BundleAllocate -> if (payload.purchase in purchaseIds) selected.add(fact.id)
            is MerchantSpend -> if (payload.entitlement in entitlementIds) selected.add(fact.id)
            else -> Unit
        }
        for (fact in facts) when (val payload = fact.payload) {
            is LedgerEventPayload.EntitlementResume -> if (payload.pause in selected) selected.add(fact.id)
            is LedgerEventPayload.AllocationAdjust -> if (payload.allocation in selected) selected.add(fact.id)
            is MerchantCredit -> if (payload.reference in selected) selected.add(fact.id)
            is MerchantSpend -> if (payload.credit in selected) selected.add(fact.id)
            is MerchantWithdraw -> if (payload.credit in selected) selected.add(fact.id)
            is MerchantExpire -> if (payload.credit in selected) selected.add(fact.id)
            else -> Unit
        }
    }

    private fun dependencies() {
        fun requireFact(id: LedgerId?) {
            if (id != null && current.facts.facts[id]?.active != true && historical.facts.facts[id]?.active == true) selected.add(id)
        }
        fun booking(evidence: BookingEvidence?) {
            requireFact(evidence?.quote)
            if (evidence?.currencyVersion != null && current.facts.facts[evidence.currencyVersion]?.active != true) {
                for (fact in historical.facts.activeFacts) {
                    if (fact.payload is LedgerEventPayload.FxSwitch) requireFact(fact.id)
                    if (fact.id == evidence.currencyVersion) break
                }
            }
        }
        fun entitlementOwner(subscription: LedgerId, planId: LedgerId) {
            if (current.subscriptions[subscription]?.removed != false) subscriptionMetadata(subscription)
            if (planId !in current.plans) plan(planId)
        }
        do {
            val count = selected.size
            for (fact in historical.facts.activeFacts) {
                if (fact.id !in selected) continue
                when (val payload = fact.payload) {
                    is SubscriptionCreate -> payload.profile.category?.takeIf { it !in current.categories }?.let(::category)
                    is SubscriptionEdit -> payload.profile.category?.takeIf { it !in current.categories }?.let(::category)
                    is BudgetDefine -> payload.budget.category?.id?.let(::LedgerId)?.takeIf { it !in current.categories }?.let(::category)
                    is TemplateSelect -> payload.templateId?.takeIf { it !in current.templates }?.let(::template)
                    is FieldValue -> if (payload.templateId !in current.templates) template(payload.templateId)
                    is IconSelect -> (payload.icon as? IconReference.Image)?.takeIf { it.hash !in current.icons }?.let { icon ->
                        for (definition in historical.facts.activeFacts) if ((definition.payload as? IconDefine)?.hash == icon.hash) requireFact(definition.id)
                    }
                    is LedgerEventPayload.EntitlementGrant -> entitlementOwner(payload.subscription, payload.plan)
                    is LedgerEventPayload.EntitlementHold -> entitlementOwner(payload.subscription, payload.plan)
                    is LedgerEventPayload.EntitlementTrial -> {
                        entitlementOwner(payload.subscription, payload.plan)
                        payload.convertsTo?.let { entitlementOwner(payload.subscription, it) }
                    }
                    is LedgerEventPayload.EntitlementGrace -> entitlementOwner(payload.subscription, payload.plan)
                    is LedgerEventPayload.CashPay -> {
                        payload.subscription?.takeIf { current.subscriptions[it]?.removed != false }?.let(::subscriptionMetadata)
                        booking(payload.booking)
                    }
                    is LedgerEventPayload.CashRefund -> { booking(payload.booking); requireFact(payload.payment); requireFact(payload.entitlement) }
                    is LedgerEventPayload.EntitlementPause -> requireFact(payload.entitlement)
                    is LedgerEventPayload.EntitlementResume -> requireFact(payload.pause)
                    is LedgerEventPayload.EntitlementEnd -> requireFact(payload.entitlement)
                    is LedgerEventPayload.PlanSchedule -> entitlementOwner(payload.subscription, payload.plan)
                    is LedgerEventPayload.PlanPrice -> {
                        booking(payload.booking)
                        historical.plans[payload.plan]?.let { entitlementOwner(it.subscription, it.id) }
                    }
                    is LedgerEventPayload.EntitlementChange -> {
                        payload.sourceTransfers.forEach { booking(it.booking) }
                        when (val credit = payload.compensation) {
                            is UpgradeCompensation.MoneyCredit -> booking(credit.booking)
                            is UpgradeCompensation.DaysCredit -> { booking(credit.booking); booking(credit.referenceBooking) }
                            UpgradeCompensation.None -> Unit
                        }
                    }
                    is SubscriptionMerge -> {
                        subscriptionMetadata(payload.from); subscriptionMetadata(payload.into)
                        payload.plans.values.forEach(::plan)
                    }
                    is SubscriptionSplit -> {
                        subscriptionMetadata(payload.from); subscriptionMetadata(payload.into)
                        payload.plans.values.forEach(::plan)
                    }
                    is BundleAllocate -> payload.members.forEach { requireFact(it.price) }
                    is MerchantSpend -> { requireFact(payload.credit); requireFact(payload.entitlement); booking(payload.booking) }
                    is MerchantCredit -> { booking(payload.booking); requireFact(payload.reference) }
                    is MerchantExpire -> requireFact(payload.credit)
                    is MerchantWithdraw -> { requireFact(payload.credit); booking(payload.booking) }
                    is SettingSet -> if (payload.key.startsWith("fx.rate.")) (payload.value as? SettingValue.TextValue)?.value?.takeIf { it.isNotBlank() }?.let { requireFact(LedgerId(it)) }
                    else -> Unit
                }
            }
        } while (selected.size != count)
    }
}
