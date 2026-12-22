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
    val periods = PlanPeriods(this, payments)
    val entered = periods.enteredEnd()
    if (mode == TrackingMode.DATE_ONLY && entered != null && day < entered) return true
    return periods.rows.any { periods.covers(it, day) }
}

internal fun Bundle.isInProgress(day: Long, payments: Collection<Payment>): Boolean = !archived && (
    endDay?.let { day in startDay until it } == true || payments.any {
        it.bundleId == id && it.lifetime && day >= it.startDay && (it.endDay == null || day < it.endDay)
    }
)

internal data class RenewalSchedule(val day: Long, val estimated: Boolean)

internal fun renewalSchedule(subscription: Subscription, payments: Collection<Payment>, today: Long = Long.MAX_VALUE): RenewalSchedule? {
    val periods = PlanPeriods(subscription, payments)
    if (periods.latestLifetime(today) != null) return null
    val nextLifetime = periods.nextLifetime(today)?.startDay
    val confirmed = periods.finiteExpiry(nextLifetime)
    val day = confirmed ?: if (subscription.mode == TrackingMode.CYCLE && subscription.estimateFirstRenewal) {
        Billing.suggestedEnd(subscription.startDay, subscription.cycleUnit, subscription.cycleCount, subscription.startDay)
    } else return null
    if (nextLifetime != null && day >= nextLifetime) return null
    return RenewalSchedule(day, estimated = confirmed == null)
}

internal fun isEstimatedRenewal(subscription: Subscription, payments: Collection<Payment>, today: Long = Long.MAX_VALUE): Boolean =
    renewalSchedule(subscription, payments, today)?.estimated == true

internal fun reminderDate(subscription: Subscription, payments: Collection<Payment>, today: Long = Long.MAX_VALUE): Long? =
    renewalSchedule(subscription, payments, today)?.day
