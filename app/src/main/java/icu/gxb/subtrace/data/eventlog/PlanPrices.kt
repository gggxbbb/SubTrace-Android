package icu.gxb.subtrace.data.eventlog

internal data class EffectivePlanPrice(val fact: EffectiveFact, val price: LedgerEventPayload.PlanPrice)

internal fun LedgerEventPayload.PlanPrice.recordKey(): String = "${plan.value}/${term.unit.name}/${term.count}/${from.value}"

/** 同一个套餐、周期和生效日以前后版本的确定顺序选择当前标准价。较早的价格事实仍保留供历史购买引用。 */
internal fun CompiledFacts.effectivePlanPrices(): List<EffectivePlanPrice> = activeFacts.mapNotNull { fact ->
    (fact.payload as? LedgerEventPayload.PlanPrice)?.let { EffectivePlanPrice(fact, it) }
}.groupBy { Triple(it.price.plan, it.price.term, it.price.from) }.values.map { entries ->
    entries.maxBy { it.fact.position }
}.sortedWith(compareBy({ it.price.from.day }, { it.price.plan.value }, { it.price.term.unit }, { it.price.term.count }))

internal fun Iterable<EffectivePlanPrice>.priceOn(plan: LedgerId, term: BillingPeriod, day: Long): EffectivePlanPrice? =
    filter { it.price.plan == plan && it.price.term == term && it.price.from.day.toEpochDay() <= day }.maxByOrNull { it.price.from.day }
