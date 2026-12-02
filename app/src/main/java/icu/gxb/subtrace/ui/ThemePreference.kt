package icu.gxb.subtrace.ui

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal enum class ThemeChoice(val title: String) { SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色") }

private fun Context.appearance() = getSharedPreferences("appearance", Context.MODE_PRIVATE)
private const val THEME = "theme"
private const val DYNAMIC_COLORS = "dynamic_colors"

@Composable
private fun <T> appearanceValue(key: String, read: SharedPreferences.() -> T): T {
    val prefs = LocalContext.current.appearance()
    var choice by remember(prefs, key) { mutableStateOf(prefs.read()) }
    DisposableEffect(prefs, key) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
            if (changed == key || changed == null) choice = prefs.read()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return choice
}

@Composable
internal fun themeChoice() = appearanceValue(THEME) {
    ThemeChoice.valueOf(getString(THEME, ThemeChoice.SYSTEM.name)!!)
}

@Composable
internal fun dynamicColorsEnabled() = appearanceValue(DYNAMIC_COLORS) { getBoolean(DYNAMIC_COLORS, true) }

@Composable
internal fun ThemeSetting() {
    val prefs = LocalContext.current.appearance()
    val selected = themeChoice()
    val supportsDynamicColors = Build.VERSION.SDK_INT >= 31
    val itemCount = if (supportsDynamicColors) 2 else 1
    var choosingTheme by rememberSaveable { mutableStateOf(false) }
    PreferenceSection("外观") {
        SettingsAction("主题", 0, itemCount, value = selected.title) { choosingTheme = true }
        if (supportsDynamicColors) {
            val enabled = dynamicColorsEnabled()
            SegmentedListItem(
                checked = enabled,
                onCheckedChange = { prefs.edit().putBoolean(DYNAMIC_COLORS, it).apply() },
                modifier = Modifier.fillMaxWidth().semantics { role = Role.Switch },
                shapes = ListItemDefaults.segmentedShapes(1, itemCount),
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                trailingContent = { Switch(checked = enabled, onCheckedChange = null) },
            ) { Text("跟随壁纸动态取色") }
        }
    }
    if (choosingTheme) {
        AlertDialog(
            onDismissRequest = { choosingTheme = false },
            title = { Text("主题") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    for (choice in ThemeChoice.entries) {
                        Row(
                            Modifier.fillMaxWidth().selectable(selected = choice == selected, role = Role.RadioButton) {
                                prefs.edit().putString(THEME, choice.name).apply()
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
}
