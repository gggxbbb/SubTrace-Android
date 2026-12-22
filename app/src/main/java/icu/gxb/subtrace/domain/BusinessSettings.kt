package icu.gxb.subtrace.domain

import java.time.ZoneId
import kotlinx.serialization.Serializable

private val businessZones = ZoneId.getAvailableZoneIds()

@Serializable
data class BusinessSettings(val timezone: String = "Asia/Shanghai") {
    init { require(timezone in businessZones) { "业务时区必须为有效的 IANA 时区" } }
    val zone: ZoneId get() = ZoneId.of(timezone)
}
