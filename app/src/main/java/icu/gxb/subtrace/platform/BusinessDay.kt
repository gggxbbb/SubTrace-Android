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

@Composable
internal fun rememberBusinessDay(): Long {
    val context = LocalContext.current.applicationContext
    var day by remember { mutableLongStateOf(BeijingCalendar.today()) }
    LifecycleResumeEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                day = BeijingCalendar.today()
            }
        }
        val events = IntentFilter(Intent.ACTION_TIME_TICK).apply { addAction(Intent.ACTION_TIME_CHANGED) }
        ContextCompat.registerReceiver(context, receiver, events, ContextCompat.RECEIVER_NOT_EXPORTED)
        day = BeijingCalendar.today()
        onPauseOrDispose { context.unregisterReceiver(receiver) }
    }
    return day
}
