package icu.gxb.subtrace

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.lifecycleScope
import icu.gxb.subtrace.platform.ObserveInstalledApps
import icu.gxb.subtrace.platform.RenewalReminders
import icu.gxb.subtrace.ui.SubTraceApp
import icu.gxb.subtrace.ui.ThemeChoice
import icu.gxb.subtrace.ui.themeChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val requestedSubscription = mutableStateOf<String?>(null)
    private val ledger: LedgerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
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
            val colors = when {
                Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(this)
                Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(this)
                dark -> darkColorScheme(primary = Color(0xffafc6ff))
                else -> lightColorScheme(primary = Color(0xff315da8))
            }
            MaterialTheme(colorScheme = colors) {
                ObserveInstalledApps {
                    SubTraceApp(ledger.store, ledger.state, requestedSubscription.value) { requestedSubscription.value = null }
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
