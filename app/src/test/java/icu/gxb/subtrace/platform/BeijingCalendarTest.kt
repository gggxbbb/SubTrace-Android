package icu.gxb.subtrace.platform

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class BeijingCalendarTest {
    @Test
    fun businessDateChangesAtBeijingMidnightRegardlessOfClockZone() {
        val clockZone = ZoneId.of("America/Los_Angeles")
        val before = Clock.fixed(Instant.parse("2026-12-01T15:59:59Z"), clockZone)
        val after = Clock.fixed(Instant.parse("2026-12-01T16:00:00Z"), clockZone)
        assertEquals(LocalDate.of(2026, 12, 1).toEpochDay(), BeijingCalendar.today(before))
        assertEquals(LocalDate.of(2026, 12, 2).toEpochDay(), BeijingCalendar.today(after))
    }
}
