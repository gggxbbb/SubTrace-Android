package icu.gxb.subtrace.platform

import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

internal object BeijingCalendar {
    val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    fun today(clock: Clock = Clock.systemUTC()): Long = LocalDate.now(clock.withZone(zone)).toEpochDay()
}
