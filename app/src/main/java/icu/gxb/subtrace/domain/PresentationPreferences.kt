package icu.gxb.subtrace.domain

import kotlinx.serialization.Serializable
import java.time.LocalDate

@Serializable
enum class LedgerTheme { SYSTEM, LIGHT, DARK }

@Serializable
data class DirectoryPreferences(
    val cards: Boolean = false,
    val filter: String = "ALL",
    val categoryId: String = "",
    val sort: String = "ATTENTION",
    val ascending: Boolean = true,
) {
    init {
        require(filter in setOf("ALL", "ACTIVE", "DUE", "EXPIRED", "CANCELLED", "ARCHIVED")) { "订阅筛选设置无效" }
        require(sort in setOf("ATTENTION", "EXPIRY", "NAME", "DAILY", "MONTHLY")) { "订阅排序设置无效" }
    }
}

@Serializable
data class ReportPreferences(
    val period: String = "MONTH",
    val wholePeriod: Boolean = false,
    val customStartDay: Long? = null,
    val customEndDay: Long? = null,
) {
    init {
        require(period in setOf("MONTH", "YEAR", "CUSTOM")) { "报表期间设置无效" }
        customStartDay?.let(LocalDate::ofEpochDay)
        customEndDay?.let(LocalDate::ofEpochDay)
    }
}

@Serializable
data class PresentationPreferences(
    val theme: LedgerTheme = LedgerTheme.SYSTEM,
    val dynamicColors: Boolean = true,
    val directory: DirectoryPreferences = DirectoryPreferences(),
    val defaultPage: String = "SUBSCRIPTIONS",
    val reports: ReportPreferences = ReportPreferences(),
) {
    init { require(defaultPage in setOf("SUBSCRIPTIONS", "BUNDLES", "REPORTS")) { "导航设置无效" } }
}
