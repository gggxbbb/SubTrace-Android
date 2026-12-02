package icu.gxb.subtrace

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import icu.gxb.subtrace.platform.ObserveInstalledApps
import icu.gxb.subtrace.platform.RenewalReminders
import icu.gxb.subtrace.ui.SubTraceApp
import icu.gxb.subtrace.ui.SubTraceTheme
import icu.gxb.subtrace.ui.ThemeChoice
import icu.gxb.subtrace.ui.themeChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val requestedSubscription = mutableStateOf<String?>(null)
    private val ledger: LedgerViewModel by viewModels()
    internal var ledgerShortcut: ((KeyEvent) -> Boolean)? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (hasWindowFocus() && ledgerShortcut?.invoke(event) == true) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        data?.add(KeyboardShortcutGroup("SubTrace", listOf(
            KeyboardShortcutInfo("新建订阅或联合会员", KeyEvent.KEYCODE_N, KeyEvent.META_CTRL_ON),
            KeyboardShortcutInfo("返回", KeyEvent.KEYCODE_ESCAPE, 0),
        )))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) requestedSubscription.value = subscriptionFrom(intent)
        setContent {
            val dark = when (themeChoice()) {
                ThemeChoice.SYSTEM -> isSystemInDarkTheme()
                ThemeChoice.LIGHT -> false
                ThemeChoice.DARK -> true
            }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            SubTraceTheme(dark) {
                ObserveInstalledApps {
                    SubTraceApp(ledger.store, ledger.state, requestedSubscription.value, ledger.pages, ledger.pendingImport) {
                        requestedSubscription.value = null
                    }
                }
            }
        }
        lifecycleScope.launch(Dispatchers.Default) { RenewalReminders.schedule(applicationContext) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedSubscription.value = subscriptionFrom(intent)
    }

    private fun subscriptionFrom(intent: Intent): String? =
        intent.getStringExtra(RenewalReminders.EXTRA_SUBSCRIPTION_ID)
}
