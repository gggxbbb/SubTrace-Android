package icu.gxb.subtrace.platform

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import icu.gxb.subtrace.R
import icu.gxb.subtrace.data.LedgerStore
import java.io.IOException
import java.time.Duration
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

object RenewalReminders {
    const val EXTRA_SUBSCRIPTION_ID = "icu.gxb.subtrace.extra.SUBSCRIPTION_ID"
    internal const val REGISTER_RENEWAL = "icu.gxb.subtrace.action.REGISTER_RENEWAL"
    internal const val EXTRA_RENEWAL_DAY = "icu.gxb.subtrace.extra.RENEWAL_DAY"
    internal const val EXTRA_RENEWAL_PROOF = "icu.gxb.subtrace.extra.RENEWAL_PROOF"
    internal const val CHANNEL_ID = "subscription_renewals"
    internal const val IMPORTANT_CHANNEL_ID = "subscription_important"
    internal const val OPEN_RECENT = "icu.gxb.subtrace.action.OPEN_RECENT"
    internal const val OPEN_CASH = "icu.gxb.subtrace.action.OPEN_CASH"
    internal const val DAILY = "daily"
    internal const val SCHEDULED_AT = "scheduled_at"
    private const val IMMEDIATE_WORK = "subscription-renewals-scan"

    private fun maintainPeriodicCheck(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "subscription-reminder-repair", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<RenewalReminderWorker>(12, TimeUnit.HOURS)
                .setInitialDelay(12, TimeUnit.HOURS).build(),
        )
    }

    fun schedule(context: Context) {
        maintainPeriodicCheck(context)
        scanSoon(context)
    }

    internal suspend fun onForeground(context: Context) {
        maintainPeriodicCheck(context)
        createChannel(context)
        AgendaWidgets.request(context)
        try {
            LedgerStore.open(context).use { ReminderDevice.rebuild(context, it, 0L) }
            SubscriptionCalendar.refreshIfEnabled(context)
        } catch (_: IOException) {
            ReminderDevice.reportProblem(context, "提醒任务无法读取账本")
            scanSoon(context)
        }
    }

    fun scanSoon(context: Context) {
        val request = OneTimeWorkRequestBuilder<RenewalReminderWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork(IMMEDIATE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        AgendaWidgets.request(context)
    }

    internal suspend fun timing(context: Context): ReminderTiming =
        LedgerStore.open(context).use { ReminderTiming.from(it.awaitState().reminderPolicy) }

    internal suspend fun setTiming(context: Context, timing: ReminderTiming) {
        LedgerStore.open(context).use { store ->
            store.update("修改提醒设置") { it.copy(reminderPolicy = timing.toPolicy()) }
        }
        schedule(context)
    }

    internal fun verifyImportant(context: Context, target: Long) {
        val delay = target + Duration.ofMinutes(30).toMillis() - System.currentTimeMillis()
        val request = OneTimeWorkRequestBuilder<RenewalReminderWorker>()
            .setInitialDelay(delay.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(SCHEDULED_AT to target))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "subscription-reminder-check-$target",
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    internal fun createChannel(context: Context) {
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        manager.createNotificationChannel(NotificationChannel(
            IMPORTANT_CHANNEL_ID, context.getString(R.string.important_reminder_notification_channel),
            NotificationManager.IMPORTANCE_HIGH,
        ))
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.renewal_notification_channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
    }

    internal fun notificationsEnabled(context: Context): Boolean {
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        return NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
    }
}

class ReminderClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED, "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" -> Unit
            else -> return
        }
        ReminderDevice.resetSchedule(context)
        RenewalReminders.schedule(context)
    }
}

class RenewalReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        RenewalReminders.createChannel(context)

        val result = deliveryLock.withLock {
            try {
                LedgerStore.open(context).use { store ->
                    ReminderDevice.rebuild(context, store, inputData.getLong(RenewalReminders.SCHEDULED_AT, 0L))
                }
                SubscriptionCalendar.refreshIfEnabled(context)
                Result.success()
            } catch (_: IOException) {
                ReminderDevice.reportProblem(context, "提醒任务无法读取账本")
                android.util.Log.w("SubTrace", "提醒任务无法读取账本")
                if (runAttemptCount < 3) Result.retry() else Result.failure()
            }
        }
        result
    }

    private companion object {
        val deliveryLock = Mutex()
    }
}

internal class ReminderPermission(val enabled: Boolean, val open: () -> Unit, val requestFirst: () -> Unit)

@Composable
internal fun rememberReminderPermission(): ReminderPermission {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val preferences = remember(context) { context.getSharedPreferences("renewal_permission", Context.MODE_PRIVATE) }
    var enabled by remember(context) { mutableStateOf(RenewalReminders.notificationsEnabled(context)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        enabled = RenewalReminders.notificationsEnabled(context)
        if (enabled) RenewalReminders.scanSoon(context)
    }
    LifecycleResumeEffect(context) {
        RenewalReminders.createChannel(context)
        val nowEnabled = RenewalReminders.notificationsEnabled(context)
        if (nowEnabled && !enabled) RenewalReminders.scanSoon(context)
        enabled = nowEnabled
        onPauseOrDispose { }
    }
    fun notGranted() = Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
        context, Manifest.permission.POST_NOTIFICATIONS,
    ) != PackageManager.PERMISSION_GRANTED
    fun request() {
        if (Build.VERSION.SDK_INT < 33) return
        preferences.edit().putBoolean("asked", true).apply()
        launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    return ReminderPermission(enabled, open = {
        if (notGranted() && (!preferences.getBoolean("asked", false) ||
                activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true)) {
            request()
        } else {
            val channel = NotificationManagerCompat.from(context).areNotificationsEnabled()
            val settings = Intent(if (channel) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS else Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            if (channel) settings.putExtra(Settings.EXTRA_CHANNEL_ID, RenewalReminders.CHANNEL_ID)
            context.startActivity(settings)
        }
    }, requestFirst = {
        if (notGranted() && !preferences.getBoolean("asked", false)) request()
    })
}

@Composable
internal fun RenewalNotificationPermission(permission: ReminderPermission = rememberReminderPermission(), count: Int = 1) {
    SegmentedListItem(
        shapes = ListItemDefaults.segmentedShapes(0, count),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        leadingContent = { Icon(Icons.Rounded.Notifications, null) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(if (permission.enabled) R.string.renewal_permission_enabled else R.string.renewal_permission_disabled),
                    style = MaterialTheme.typography.labelLarge)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    stringResource(if (permission.enabled) R.string.renewal_permission_settings else R.string.renewal_permission_enable))
            }
        },
        onClick = permission.open,
    ) { Text(stringResource(R.string.renewal_permission_title)) }
}
