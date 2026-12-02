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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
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
    val choose: (ThemeChoice) -> Unit = {
        prefs.edit().putString(THEME, it.name).apply()
    }
    PreferenceSection("外观") {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ConnectedChoices(ThemeChoice.entries, selected, ThemeChoice::title, onSelect = choose)
                if (Build.VERSION.SDK_INT >= 31) {
                    val enabled = dynamicColorsEnabled()
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.small).toggleable(
                            value = enabled, role = Role.Switch,
                            onValueChange = { prefs.edit().putBoolean(DYNAMIC_COLORS, it).apply() },
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("跟随壁纸动态取色", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Switch(checked = enabled, onCheckedChange = null)
                    }
                }
            }
        }
    }
}
