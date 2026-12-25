package icu.gxb.subtrace.platform

import android.accounts.Account
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import java.time.Duration
import java.time.ZoneId

internal class SubscriptionCalendarProvider(context: Context, private val account: Account) {
    private val resolver = context.contentResolver
    private val calendars = owned(Calendars.CONTENT_URI)
    private val events = owned(Events.CONTENT_URI)
    private val reminders = owned(Reminders.CONTENT_URI)
    private val calendarSelection = "${Calendars.ACCOUNT_NAME}=? AND ${Calendars.ACCOUNT_TYPE}=? AND ${Calendars.NAME}=?"
    private val calendarArgs = arrayOf(account.name, account.type, CALENDAR_NAME)

    fun sync(entries: List<CalendarItem>, zone: ZoneId, minutes: Set<Int>) {
        require(entries.all { it.key.isNotEmpty() })
        require(entries.map { it.key }.toSet().size == entries.size)
        require(minutes.size <= MAX_REMINDERS && minutes.all { it >= 0 })
        val (calendar, duplicates) = ensureCalendar(zone)
        reconcile(calendar, entries, zone, minutes)
        for (duplicate in duplicates) {
            check(resolver.delete(ContentUris.withAppendedId(calendars, duplicate), null, null) == 1)
        }
    }

    fun clear() {
        resolver.delete(calendars, calendarSelection, calendarArgs)
    }

    private fun owned(uri: Uri): Uri = uri.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(Calendars.ACCOUNT_NAME, account.name)
        .appendQueryParameter(Calendars.ACCOUNT_TYPE, account.type)
        .build()

    private fun ensureCalendar(zone: ZoneId): Pair<Long, List<Long>> {
        val expected = ContentValues().apply {
            put(Calendars.CALENDAR_DISPLAY_NAME, "订阅提醒")
            put(Calendars.OWNER_ACCOUNT, account.name)
            put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_READ)
            put(Calendars.SYNC_EVENTS, 1)
            put(Calendars.CALENDAR_TIME_ZONE, zone.id)
            put(Calendars.MAX_REMINDERS, MAX_REMINDERS)
            put(Calendars.ALLOWED_REMINDERS, Reminders.METHOD_ALERT.toString())
        }
        val columns = arrayOf(Calendars._ID, *expected.keySet().sorted().toTypedArray())
        checkNotNull(resolver.query(calendars, columns, calendarSelection, calendarArgs, "${Calendars._ID} ASC")).use { rows ->
            if (rows.moveToFirst()) {
                val id = rows.getLong(0)
                val changed = (1 until columns.size).any { rows.getString(it) != expected.getAsString(columns[it]) }
                if (changed) {
                    check(resolver.update(ContentUris.withAppendedId(calendars, id), expected, null, null) == 1)
                }
                val duplicates = buildList { while (rows.moveToNext()) add(rows.getLong(0)) }
                return id to duplicates
            }
        }
        val values = ContentValues(expected).apply {
            put(Calendars.NAME, CALENDAR_NAME)
            put(Calendars.ACCOUNT_NAME, account.name)
            put(Calendars.ACCOUNT_TYPE, account.type)
            put(Calendars.CALENDAR_COLOR, 0xFF546E7A.toInt())
            put(Calendars.VISIBLE, 1)
        }
        return ContentUris.parseId(checkNotNull(resolver.insert(calendars, values))) to emptyList()
    }

    private data class StoredEvent(
        val id: Long,
        val key: String?,
        val title: String?,
        val start: Long,
        val end: Long,
        val zone: String?,
        val endZone: String?,
        val allDay: Boolean,
        val access: Int,
        val deleted: Boolean,
    ) {
        fun matches(entry: CalendarItem, zone: ZoneId): Boolean =
            title == entry.title && start == entry.start && end == entry.start + EVENT_DURATION &&
                this.zone == zone.id && endZone == zone.id && !allDay && access == Events.ACCESS_PRIVATE
    }

    private data class StoredReminder(val id: Long, val minutes: Int, val method: Int)

    private fun loadEvents(calendar: Long): List<StoredEvent> = buildList {
        val columns = arrayOf(Events._ID, Events._SYNC_ID, Events.TITLE, Events.DTSTART, Events.DTEND,
            Events.EVENT_TIMEZONE, Events.EVENT_END_TIMEZONE, Events.ALL_DAY, Events.ACCESS_LEVEL, Events.DELETED)
        checkNotNull(resolver.query(events, columns, "${Events.CALENDAR_ID}=?", arrayOf(calendar.toString()),
            "${Events._ID} ASC")).use { rows ->
            while (rows.moveToNext()) {
                add(StoredEvent(rows.getLong(0), rows.getString(1), rows.getString(2), rows.getLong(3),
                    rows.getLong(4), rows.getString(5), rows.getString(6), rows.getInt(7) != 0,
                    rows.getInt(8), rows.getInt(9) != 0))
            }
        }
    }

    private fun loadReminders(eventIds: List<Long>): Map<Long, List<StoredReminder>> {
        val result = mutableMapOf<Long, MutableList<StoredReminder>>()
        for (ids in eventIds.chunked(100)) {
            val placeholders = ids.joinToString(",") { "?" }
            checkNotNull(resolver.query(reminders, arrayOf(Reminders._ID, Reminders.EVENT_ID, Reminders.MINUTES, Reminders.METHOD),
                "${Reminders.EVENT_ID} IN ($placeholders)", ids.map(Long::toString).toTypedArray(), "${Reminders._ID} ASC")).use { rows ->
                while (rows.moveToNext()) {
                    result.getOrPut(rows.getLong(1)) { mutableListOf() }
                        .add(StoredReminder(rows.getLong(0), rows.getInt(2), rows.getInt(3)))
                }
            }
        }
        return result
    }

    private fun reconcile(calendar: Long, entries: List<CalendarItem>, zone: ZoneId, minutes: Set<Int>) {
        val existing = loadEvents(calendar)
        val live = existing.filter { !it.deleted && it.key != null }.groupBy { it.key }
        val existingReminders = loadReminders(live.values.map { it.first().id })
        val retained = mutableSetOf<Long>()
        val operations = ArrayList<ContentProviderOperation>()
        fun flush() {
            if (operations.isNotEmpty()) {
                resolver.applyBatch(CalendarContract.AUTHORITY, operations)
                operations.clear()
            }
        }
        for (entry in entries) {
            val alerts = if (entry.muted) emptySet() else minutes
            val previous = live[entry.key]?.first()
            if (previous != null) {
                retained += previous.id
                val changes = ArrayList<ContentProviderOperation>()
                if (!previous.matches(entry, zone)) {
                    changes += ContentProviderOperation.newUpdate(ContentUris.withAppendedId(events, previous.id))
                        .withValues(eventValues(calendar, entry, zone)).withExpectedCount(1).build()
                }
                val missing = alerts.toMutableSet()
                for (reminder in existingReminders[previous.id].orEmpty()) {
                    if (reminder.method == Reminders.METHOD_ALERT && missing.remove(reminder.minutes)) continue
                    changes += ContentProviderOperation.newDelete(ContentUris.withAppendedId(reminders, reminder.id))
                        .withExpectedCount(1).build()
                }
                for (minute in missing.sorted()) {
                    changes += reminderInsert(minute).withValue(Reminders.EVENT_ID, previous.id).build()
                }
                for (chunk in changes.chunked(BATCH_SIZE)) {
                    if (operations.size + chunk.size > BATCH_SIZE) flush()
                    operations.addAll(chunk)
                }
            } else {
                if (operations.size + alerts.size + 1 > BATCH_SIZE) flush()
                val index = operations.size
                operations += ContentProviderOperation.newInsert(events)
                    .withValues(eventValues(calendar, entry, zone)).build()
                for (minute in alerts.sorted()) {
                    operations += reminderInsert(minute).withValueBackReference(Reminders.EVENT_ID, index).build()
                }
            }
            if (operations.size >= BATCH_SIZE) flush()
        }
        for (event in existing) {
            if (event.id in retained) continue
            operations += ContentProviderOperation.newDelete(ContentUris.withAppendedId(events, event.id))
                .withExpectedCount(1).build()
            if (operations.size >= BATCH_SIZE) flush()
        }
        flush()
    }

    private fun eventValues(calendar: Long, entry: CalendarItem, zone: ZoneId): ContentValues =
        ContentValues().apply {
            put(Events.CALENDAR_ID, calendar)
            put(Events._SYNC_ID, entry.key)
            put(Events.TITLE, entry.title)
            put(Events.DTSTART, entry.start)
            put(Events.DTEND, entry.start + EVENT_DURATION)
            put(Events.EVENT_TIMEZONE, zone.id)
            put(Events.EVENT_END_TIMEZONE, zone.id)
            put(Events.ALL_DAY, 0)
            put(Events.ACCESS_LEVEL, Events.ACCESS_PRIVATE)
        }

    private fun reminderInsert(minutes: Int): ContentProviderOperation.Builder =
        ContentProviderOperation.newInsert(reminders)
            .withValue(Reminders.MINUTES, minutes)
            .withValue(Reminders.METHOD, Reminders.METHOD_ALERT)

    private companion object {
        const val CALENDAR_NAME = "subscription_reminders"
        const val MAX_REMINDERS = 10
        const val BATCH_SIZE = 80
        val EVENT_DURATION: Long = Duration.ofMinutes(15).toMillis()
    }
}
