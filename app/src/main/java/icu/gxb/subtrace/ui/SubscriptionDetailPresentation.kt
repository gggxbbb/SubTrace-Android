package icu.gxb.subtrace.ui

import icu.gxb.subtrace.data.eventlog.BillingPeriod
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.CoverageKind
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.data.eventlog.RefundPurpose
import icu.gxb.subtrace.data.eventlog.effectivePlanPrices
import icu.gxb.subtrace.data.eventlog.eventUnit
import icu.gxb.subtrace.data.eventlog.priceOn
import icu.gxb.subtrace.data.eventlog.totalValue
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PlanPeriods
import icu.gxb.subtrace.domain.RenewalSchedule
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.TrackingMode
import java.math.BigDecimal
import java.math.RoundingMode

internal data class SubscriptionDetailLine(val label: String, val value: String)

/** 只登记到期日时，付款记录可在尚无完整服务区间时提供显示日期。 */
internal fun List<Payment>.recordedExpiry(): Long? =
    singleOrNull()?.takeIf { it.onlyExpiry }?.endDay

internal data class SubscriptionDetailPresentation(
    val coverage: SubscriptionCoveragePresentation,
    val editableLifetimeId: String?,
    val paymentSummary: List<SubscriptionDetailLine>,
    val todayCost: String?,
    val serviceDetails: List<SubscriptionDetailLine>,
    val reminderDetails: List<SubscriptionDetailLine>,
    val profileDetails: List<SubscriptionDetailLine>,
)

internal class SubscriptionDetailQueries(private val compiled: CompiledLedger) {
    private val queries = LedgerQueries(compiled)
    private val prices by lazy { compiled.facts.effectivePlanPrices() }

    fun prepare(
        subscription: Subscription,
        payments: List<Payment>,
        today: Long,
        baseCurrency: String,
    ): SubscriptionDetailPresentation {
        val owner = LedgerId(subscription.id)
        val periods = PlanPeriods(subscription, payments)
        val active = queries.activeOn(owner, today)
        val expiry = queries.coverageEnd(owner, today)
        val renewal = queries.renewalDate(owner, today)?.let { RenewalSchedule(it, expiry == null) }
        val nextStart = queries.nextServiceStart(owner, today).takeIf { !active && (expiry == null || expiry <= today) }
        val upcomingLifetime = periods.nextLifetime(today)
        val lifetime = periods.latestLifetime(today) ?: upcomingLifetime.takeIf { expiry == null && renewal == null }
        val editableLifetime = lifetime?.takeUnless { it.endDay?.let { end -> end <= today } == true }
        val todayCost = queries.costOn(owner, today)?.let { ledgerValueText(it, baseCurrency) }

        val currentPlan = periods.currentPlan(today)
        val activeEntitlements = compiled.entitlements.values.filter { it.subscription == owner && it.activeOn(today) }
        val currentPlanId = activeEntitlements.filter {
            compiled.plans[it.definition.plan]?.name == currentPlan.name
        }.maxByOrNull { it.definition.start }?.definition?.plan
            ?: compiled.plans.values.firstOrNull { it.subscription == owner && it.name == currentPlan.name }?.id
        val priceTerm = currentPlan.term?.let { BillingPeriod(it.unit.eventUnit(), it.count) }
            ?: BillingPeriod(subscription.cycleUnit.eventUnit(), subscription.cycleCount)
        val standard = currentPlanId?.let { prices.priceOn(it, priceTerm, today)?.price?.amount }
        val currentEntitlement = activeEntitlements.filter { it.definition.coverage == CoverageKind.PRIMARY }
            .maxByOrNull { it.definition.start }
        val currentPeriod = currentEntitlement?.takeUnless { it.definition.unknownStart || it.lifetime }?.let { entitlement ->
            val start = entitlement.definition.start
            val end = entitlement.actualEnd
            if (end != null && end > start) {
                SubscriptionPeriodPresentation(servicePeriodText(start, end), (today - start).toFloat() / (end - start).toFloat())
            } else null
        }
        val lifetimeTimeline = lifetime?.let { compiled.entitlements[LedgerId(it.id)] }
        val lifetimeEnd = if (lifetimeTimeline != null) lifetimeTimeline.actualEnd else lifetime?.endDay
        val displayExpiry = expiry ?: payments.recordedExpiry()
        val status = when {
            subscription.status != SubscriptionStatus.ACTIVE -> statusText(subscription.status)
            lifetimeEnd?.let { it <= today } == true -> "权益已结束"
            lifetime != null && active -> "今日有效"
            lifetime != null -> "等待服务开始"
            nextStart != null -> "等待已购服务开始"
            displayExpiry == null -> "待登记服务区间"
            displayExpiry <= today -> "已到期"
            active -> "今日有效"
            else -> "等待服务开始"
        }
        val coverage = SubscriptionCoveragePresentation(
            plan = currentPlan.name.takeIf { it != subscription.name && it.isNotBlank() },
            status = status,
            headline = when {
                lifetime != null -> "终身权益"
                nextStart != null -> "已预购"
                displayExpiry != null && displayExpiry > today -> "距到期 ${displayExpiry - today} 天"
                displayExpiry == today -> "今天到期"
                displayExpiry != null -> "已到期"
                renewal?.estimated == true && subscription.status == SubscriptionStatus.ACTIVE -> "预计续费"
                subscription.status == SubscriptionStatus.ACTIVE -> "待登记到期日"
                else -> status
            },
            dates = when {
                lifetime != null -> servicePeriodText(lifetimeTimeline?.definition?.start ?: lifetime.startDay, lifetimeEnd)
                nextStart != null -> "${dateText(nextStart)} 开始"
                displayExpiry != null -> "${dateText(displayExpiry)} 到期"
                renewal?.estimated == true && subscription.status == SubscriptionStatus.ACTIVE -> dateText(renewal.day)
                else -> null
            },
            currentPeriod = currentPeriod,
        )
        val serviceDetails = buildList {
            if (subscription.mode == TrackingMode.DATE_ONLY) {
                subscription.expiryDay?.takeIf { it != expiry }?.let { add(SubscriptionDetailLine("手填到期日", dateText(it))) }
            } else if (payments.none { it.onlyExpiry && it.startDay == subscription.startDay }) {
                add(SubscriptionDetailLine("开始日期", dateText(subscription.startDay)))
            }
            currentPlan.term?.let { term -> add(SubscriptionDetailLine("计费周期", cycleFrequency(term.unit, term.count))) }
            if (standard != null) {
                add(SubscriptionDetailLine("标准价", when (standard) {
                    is RecordedAmount.Known -> displayAmount(standard.value.number, standard.currency.value)
                    RecordedAmount.UserUnknown -> "未知"
                    RecordedAmount.Pending -> "待确认"
                }))
            } else currentPlan.standardPrice?.let { add(SubscriptionDetailLine("标准价", moneyText(it))) }
        }
        val reminderDetails = buildList {
            if (lifetime == null) {
                upcomingLifetime?.let { add(SubscriptionDetailLine("终身权益生效日", dateText(it.startDay))) }
                add(SubscriptionDetailLine("到期提醒",
                    subscription.remindDays.takeIf { it.isNotEmpty() }?.joinToString("、") { "${it} 天" } ?: "关闭"))
            }
        }
        val profileDetails = buildList {
            if (subscription.category.isNotEmpty()) add(SubscriptionDetailLine("分类", subscription.category))
            subscription.merchant?.let { add(SubscriptionDetailLine("商户", it)) }
            subscription.account?.let { add(SubscriptionDetailLine("账号标识", it)) }
            subscription.url?.let { add(SubscriptionDetailLine("服务网址", it)) }
            if (subscription.note.isNotBlank()) add(SubscriptionDetailLine("备注", subscription.note))
            if (subscription.aliases.isNotEmpty()) add(SubscriptionDetailLine("历史订阅名称", subscription.aliases.joinToString("、")))
        }
        return SubscriptionDetailPresentation(
            coverage, editableLifetime?.id, paymentSummary(owner, baseCurrency), todayCost,
            serviceDetails, reminderDetails, profileDetails,
        )
    }

    fun remainingDetails(id: String, today: Long, baseCurrency: String): List<SubscriptionDetailLine> = buildList {
        queries.remainingDailySegments(LedgerId(id), today).filter { it.days > 0 }.forEachIndexed { index, metric ->
            val daily = metric.cost.known.divide(BigDecimal.valueOf(metric.days), 18, RoundingMode.HALF_UP)
            val amount = displayAmount(daily, baseCurrency)
            val text = if (metric.cost.complete) "$amount / 天" else "已知 $amount / 天 · ${metric.cost.unknown.size} 项金额未知"
            val label = if (index == 0) "已购权益剩余日均" else "后续已购权益日均"
            add(SubscriptionDetailLine(label, if (metric.planned) "${dateText(metric.covered.start)} 起 · $text" else text))
            add(SubscriptionDetailLine("有效服务天数", "${metric.days} 天"))
        }
    }

    private fun paymentSummary(owner: LedgerId, baseCurrency: String): List<SubscriptionDetailLine> {
        val personal = compiled.cash.values.filter { it.subscription == owner && it.bundle == null }
        val personalIds = personal.mapTo(mutableSetOf()) { it.id }
        val shares = compiled.allocations.filter { allocation -> compiled.cash[allocation.cash]?.bundle != null &&
            compiled.entitlements[allocation.destination.reference]?.subscription == owner }
        val personalRefunds = compiled.refunds.values.filter { refund ->
            refund.purpose != RefundPurpose.MERCHANT_BALANCE && (refund.payment in personalIds || refund.owner == owner) }
        val shareRefunds = compiled.refunds.values.filter { refund -> refund.purpose != RefundPurpose.MERCHANT_BALANCE &&
            shares.any { it.cash == refund.payment && it.destination.reference == refund.entitlement } }
        return buildList {
            if (personal.isNotEmpty()) add(SubscriptionDetailLine("已记录实付", ledgerValueText(compiled.exchange.displayValue(
                personal.map { it.value }.totalValue() - personalRefunds.map { it.value }.totalValue()), baseCurrency)))
            if (shares.isNotEmpty()) add(SubscriptionDetailLine("联合会员分摊", ledgerValueText(compiled.exchange.displayValue(
                shares.map { it.amount }.totalValue() - shareRefunds.map { it.value }.totalValue()), baseCurrency)))
        }
    }

    private fun statusText(status: SubscriptionStatus): String = when (status) {
        SubscriptionStatus.ACTIVE -> "进行中"
        SubscriptionStatus.CANCELLED -> "已取消"
        SubscriptionStatus.ARCHIVED -> "已归档"
    }
}
