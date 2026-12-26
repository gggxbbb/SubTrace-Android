package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.ServiceTerm
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.domain.editableServiceDates
import icu.gxb.subtrace.domain.inferredTerm
import java.time.LocalDate

internal data class ServiceDefaults(
    val plan: String,
    val term: ServiceTerm?,
    val lifetime: Boolean,
    val price: RecordedAmount.Known?,
)

internal fun CompiledLedger.serviceDefaults(subscription: Subscription, day: Long): ServiceDefaults {
    val owner = LedgerId(subscription.id)
    val primary = entitlements.values.filter { it.subscription == owner && it.definition.coverage == CoverageKind.PRIMARY }
    val order = compareBy<EntitlementTimeline>({ it.definition.start }, { it.id.value })
    val service = primary.filter { it.activeOn(day) }.maxWithOrNull(order)
        ?: primary.filter { it.definition.start <= day }.maxWithOrNull(order)
        ?: primary.minWithOrNull(order)
    val rule = LedgerQueries(this).billingRuleOn(owner, day)
    val definition = service?.definition
    val planId = definition?.conversionPlan ?: definition?.plan ?: rule?.plan
    val plan = plans[planId]
    val lifetime = service?.lifetime == true
    val history = facts.effectivePlanPrices()
    val period = definition?.period ?: rule?.term?.takeIf {
        rule.plan == planId && (subscription.mode == TrackingMode.CYCLE || history.priceOn(rule.plan, it, day) != null)
    } ?: definition?.takeIf {
        it.source == EntitlementSource.GRANT && it.end != null && it.start < it.end &&
            it.start in editableServiceDates && it.end in editableServiceDates && upgrades.none { change -> change.target == it.id }
    }?.let {
        val term = inferredTerm(LocalDate.ofEpochDay(it.start), LocalDate.ofEpochDay(requireNotNull(it.end)))
        BillingPeriod(term.unit.eventUnit(), term.count)
    }
    val term = period?.takeUnless { lifetime }?.let { ServiceTerm(it.unit.screenUnit(), it.count) }
    val price = if (period == null || planId == null) null else history.priceOn(planId, period, day)?.price
    // 在订阅资料登记的通用标准价只适用于原套餐，不推断促销付款或升级后的价格。
    val original = subscription.standardPrice?.takeIf {
        price == null && (term == null || term == ServiceTerm(subscription.cycleUnit, subscription.cycleCount)) &&
            primary.none { timeline -> timeline.definition.start < (definition?.start ?: day) && timeline.definition.plan != planId }
    }
    return ServiceDefaults(plan?.takeUnless { it.implicit }?.name.orEmpty(), term, lifetime,
        price?.amount as? RecordedAmount.Known ?: original?.let { RecordedAmount.Known(DecimalValue(it.amount), CurrencyCode(it.currency)) })
}
