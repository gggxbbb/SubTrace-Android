package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.BackupPolicy

internal const val BACKUP_ENABLED = "backup.enabled"
internal const val BACKUP_INTERVAL = "backup.interval_days"
internal const val BACKUP_RETENTION = "backup.retention"

internal fun backupPolicy(settings: Map<String, SettingValue>): BackupPolicy {
    val defaults = BackupPolicy()
    fun integer(key: String, default: Int): Int {
        val setting = settings[key] ?: return default
        require(setting is SettingValue.IntegerValue && setting.value in 1..30) { "备份设置数值无效：$key" }
        return setting.value
    }
    val enabled = settings[BACKUP_ENABLED]?.let {
        require(it is SettingValue.BooleanValue) { "自动备份开关无效" }
        it.value
    } ?: defaults.enabled
    return BackupPolicy(enabled, integer(BACKUP_INTERVAL, defaults.intervalDays), integer(BACKUP_RETENTION, defaults.retention))
}
