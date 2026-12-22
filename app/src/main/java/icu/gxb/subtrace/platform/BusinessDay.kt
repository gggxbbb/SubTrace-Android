package icu.gxb.subtrace.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import icu.gxb.subtrace.domain.LedgerState
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

internal fun LedgerState.businessToday(clock: Clock = Clock.systemUTC()): Long = LocalDate.now(clock.withZone(businessSettings.zone)).toEpochDay()

@Composable
internal fun rememberBusinessDay(zone: ZoneId = BeijingCalendar.zone): Long {
    val context = LocalContext.current.applicationContext
    fun today() = LocalDate.now(zone).toEpochDay()
    var day by remember(zone) { mutableLongStateOf(today()) }
    LifecycleResumeEffect(context, zone) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                day = today()
            }
        }
        val events = IntentFilter(Intent.ACTION_TIME_TICK).apply { addAction(Intent.ACTION_TIME_CHANGED) }
        ContextCompat.registerReceiver(context, receiver, events, ContextCompat.RECEIVER_NOT_EXPORTED)
        day = today()
        onPauseOrDispose { context.unregisterReceiver(receiver) }
    }
    return day
}
