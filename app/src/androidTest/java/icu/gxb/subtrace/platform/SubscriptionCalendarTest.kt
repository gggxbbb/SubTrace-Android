package icu.gxb.subtrace.platform

import android.accounts.Account
import android.accounts.AccountManager
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.R
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.domain.withStatus
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

class SubscriptionCalendarTest {
    private data class CalendarRow(val id: Long, val name: String, val label: String, val access: Int)
    private data class EventRow(val id: Long, val title: String, val start: Long, val end: Long)

    @Test fun managesReadOnlySubscriptionCalendarAndFollowsLedgerChanges() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val account = Account("SubTrace", context.getString(R.string.calendar_account_type))
        val manager = AccountManager.get(context)
        val resolver = context.contentResolver
        val initial = SubscriptionCalendar.status(context)
        assumeFalse("使用尚未启用 SubTrace 日历的测试设备", initial.enabled || account in manager.getAccountsByType(account.type))
        SubscriptionCalendar.permissions.forEach { instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it) }

        fun calendars(): List<CalendarRow> = checkNotNull(resolver.query(Calendars.CONTENT_URI,
            arrayOf(Calendars._ID, Calendars.NAME, Calendars.CALENDAR_DISPLAY_NAME, Calendars.CALENDAR_ACCESS_LEVEL),
            "${Calendars.ACCOUNT_NAME}=? AND ${Calendars.ACCOUNT_TYPE}=?", arrayOf(account.name, account.type), null)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(CalendarRow(cursor.getLong(0), cursor.getString(1), cursor.getString(2), cursor.getInt(3)))
            }
        }

        val marker = newId()
        fun events(calendarId: Long): List<EventRow> = checkNotNull(resolver.query(Events.CONTENT_URI,
            arrayOf(Events._ID, Events.TITLE, Events.DTSTART, Events.DTEND),
            "${Events.CALENDAR_ID}=? AND ${Events.DELETED}=0 AND ${Events.TITLE} LIKE ?",
            arrayOf(calendarId.toString(), "%$marker%"), null)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(EventRow(cursor.getLong(0), cursor.getString(1), cursor.getLong(2), cursor.getLong(3)))
            }
        }

        fun reminders(eventId: Long): List<Int> = checkNotNull(resolver.query(Reminders.CONTENT_URI,
            arrayOf(Reminders.MINUTES, Reminders.METHOD), "${Reminders.EVENT_ID}=?", arrayOf(eventId.toString()), null)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    assertEquals(Reminders.METHOD_ALERT, cursor.getInt(1))
                    add(cursor.getInt(0))
                }
            }.sorted()
        }

        assumeTrue("使用尚未登记 SubTrace 日历的测试设备", calendars().isEmpty())
        val granted = SubscriptionCalendar.status(context)
        assertTrue(granted.permitted)
        assertTrue(granted.available)
        val defaults = setOf(1440, 0)
        assertEquals(defaults, initial.minutes)

        LedgerStore.open(context).use { store ->
            val ledger = store.awaitCompiled()
            val state = store.awaitState()
            val today = LocalDate.now(ledger.timezone).toEpochDay()
            val due = today + 3
            val renewedDue = due + 14
            val timing = ReminderTiming.from(state.reminderPolicy).time
            val subscription = Subscription(newId(), "日历验收会员 $marker", startDay = today - 27, mode = TrackingMode.MANUAL)
            val payment = Payment(newId(), subscription.id, subscription.startDay, subscription.startDay, due,
                state.money("987654", state.fx.baseCurrency, null))
            val renewal = Payment(newId(), subscription.id, today, due, renewedDue,
                state.money("876543", state.fx.baseCurrency, null))
            val renamed = "日历验收会员改名 $marker"

            fun eventStart(day: Long) = reminderMoment(day, timing, ledger.timezone).toInstant().toEpochMilli()

            fun assertExpiry(calendarId: Long, name: String, day: Long, minutes: Set<Int>): EventRow {
                val rows = events(calendarId)
                assertEquals(1, rows.size)
                val row = rows.single()
                assertEquals("$name · 到期", row.title)
                assertFalse(row.title.contains(requireNotNull(payment.amount).amount))
                assertFalse(row.title.contains(requireNotNull(renewal.amount).amount))
                assertEquals(eventStart(day), row.start)
                assertEquals(row.start + 15 * 60_000L, row.end)
                assertEquals(minutes.sorted(), reminders(row.id))
                return row
            }

            try {
                store.update("登记日历验收会员") {
                    it.copy(subscriptions = it.subscriptions + (subscription.id to subscription), payments = it.payments + (payment.id to payment))
                }
                SubscriptionCalendar.enable(context)
                val enabled = SubscriptionCalendar.status(context)
                assertTrue(enabled.enabled)
                assertNull(enabled.problem)
                assertTrue(account in manager.getAccountsByType(account.type))
                assertEquals(1, calendars().size)
                val calendar = calendars().single()
                assertEquals("subscription_reminders", calendar.name)
                assertEquals("订阅提醒", calendar.label)
                assertEquals(Calendars.CAL_ACCESS_READ, calendar.access)
                val initialEvent = assertExpiry(calendar.id, subscription.name, due, defaults)

                SubscriptionCalendar.refresh(context)
                SubscriptionCalendar.enable(context)
                assertEquals(listOf(calendar), calendars())
                assertEquals(initialEvent, assertExpiry(calendar.id, subscription.name, due, defaults))

                val changedMinutes = setOf(60, 0)
                SubscriptionCalendar.setMinutes(context, changedMinutes)
                assertEquals(changedMinutes, SubscriptionCalendar.status(context).minutes)
                assertExpiry(calendar.id, subscription.name, due, changedMinutes)

                store.update("修改日历验收会员名称") {
                    it.copy(subscriptions = it.subscriptions + (subscription.id to requireNotNull(it.subscriptions[subscription.id]).copy(name = renamed)))
                }
                withTimeout(30_000) {
                    while (events(calendar.id).map(EventRow::title) != listOf("$renamed · 到期")) delay(100)
                }
                val renamedEvent = assertExpiry(calendar.id, renamed, due, changedMinutes)
                val ledgerId = ledger.facts.ledgerId.value
                ReminderDevice.rebuild(context, store, 0L)
                val card = withTimeout(30_000) {
                    ReminderDevice.changes(context).first {
                        ReminderDevice.pending(context, ledgerId).any { it.subscriptionId == subscription.id }
                    }
                    ReminderDevice.pending(context, ledgerId).single { it.subscriptionId == subscription.id }
                }
                assertTrue(ReminderDevice.act(context, card, ReminderAction.CLOSE))
                SubscriptionCalendar.refresh(context)
                assertEquals(renamedEvent, assertExpiry(calendar.id, renamed, due, emptySet()))
                SubscriptionCalendar.setMinutes(context, emptySet())
                assertEquals(renamedEvent, assertExpiry(calendar.id, renamed, due, emptySet()))
                SubscriptionCalendar.setMinutes(context, changedMinutes)
                assertEquals(renamedEvent, assertExpiry(calendar.id, renamed, due, emptySet()))

                store.update("登记日历验收会员续费") {
                    it.copy(payments = it.payments + (renewal.id to renewal))
                }
                SubscriptionCalendar.refresh(context)
                val renewed = assertExpiry(calendar.id, renamed, renewedDue, changedMinutes)
                assertFalse(events(calendar.id).any { it.start == eventStart(due) })

                SubscriptionCalendar.setMinutes(context, emptySet())
                assertEquals(emptySet<Int>(), SubscriptionCalendar.status(context).minutes)
                assertExpiry(calendar.id, renamed, renewedDue, emptySet())
                assertTrue(reminders(renewed.id).isEmpty())

                store.update("归档日历验收会员") {
                    it.copy(subscriptions = it.subscriptions + (subscription.id to requireNotNull(it.subscriptions[subscription.id]).withStatus(SubscriptionStatus.ARCHIVED)))
                }
                SubscriptionCalendar.refresh(context)
                assertTrue(events(calendar.id).isEmpty())

                store.update("恢复日历验收会员") {
                    it.copy(subscriptions = it.subscriptions + (subscription.id to requireNotNull(it.subscriptions[subscription.id]).withStatus(SubscriptionStatus.ACTIVE)))
                }
                SubscriptionCalendar.refresh(context)
                assertExpiry(calendar.id, renamed, renewedDue, emptySet())

                store.update("移除日历验收会员") {
                    it.copy(subscriptions = it.subscriptions - subscription.id, payments = it.payments - payment.id - renewal.id)
                }
                SubscriptionCalendar.refresh(context)
                assertTrue(events(calendar.id).isEmpty())

                SubscriptionCalendar.disable(context)
                assertFalse(SubscriptionCalendar.status(context).enabled)
                assertFalse(account in manager.getAccountsByType(account.type))
                assertTrue(calendars().isEmpty())
                assertTrue(events(calendar.id).isEmpty())
            } finally {
                try {
                    SubscriptionCalendar.disable(context)
                } finally {
                    try {
                        SubscriptionCalendar.setMinutes(context, initial.minutes)
                    } finally {
                        store.update("清理日历验收会员") {
                            it.copy(subscriptions = it.subscriptions - subscription.id, payments = it.payments - payment.id - renewal.id)
                        }
                    }
                }
            }
        }
    }
}
