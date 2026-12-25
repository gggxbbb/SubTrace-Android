package icu.gxb.subtrace.platform

import icu.gxb.subtrace.data.eventlog.LedgerNoticeKind
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderPlanTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val day = LocalDate.of(2026, 5, 1).toEpochDay()
    private val morning = LocalTime.of(9, 0)
    private val first = reminderMoment(day - 1, morning, zone, zone)
    private val second = first.plusHours(10)
    private val options = ReminderOptions()
    private fun ZonedDateTime.millis() = toInstant().toEpochMilli()
    private val entry = ReminderEntry(
        ReminderCard("renewal", "subscription", "月度会员",
            ReminderProof("ledger", "payment", "revision", day, LedgerNoticeKind.RENEWAL), true),
        listOf(
            ReminderSlot(first.millis(), -2, "morning", true),
            ReminderSlot(second.millis(), -1, "evening", true),
            ReminderSlot(first.plusDays(1).millis(), 0, "today", true),
        ),
        first.plusDays(2).with(LocalTime.MIDNIGHT).millis(),
    )
    private val issued = ReminderResponse(rank = -2, tag = "morning", publishedAt = first.millis(),
        automaticDay = day - 1, automaticCount = 1)

    @Test fun lateDeliveryUsesOneStageAndHonorsTheResponseForThisCycle() {
        val late = entry.decision(ReminderResponse(), second.plusMinutes(5), zone, options)
        assertEquals("evening", late.due?.tag)
        assertEquals("today", late.next?.tag)
        for (response in listOf(issued.copy(dismissed = true), issued.copy(opened = true))) {
            val before = entry.decision(response, first.plusMinutes(15), zone, options)
            assertTrue(before.pending)
            assertNull(before.due)
            assertEquals("evening", entry.decision(response, second, zone, options).due?.tag)
        }
        val closed = entry.decision(issued.copy(closed = true), second, zone, options)
        assertFalse(closed.pending)
        assertNull(closed.due)
        assertNull(closed.next)
        assertFalse(entry.decision(issued, first.plusDays(2), zone, options).pending)
    }

    @Test fun automaticLimitAndLateFirstAlertPreventAnImmediateRepeat() {
        assertNull(entry.decision(issued.copy(automaticCount = 2), second, zone, options).due)
        assertNull(entry.decision(issued.copy(publishedAt = second.minusHours(3).millis()), second, zone, options).due)
        assertEquals("today", entry.decision(issued.copy(automaticCount = 2), first.plusDays(1), zone, options).due?.tag)
    }

    @Test fun snoozeChoicesExcludeDeadlineAndCollapseQuietHours() {
        val late = first.plusDays(1).with(LocalTime.of(23, 45))
        assertTrue(options.snoozeChoices(entry.until, late).isEmpty())
        assertTrue(options.snoozeChoices(entry.until, late.minusMinutes(15)).isEmpty())
        val quiet = options.copy(quiet = true)
        val tonight = first.with(LocalTime.of(21, 45))
        assertEquals(listOf(SnoozeChoice(ReminderAction.HALF_HOUR, first.plusDays(1).with(quiet.quietEnd), true)),
            quiet.snoozeChoices(entry.until, tonight))
        assertTrue(quiet.snoozeChoices(entry.until, tonight.plusDays(1)).isEmpty())
    }

    @Test fun snoozeReplacesTheNextStageAndRespectsQuietHours() {
        val quiet = options.copy(quiet = true)
        val snooze = requireNotNull(quiet.snoozeChoice(ReminderAction.TWO_HOURS, second.plusHours(2))).at
        assertEquals(first.plusDays(1).minusHours(1), snooze)
        assertNull(quiet.snoozeChoice(ReminderAction.TONIGHT, second.plusMinutes(1)))
        val postponed = issued.copy(tag = null, snooze = snooze.millis())
        val waiting = entry.decision(postponed, second.plusHours(4), zone, quiet)
        assertNull(waiting.due)
        assertFalse(waiting.pending)
        assertEquals(snooze.millis(), waiting.next?.at)
        val delivered = requireNotNull(entry.decision(postponed, snooze, zone, quiet).due)
        assertEquals(-1L, delivered.rank)
        val receipt = issued.copy(rank = delivered.rank, tag = delivered.tag, publishedAt = snooze.millis())
        assertNull(entry.decision(receipt, first.plusDays(1), zone, quiet).due)
        val late = entry.decision(ReminderResponse(), second.plusHours(4), zone, quiet)
        assertEquals(snooze.millis(), late.next?.at)
        assertNull(late.due)
    }

    @Test fun businessDateIsPreservedAcrossTimeZonesAndShortDays() {
        val ny = ZoneId.of("America/New_York")
        val times = importantReminderMoments(day, morning, options, zone, ny)
        assertEquals(listOf(19, 9), times.map { it.hour })
        assertTrue(times.all { it.withZoneSameInstant(zone).toLocalDate().toEpochDay() == day - 1 })
        assertTrue(times.first() < times.last())
        val gap = LocalDate.of(2026, 3, 8).toEpochDay()
        assertEquals(3, reminderMoment(gap, LocalTime.of(2, 30), ny, ny).hour)
        assertEquals(listOf(first), importantReminderMoments(day, morning, options.copy(evening = morning.plusHours(3)), zone, zone))
    }
}
