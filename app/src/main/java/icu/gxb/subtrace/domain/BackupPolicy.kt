package icu.gxb.subtrace.domain

import kotlinx.serialization.Serializable

@Serializable
data class BackupPolicy(
    val enabled: Boolean = false,
    val intervalDays: Int = 1,
    val retention: Int = 7,
    val encrypted: Boolean = false,
) {
    init {
        require(intervalDays in 1..30) { "备份间隔须为 1 至 30 天" }
        require(retention in 1..30) { "备份保留数量须为 1 至 30 份" }
    }
}
