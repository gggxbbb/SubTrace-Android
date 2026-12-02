package icu.gxb.subtrace.platform

import java.time.LocalTime
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReminderTimingTest {
    private val timing = ReminderTiming(LocalTime.of(9, 0), false)
    private val offsets = listOf(3, 0, 7)

    @Test
    fun catchesOnlyTheMostRecentEligibleThreshold() {
        assertNull(timing.dueOffset(8, offsets))
        assertEquals(7, timing.dueOffset(5, offsets))
        assertEquals(3, timing.dueOffset(2, offsets))
        assertEquals(0, timing.dueOffset(0, offsets))
        assertNull(timing.dueOffset(-1, offsets))
        val withOverdue = timing.copy(afterExpiry = true)
        assertEquals(ReminderTiming.OVERDUE, withOverdue.dueOffset(-7, offsets))
        assertNull(withOverdue.dueOffset(-8, offsets))
        assertNull(withOverdue.dueOffset(-1, emptyList()))
    }

    @Test
    fun schedulesAtDeviceLocalTimeAcrossDaylightSaving() {
        val before = ZonedDateTime.parse("2026-03-07T08:53-05:00[America/New_York]")
        val thisMorning = before.withHour(9).withMinute(0)
        assertNull(timing.deliverySlot(before))
        assertEquals(thisMorning, timing.deliverySlot(thisMorning))
        assertEquals(thisMorning, timing.nextScan(before))
        assertEquals(ZonedDateTime.parse("2026-03-08T09:00-04:00[America/New_York]"), timing.nextScan(thisMorning))
    }

    @Test
    fun delayedDailyScanCanDeliverTheMissedEveningWithoutAdvancingTodaysThreshold() {
        val evening = timing.copy(time = LocalTime.of(23, 55))
        val target = ZonedDateTime.parse("2026-12-01T23:55+08:00[Asia/Shanghai]")
        val late = target.plusMinutes(10)
        assertEquals(target, evening.deliverySlot(late, target.toInstant()))
        assertEquals(target, evening.deliverySlot(late, target.minusDays(3).toInstant()))
        assertEquals(7, evening.dueOffset(4, offsets))
        assertNull(evening.deliverySlot(late))
        assertNull(timing.deliverySlot(late, target.toInstant()))
        assertNull(evening.deliverySlot(late, target.plusDays(1).toInstant()))
    }
}
