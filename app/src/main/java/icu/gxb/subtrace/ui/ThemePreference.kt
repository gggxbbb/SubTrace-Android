package icu.gxb.subtrace.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.domain.LedgerTheme
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.StartupPage

internal val StartupPage.title: String get() =
    if (this == StartupPage.SUBSCRIPTIONS) "全部订阅" else Page.valueOf(name).title

internal val LedgerTheme.title: String get() = when (this) {
    LedgerTheme.SYSTEM -> "跟随系统"
    LedgerTheme.LIGHT -> "浅色"
    LedgerTheme.DARK -> "深色"
}

@Composable
internal fun ThemeSetting(state: LedgerState, actions: LedgerActions) {
    val selected = state.presentation.theme
    val supportsDynamicColors = Build.VERSION.SDK_INT >= 31
    val itemCount = if (supportsDynamicColors) 3 else 2
    var choosingTheme by rememberSaveable { mutableStateOf(false) }
    var choosingPage by rememberSaveable { mutableStateOf(false) }
    PreferenceSection("外观") {
        SettingsAction("主题", 0, itemCount, value = selected.title) { choosingTheme = true }
        if (supportsDynamicColors) {
            val enabled = state.presentation.dynamicColors
            SegmentedListItem(
                checked = enabled,
                onCheckedChange = { checked -> actions.updatePresentation("修改动态取色") { it.copy(dynamicColors = checked) } },
                modifier = Modifier.fillMaxWidth().semantics { role = Role.Switch },
                shapes = ListItemDefaults.segmentedShapes(1, itemCount),
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                trailingContent = { Switch(checked = enabled, onCheckedChange = null) },
            ) { Text("跟随壁纸动态取色") }
        }
        SettingsAction("启动页面", itemCount - 1, itemCount, value = StartupPage.valueOf(state.presentation.defaultPage).title) { choosingPage = true }
    }
    if (choosingTheme) {
        AlertDialog(
            onDismissRequest = { choosingTheme = false },
            title = { Text("主题") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    for (choice in LedgerTheme.entries) {
                        Row(
                            Modifier.fillMaxWidth().selectable(selected = choice == selected, role = Role.RadioButton) {
                                actions.updatePresentation("修改应用主题") { it.copy(theme = choice) }
                                choosingTheme = false
                            }.heightIn(min = 48.dp).padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = choice == selected, onClick = null)
                            Text(choice.title, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosingTheme = false }) { Text("取消") } },
        )
    }
    if (choosingPage) {
        AlertDialog(onDismissRequest = { choosingPage = false }, title = { Text("启动页面") }, text = {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val style = MaterialTheme.typography.bodyLarge
                val longest = StartupPage.entries.maxOf { it.title.length }
                val optionWidth = 32.dp + with(LocalDensity.current) { style.fontSize.toDp() } * longest
                val columns = if (maxHeight < 48.dp * StartupPage.entries.size && maxWidth >= optionWidth * 2) 2 else 1
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    for (pages in StartupPage.entries.chunked(columns)) Row(Modifier.fillMaxWidth()) {
                        for (page in pages) {
                            val checked = page.name == state.presentation.defaultPage
                            Row(Modifier.weight(1f).selectable(selected = checked, role = Role.RadioButton) {
                                actions.updatePresentation("修改启动页面") { it.copy(defaultPage = page.name) }
                                choosingPage = false
                            }.heightIn(min = 48.dp).padding(horizontal = if (columns == 2) 2.dp else 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(if (columns == 2) 4.dp else 12.dp)) {
                                RadioButton(selected = checked, onClick = null)
                                Text(page.title, style = style)
                            }
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { choosingPage = false }) { Text("取消") } })
    }
}
