package icu.gxb.subtrace.platform

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import java.time.Instant
import java.time.temporal.ChronoUnit

internal fun reminderCalendarIntent(start: Instant): Intent =
    Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
        putExtra(CalendarContract.Events.TITLE, "核对订阅")
        putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start.toEpochMilli())
        putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start.plus(15, ChronoUnit.MINUTES).toEpochMilli())
        putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false)
    }

internal fun openReminderCalendar(context: Context, start: Instant): Boolean {
    val intent = reminderCalendarIntent(start)
    if (intent.resolveActivity(context.packageManager) == null) return false
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

internal fun openedReminderCalendarDates(context: Context, ledgerId: String, subscriptionId: String): Set<Long> =
    context.getSharedPreferences("reminder_calendar", Context.MODE_PRIVATE)
        .getStringSet("opened.$ledgerId.$subscriptionId", emptySet()).orEmpty().map(String::toLong).toSet()

internal fun saveOpenedReminderCalendarDates(context: Context, ledgerId: String, subscriptionId: String, days: Set<Long>) {
    context.getSharedPreferences("reminder_calendar", Context.MODE_PRIVATE).edit()
        .putStringSet("opened.$ledgerId.$subscriptionId", days.map(Long::toString).toSet()).apply()
}
