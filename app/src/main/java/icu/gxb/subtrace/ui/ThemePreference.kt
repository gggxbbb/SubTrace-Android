package icu.gxb.subtrace.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

internal enum class ThemeChoice(val title: String) { SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色") }

private fun Context.appearance() = getSharedPreferences("appearance", Context.MODE_PRIVATE)
private const val THEME = "theme"

@Composable
internal fun themeChoice(): ThemeChoice {
    val prefs = LocalContext.current.appearance()
    fun read() = ThemeChoice.valueOf(prefs.getString(THEME, ThemeChoice.SYSTEM.name)!!)
    var choice by remember(prefs) { mutableStateOf(read()) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == THEME) choice = read()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return choice
}

@Composable
internal fun ThemeSetting() {
    val prefs = LocalContext.current.appearance()
    val selected = themeChoice()
    val choose: (ThemeChoice) -> Unit = {
        prefs.edit().putString(THEME, it.name).apply()
    }
    SettingsGroup("外观") {
        ConnectedChoices(ThemeChoice.entries, selected, ThemeChoice::title, choose)
    }
}
