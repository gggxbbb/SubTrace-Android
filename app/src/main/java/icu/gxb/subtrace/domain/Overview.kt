package icu.gxb.subtrace.domain

import java.math.BigDecimal
import java.time.LocalDate

internal data class Renewal(val subscription: Subscription, val day: Long)

internal data class Overview(
    val currency: String,
    val todayCost: BigDecimal,
    val monthPaid: BigDecimal,
    val changeFromLastMonth: BigDecimal,
    val recent: Report,
    val activeCount: Int,
    val upcoming: List<Renewal>,
    val overdue: Renewal?,
    val missingPayments: List<Payment>,
)

internal fun ledgerOverview(ledger: LedgerState, today: Long): Overview {
    val date = LocalDate.ofEpochDay(today)
    val month = date.withDayOfMonth(1)
    val previous = date.minusMonths(1)
    val recent = Reports.calculate(ledger, today - 29, today + 1, today)
    val monthPaid = Reports.calculate(ledger, month.toEpochDay(), today + 1, today).totalPaid
    val previousPaid = Reports.calculate(ledger, month.minusMonths(1).toEpochDay(), previous.toEpochDay() + 1, today).totalPaid
    val active = ledger.subscriptions.values.filter { it.status == SubscriptionStatus.ACTIVE }
    val bySubscription = ledger.payments.values.groupBy(Payment::subscriptionId)
    val renewals = active.mapNotNull { subscription ->
        Billing.expiry(subscription, bySubscription[subscription.id].orEmpty(), today)?.let { Renewal(subscription, it) }
    }.sortedWith(compareBy(Renewal::day, { it.subscription.name }, { it.subscription.id }))
    return Overview(
        ledger.fx.baseCurrency, recent.days.last().amortized, monthPaid, monthPaid - previousPaid, recent,
        active.size, renewals.filter { it.day in today..today + 30 },
        renewals.lastOrNull { it.day < today && !it.subscription.autoRenew },
        ledger.payments.values.filter { payment ->
            payment.amount == null && payment.source != PaymentSource.BUNDLE &&
                ledger.subscriptions[payment.subscriptionId]?.status != SubscriptionStatus.ARCHIVED
        }.sortedWith(compareBy(Payment::paidDay, Payment::id)),
    )
}
