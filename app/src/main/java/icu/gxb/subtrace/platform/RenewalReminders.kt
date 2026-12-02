package icu.gxb.subtrace.platform

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.R
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.SubscriptionStatus
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

object RenewalReminders {
    const val EXTRA_SUBSCRIPTION_ID = "icu.gxb.subtrace.extra.SUBSCRIPTION_ID"
    internal const val CHANNEL_ID = "subscription_renewals"
    internal const val DAILY = "daily"
    private const val IMMEDIATE_WORK = "subscription-renewals-scan"

    fun schedule(context: Context) {
        scheduleNextDay(context)
        scanSoon(context)
    }

    fun scanSoon(context: Context) {
        val request = OneTimeWorkRequestBuilder<RenewalReminderWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork(IMMEDIATE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    internal fun scheduleNextDay(context: Context) {
        val now = ZonedDateTime.now(BeijingCalendar.zone)
        val nextDate = now.toLocalDate().plusDays(1)
        val delay = Duration.between(now, nextDate.atStartOfDay(BeijingCalendar.zone)).toMillis()
        val request = OneTimeWorkRequestBuilder<RenewalReminderWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(DAILY to true))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "subscription-renewals-$nextDate",
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    internal fun createChannel(context: Context) {
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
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

class RenewalReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        if (inputData.getBoolean(RenewalReminders.DAILY, false)) RenewalReminders.scheduleNextDay(context)
        RenewalReminders.createChannel(context)
        if (!RenewalReminders.notificationsEnabled(context)) return@withContext Result.success()

        deliveryLock.withLock {
            val store = LedgerStore.open(context)
            try {
                publishRenewalNotifications(context, store.state.first(), BeijingCalendar.today())
            } finally {
                store.close()
            }
        }
        Result.success()
    }

    private companion object {
        val deliveryLock = Mutex()
    }
}

internal fun publishRenewalNotifications(context: Context, ledger: LedgerState, today: Long) {
    if (Build.VERSION.SDK_INT >= 33 &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return

    val manager = NotificationManagerCompat.from(context)
    val deliveries = context.getSharedPreferences("renewal_deliveries", Context.MODE_PRIVATE)
    val payments = ledger.payments.values.groupBy { it.subscriptionId }
    val currentExpiries = ledger.subscriptions.values
        .filter { it.status == SubscriptionStatus.ACTIVE && it.remindDays.isNotEmpty() }
        .associate { it.id to Billing.expiry(it, payments[it.id].orEmpty()) }
    for ((key, value) in deliveries.all) {
        val path = Uri.parse(key).pathSegments
        val subscription = path.firstOrNull()?.let(ledger.subscriptions::get)
        val recordedExpiry = value as Long
        val offset = path.getOrNull(2)?.toIntOrNull()
        if (recordedExpiry < today - 90 || subscription == null) deliveries.edit().remove(key).apply()
        if (subscription == null || recordedExpiry != currentExpiries[subscription.id] || offset == null || offset !in subscription.remindDays) {
            manager.cancel(key, 0)
        }
    }

    for (subscription in ledger.subscriptions.values) {
        val expiry = currentExpiries[subscription.id] ?: continue
        val offset = subscription.remindDays.firstOrNull { it.toLong() == expiry - today } ?: continue
        val reminder = Uri.Builder().scheme("subtrace").authority("renewal")
            .appendPath(subscription.id).appendPath(expiry.toString()).appendPath(offset.toString()).build()
        val key = reminder.toString()
        if (deliveries.contains(key)) continue

        val destination = Intent(context, MainActivity::class.java)
            .setData(reminder)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(RenewalReminders.EXTRA_SUBSCRIPTION_ID, subscription.id)
        val pending = PendingIntent.getActivity(context, 0, destination, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, RenewalReminders.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_subtrace)
            .setContentTitle(
                if (offset == 0) context.getString(R.string.renewal_notification_today, subscription.name)
                else context.getString(R.string.renewal_notification_in_days, subscription.name, offset),
            )
            .setContentText(context.getString(R.string.renewal_notification_date, LocalDate.ofEpochDay(expiry)))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        manager.notify(key, 0, notification)
        check(deliveries.edit().putLong(key, expiry).commit()) { "无法保存到期通知记录" }
    }
}

@Composable
fun RenewalNotificationPermission(modifier: Modifier = Modifier) {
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
    SegmentedListItem(
        shapes = ListItemDefaults.segmentedShapes(0, 1),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        leadingContent = { Icon(Icons.Rounded.Notifications, null) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(if (enabled) R.string.renewal_permission_enabled else R.string.renewal_permission_disabled),
                    style = MaterialTheme.typography.labelLarge)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    stringResource(if (enabled) R.string.renewal_permission_settings else R.string.renewal_permission_enable))
            }
        },
        onClick = {
            val notGranted = Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
            if (notGranted && (!preferences.getBoolean("asked", false) ||
                    activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true)
            ) {
                preferences.edit().putBoolean("asked", true).apply()
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                val channelSettings = NotificationManagerCompat.from(context).areNotificationsEnabled()
                val settings = Intent(
                    if (channelSettings) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
                    else Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                ).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                if (channelSettings) settings.putExtra(Settings.EXTRA_CHANNEL_ID, RenewalReminders.CHANNEL_ID)
                context.startActivity(settings)
            }
        },
        modifier = modifier,
    ) { Text(stringResource(R.string.renewal_permission_title)) }
}
