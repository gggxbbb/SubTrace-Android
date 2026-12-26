package icu.gxb.subtrace

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import icu.gxb.subtrace.domain.LedgerTheme
import icu.gxb.subtrace.domain.PresentationPreferences
import icu.gxb.subtrace.platform.ObserveInstalledApps
import icu.gxb.subtrace.platform.AgendaWidgets
import icu.gxb.subtrace.platform.RenewalReminders
import icu.gxb.subtrace.platform.ReminderDestination
import icu.gxb.subtrace.platform.ReminderProof
import icu.gxb.subtrace.platform.EXTRA_REMINDER_TOKEN
import icu.gxb.subtrace.platform.EXTRA_REMINDER_LEDGER
import icu.gxb.subtrace.platform.ReminderAction
import icu.gxb.subtrace.platform.ReminderDevice
import icu.gxb.subtrace.ui.SubTraceApp
import icu.gxb.subtrace.ui.SubTraceTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

class MainActivity : ComponentActivity() {
    private val requestedSubscription = mutableStateOf<ReminderDestination?>(null)
    private val ledger: LedgerViewModel by viewModels()
    internal var ledgerShortcut: ((KeyEvent) -> Boolean)? = null

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        if (Build.VERSION.SDK_INT < 31) {
            val mode = base.getSharedPreferences("launch_theme", MODE_PRIVATE).getInt("night", Configuration.UI_MODE_NIGHT_UNDEFINED)
            if (mode != Configuration.UI_MODE_NIGHT_UNDEFINED) {
                applyOverrideConfiguration(Configuration().apply { uiMode = mode })
            }
        }
    }

    private fun syncLaunchTheme(theme: LedgerTheme) {
        if (Build.VERSION.SDK_INT >= 31) {
            val mode = when (theme) {
                LedgerTheme.LIGHT -> UiModeManager.MODE_NIGHT_NO
                LedgerTheme.DARK -> UiModeManager.MODE_NIGHT_YES
                LedgerTheme.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
            }
            requireNotNull(getSystemService(UiModeManager::class.java)).setApplicationNightMode(mode)
        } else {
            val mode = when (theme) {
                LedgerTheme.LIGHT -> Configuration.UI_MODE_NIGHT_NO
                LedgerTheme.DARK -> Configuration.UI_MODE_NIGHT_YES
                LedgerTheme.SYSTEM -> Configuration.UI_MODE_NIGHT_UNDEFINED
            }
            val prefs = getSharedPreferences("launch_theme", MODE_PRIVATE)
            if (mode != prefs.getInt("night", Configuration.UI_MODE_NIGHT_UNDEFINED)) {
                prefs.edit { putInt("night", mode) }
                recreate()
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (hasWindowFocus() && ledgerShortcut?.invoke(event) == true) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (hasWindowFocus() && ledgerShortcut?.invoke(event) == true) return true
        return super.onKeyShortcut(keyCode, event)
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
        requestedSubscription.value = if (savedInstanceState == null) subscriptionFrom(intent) else {
            savedInstanceState.getString("pendingDestination")?.let { Json.decodeFromString<ReminderDestination>(it) }
        }
        setContent {
            val state by ledger.state.collectAsStateWithLifecycle()
            val appearance = state?.presentation ?: PresentationPreferences()
            LaunchedEffect(state?.presentation?.theme) {
                state?.presentation?.theme?.let(::syncLaunchTheme)
            }
            val dark = when (appearance.theme) {
                LedgerTheme.SYSTEM -> isSystemInDarkTheme()
                LedgerTheme.LIGHT -> false
                LedgerTheme.DARK -> true
            }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            SubTraceTheme(dark, appearance.dynamicColors) {
                ObserveInstalledApps {
                    SubTraceApp(ledger.actions, ledger.state, requestedSubscription.value, ledger.pages, ledger.pendingImport) {
                        requestedSubscription.value = null
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch(Dispatchers.IO) { RenewalReminders.onForeground(applicationContext) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        requestedSubscription.value = subscriptionFrom(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        requestedSubscription.value?.let { outState.putString("pendingDestination", Json.encodeToString(it)) }
    }

    private fun subscriptionFrom(intent: Intent): ReminderDestination? {
        if (intent.action == PaymentShortcutActivity.RECORD_PAYMENT) return ReminderDestination("", null, choosePayment = true)
        val opensNotification = intent.action == null || intent.action == RenewalReminders.OPEN_RECENT
        if (opensNotification) intent.getStringExtra(EXTRA_REMINDER_TOKEN)?.let { token ->
            lifecycleScope.launch(Dispatchers.IO) {
                ReminderDevice.actNotification(applicationContext, token, ReminderAction.OPEN)
            }
        }
        if (intent.action == RenewalReminders.OPEN_RECENT) return ReminderDestination("", null, recent = true,
            ledgerId = intent.getStringExtra(EXTRA_REMINDER_LEDGER))
        val id = intent.getStringExtra(RenewalReminders.EXTRA_SUBSCRIPTION_ID) ?: return null
        val proof = intent.getStringExtra(RenewalReminders.EXTRA_RENEWAL_PROOF)?.let { encoded ->
            try { Json.decodeFromString<ReminderProof>(encoded) } catch (_: SerializationException) { return null }
        }
        if (intent.data?.authority == "notice" && proof == null) return null
        if (intent.action == AgendaWidgets.OPEN) return proof?.let { ReminderDestination(id, null, it, widget = true) }
        val registerFor = if (intent.action == RenewalReminders.REGISTER_RENEWAL && intent.hasExtra(RenewalReminders.EXTRA_RENEWAL_DAY))
            intent.getLongExtra(RenewalReminders.EXTRA_RENEWAL_DAY, Long.MIN_VALUE) else null
        return ReminderDestination(id, registerFor, proof)
    }
}
