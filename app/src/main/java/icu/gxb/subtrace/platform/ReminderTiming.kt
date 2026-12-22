package icu.gxb.subtrace.platform

import icu.gxb.subtrace.domain.ReminderPolicy
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.Instant

internal data class ReminderTiming(val time: LocalTime, val afterExpiry: Boolean) {
    fun toPolicy() = ReminderPolicy(time.toSecondOfDay(), afterExpiry)
    fun nextScan(now: ZonedDateTime): ZonedDateTime {
        val date = now.toLocalDate()
        val target = date.atTime(time).atZone(now.zone)
        return if (target.isAfter(now)) target else date.plusDays(1).atTime(time).atZone(now.zone)
    }

    fun deliverySlot(now: ZonedDateTime, scheduledAt: Instant? = null): ZonedDateTime? {
        val date = now.toLocalDate()
        if (!now.isBefore(date.atTime(time).atZone(now.zone))) return now
        if (scheduledAt == null || scheduledAt.isAfter(now.toInstant())) return null
        val originalDate = scheduledAt.atZone(now.zone).toLocalDate()
        if (originalDate.atTime(time).atZone(now.zone).toInstant() != scheduledAt) return null
        return date.minusDays(1).atTime(time).atZone(now.zone)
    }

    fun dueOffset(daysRemaining: Long, offsets: List<Int>): Int? = when {
        offsets.isEmpty() -> null
        daysRemaining < 0 -> OVERDUE.takeIf { afterExpiry && daysRemaining >= -7 }
        else -> offsets.filter { it >= daysRemaining }.minOrNull()
    }

    companion object {
        const val OVERDUE = -1
        val DEFAULT_TIME: LocalTime = LocalTime.of(9, 0)
        fun from(policy: ReminderPolicy) = ReminderTiming(LocalTime.ofSecondOfDay(policy.secondsOfDay.toLong()), policy.afterExpiry)
    }
}
