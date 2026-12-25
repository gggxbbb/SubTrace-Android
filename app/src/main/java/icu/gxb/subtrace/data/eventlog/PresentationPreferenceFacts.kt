package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.DirectoryPreferences
import icu.gxb.subtrace.domain.LedgerTheme
import icu.gxb.subtrace.domain.PresentationPreferences
import icu.gxb.subtrace.domain.ReportPreferences
import icu.gxb.subtrace.domain.StartupPage
import java.time.LocalDate

internal val initialHomeSetting = SettingSet("navigation.home", SettingValue.TextValue(PresentationPreferences().defaultPage))

internal fun PresentationPreferences.settings(): Map<String, SettingValue> = mapOf(
    "appearance.theme" to SettingValue.TextValue(theme.name),
    "appearance.dynamic_colors" to SettingValue.BooleanValue(dynamicColors),
    "directory.cards" to SettingValue.BooleanValue(directory.cards),
    "directory.filter" to SettingValue.TextValue(directory.filter),
    "directory.category" to SettingValue.TextValue(directory.categoryId),
    "directory.sort" to SettingValue.TextValue(directory.sort),
    "directory.ascending" to SettingValue.BooleanValue(directory.ascending),
    "navigation.home" to SettingValue.TextValue(defaultPage),
    "reports.period" to SettingValue.TextValue(reports.period),
    "reports.whole_period" to SettingValue.BooleanValue(reports.wholePeriod),
    "reports.custom_start" to SettingValue.TextValue(reports.customStartDay?.let { LocalDate.ofEpochDay(it).toString() }.orEmpty()),
    "reports.custom_end" to SettingValue.TextValue(reports.customEndDay?.let { LocalDate.ofEpochDay(it).toString() }.orEmpty()),
)

internal fun presentationPreferences(settings: Map<String, SettingValue>): PresentationPreferences {
    // 旧账本沿用「订阅」时没有保存启动页。新账本在创建时明确写入选择。
    val defaults = PresentationPreferences(defaultPage = StartupPage.SUBSCRIPTIONS.name).settings()
    fun text(key: String): String {
        val value = settings[key] ?: defaults.getValue(key)
        require(value is SettingValue.TextValue) { "账本偏好类型无效：$key" }
        return value.value
    }
    fun flag(key: String): Boolean {
        val value = settings[key] ?: defaults.getValue(key)
        require(value is SettingValue.BooleanValue) { "账本偏好类型无效：$key" }
        return value.value
    }
    return PresentationPreferences(
        LedgerTheme.valueOf(text("appearance.theme")), flag("appearance.dynamic_colors"),
        DirectoryPreferences(flag("directory.cards"), text("directory.filter"), text("directory.category"),
            text("directory.sort"), flag("directory.ascending")),
        text("navigation.home"), ReportPreferences(text("reports.period"), flag("reports.whole_period"),
            text("reports.custom_start").takeIf(String::isNotEmpty)?.let { LocalDate.parse(it).toEpochDay() },
            text("reports.custom_end").takeIf(String::isNotEmpty)?.let { LocalDate.parse(it).toEpochDay() }),
    )
}
