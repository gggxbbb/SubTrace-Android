package icu.gxb.subtrace.domain

import java.time.LocalDate

internal val editableYears = 1900..2100
internal val editableServiceDates =
    LocalDate.of(editableYears.first, 1, 1).toEpochDay()..LocalDate.of(editableYears.last, 12, 31).toEpochDay()

internal val Subscription.includedInReports: Boolean
    get() = reportIncluded ?: (status != SubscriptionStatus.ARCHIVED)

internal fun Subscription.withStatus(next: SubscriptionStatus): Subscription =
    copy(status = next, reportIncluded = if (next == SubscriptionStatus.ARCHIVED) includedInReports else reportIncluded)

internal fun Subscription.isEffectiveOn(day: Long, payments: Collection<Payment>): Boolean {
    if (status != SubscriptionStatus.ACTIVE) return false
    if (mode == TrackingMode.DATE_ONLY && expiryDay != null && day < expiryDay) return true
    return payments.any { it.subscriptionId == id && day in it.startDay until it.endDay }
}

internal fun isEstimatedRenewal(subscription: Subscription, payments: Collection<Payment>): Boolean =
    subscription.estimateFirstRenewal && subscription.mode == TrackingMode.CYCLE &&
        Billing.expiry(subscription, payments) == null

internal fun reminderDate(subscription: Subscription, payments: Collection<Payment>): Long? {
    val confirmed = Billing.expiry(subscription, payments)
    if (confirmed != null) return confirmed
    if (subscription.mode != TrackingMode.CYCLE || !subscription.estimateFirstRenewal) return null
    return Billing.advance(subscription.startDay, subscription.cycleUnit, subscription.cycleCount)
}
