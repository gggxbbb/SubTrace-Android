package icu.gxb.subtrace.domain

import java.math.BigDecimal
import java.time.LocalDate

internal data class Renewal(val subscription: Subscription, val day: Long, val estimated: Boolean = false)

internal data class Overview(
    val currency: String,
    val todayCost: BigDecimal,
    val monthPaid: BigDecimal,
    val changeFromLastMonth: BigDecimal,
    val recent: Report,
    val activeIds: Set<String>,
    val upcoming: List<Renewal>,
    val overdue: Renewal?,
    val month: Report,
    val changeKnown: Boolean = true,
) {
    val activeCount: Int get() = activeIds.size
}

internal fun ledgerOverview(ledger: LedgerState, today: Long): Overview {
    val date = LocalDate.ofEpochDay(today)
    val month = date.withDayOfMonth(1)
    val previous = date.minusMonths(1)
    val recent = Reports.calculate(ledger, today - 29, today + 1)
    val monthly = Reports.calculate(ledger, month.toEpochDay(), today + 1)
    val previousPaid = Reports.calculate(ledger, month.minusMonths(1).toEpochDay(), previous.toEpochDay() + 1).totalPaid
    val active = ledger.subscriptions.values.filter { it.status == SubscriptionStatus.ACTIVE }
    val bySubscription = ledger.payments.values.groupBy(Payment::subscriptionId)
    val activeIds = active.filter { subscription ->
        subscription.isEffectiveOn(today, bySubscription[subscription.id].orEmpty())
    }.mapTo(mutableSetOf(), Subscription::id)
    val renewals = active.mapNotNull { subscription ->
        val payments = bySubscription[subscription.id].orEmpty()
        renewalSchedule(subscription, payments, today)?.let { Renewal(subscription, it.day, it.estimated) }
    }.sortedWith(compareBy(Renewal::day, { it.subscription.name }, { it.subscription.id }))
    return Overview(
        ledger.fx.baseCurrency, recent.days.last().amortized, monthly.totalPaid, monthly.totalPaid - previousPaid, recent,
        activeIds,
        renewals.filter { it.day in (today + 1)..(today + 30) },
        renewals.lastOrNull { it.day <= today },
        monthly,
    )
}
