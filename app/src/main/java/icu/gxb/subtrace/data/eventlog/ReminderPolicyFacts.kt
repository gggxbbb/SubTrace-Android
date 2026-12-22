package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.ReminderPolicy

internal const val REMINDER_TIME = "reminder.seconds_of_day"
internal const val REMINDER_AFTER_EXPIRY = "reminder.after_expiry"

internal fun reminderPolicy(settings: Map<String, SettingValue>): ReminderPolicy {
    val defaults = ReminderPolicy()
    val seconds = settings[REMINDER_TIME]?.let {
        require(it is SettingValue.IntegerValue && it.value in 0..86399) { "提醒时间无效" }
        it.value
    } ?: defaults.secondsOfDay
    val afterExpiry = settings[REMINDER_AFTER_EXPIRY]?.let {
        require(it is SettingValue.BooleanValue) { "到期后提醒设置无效" }
        it.value
    } ?: defaults.afterExpiry
    return ReminderPolicy(seconds, afterExpiry)
}
