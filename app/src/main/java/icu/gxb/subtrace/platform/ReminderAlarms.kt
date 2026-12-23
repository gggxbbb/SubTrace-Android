package icu.gxb.subtrace.platform

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal object ReminderAlarms {
    const val TEST = "icu.gxb.subtrace.action.REMINDER_TEST"
    const val DELIVER = "icu.gxb.subtrace.action.DELIVER_REMINDERS"

    fun replace(context: Context, action: String, at: Long?, exact: Boolean) {
        val alarms = requireNotNull(context.getSystemService(AlarmManager::class.java))
        val intent = Intent(context, ReminderAlarmReceiver::class.java).setAction(action)
        if (at == null) {
            val old = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)
            if (old != null) alarms.cancel(old)
            return
        }
        val pending = PendingIntent.getBroadcast(context, 0, intent.putExtra(RenewalReminders.SCHEDULED_AT, at),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (exact && (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms())) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        }
    }
}

class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val target = intent.getLongExtra(RenewalReminders.SCHEDULED_AT, 0L)
        if (target <= 0L || target > System.currentTimeMillis()) return
        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    ReminderAlarms.TEST -> ReminderDevice.runTest(app, target)
                    ReminderAlarms.DELIVER -> ReminderDevice.trigger(app, target)
                }
            } finally {
                result.finish()
            }
        }
    }
}
