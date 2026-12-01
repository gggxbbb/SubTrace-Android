package icu.gxb.subtrace

import android.content.Intent
import android.os.Bundle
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
                    SubTraceApp(ledger.store, ledger.state, requestedSubscription.value, ledger.pages) { requestedSubscription.value = null }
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
