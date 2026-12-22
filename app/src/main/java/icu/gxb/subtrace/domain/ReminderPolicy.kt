package icu.gxb.subtrace.domain

import kotlinx.serialization.Serializable

@Serializable
data class ReminderPolicy(val secondsOfDay: Int = 9 * 60 * 60, val afterExpiry: Boolean = false) {
    init { require(secondsOfDay in 0..86399) { "提醒时间超出一天的范围" } }
}
