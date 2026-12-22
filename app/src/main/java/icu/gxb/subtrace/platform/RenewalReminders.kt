package icu.gxb.subtrace.platform

import android.Manifest
import android.app.NotificationChannel
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
import icu.gxb.subtrace.domain.renewalSchedule
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PlanPeriods
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.Subscription
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class ReminderDestination(val subscriptionId: String, val registerFor: Long?, val renewalProof: String? = null)

private data class ReminderPeriod(val day: Long, val label: String, val proof: String?, val estimated: Boolean)

private fun Subscription.reminderPeriod(payments: List<Payment>, today: Long): ReminderPeriod? {
    if (status != SubscriptionStatus.ACTIVE || remindDays.isEmpty()) return null
    val schedule = renewalSchedule(this, payments, today) ?: return null
    val day = schedule.day
    val periods = PlanPeriods(this, payments)
    val endingUpgrade = periods.rows.filter { it.upgrade != null && it.startDay < day && periods.end(it) == day }
        .maxWithOrNull(compareBy(Payment::startDay, Payment::id))
    val plan = endingUpgrade?.planName
    val label = if (plan != null && plan != name) "$name · $plan" else name
    return ReminderPeriod(day, label, endingUpgrade?.id, schedule.estimated)
}

internal fun LedgerState.matchesReminder(id: String, day: Long, proof: String? = null): Boolean {
    val period = subscriptions[id]?.reminderPeriod(payments.values.filter { it.subscriptionId == id }, BeijingCalendar.today()) ?: return false
    return period.day == day && period.proof == proof
}

object RenewalReminders {
    const val EXTRA_SUBSCRIPTION_ID = "icu.gxb.subtrace.extra.SUBSCRIPTION_ID"
    internal const val REGISTER_RENEWAL = "icu.gxb.subtrace.action.REGISTER_RENEWAL"
    internal const val EXTRA_RENEWAL_DAY = "icu.gxb.subtrace.extra.RENEWAL_DAY"
    internal const val EXTRA_RENEWAL_PROOF = "icu.gxb.subtrace.extra.RENEWAL_PROOF"
    internal const val CHANNEL_ID = "subscription_renewals"
    internal const val DAILY = "daily"
    internal const val SCHEDULED_AT = "scheduled_at"
    private const val IMMEDIATE_WORK = "subscription-renewals-scan"

    fun schedule(context: Context) {
        scheduleNextDay(context)
        scanSoon(context)
    }

    fun scanSoon(context: Context) {
        val request = OneTimeWorkRequestBuilder<RenewalReminderWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork(IMMEDIATE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    internal fun timing(context: Context): ReminderTiming {
        val preferences = context.getSharedPreferences("renewal_schedule", Context.MODE_PRIVATE)
        return ReminderTiming(LocalTime.ofSecondOfDay(preferences.getLong("time", ReminderTiming.DEFAULT_TIME.toSecondOfDay().toLong())),
            preferences.getBoolean("after_expiry", false))
    }

    internal fun setTiming(context: Context, timing: ReminderTiming) {
        context.getSharedPreferences("renewal_schedule", Context.MODE_PRIVATE).edit()
            .putLong("time", timing.time.toSecondOfDay().toLong()).putBoolean("after_expiry", timing.afterExpiry).apply()
        schedule(context)
    }

    internal fun scheduleNextDay(context: Context) {
        val now = ZonedDateTime.now()
        val next = timing(context).nextScan(now)
        val delay = Duration.between(now, next).toMillis()
        val request = OneTimeWorkRequestBuilder<RenewalReminderWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(DAILY to true, SCHEDULED_AT to next.toInstant().toEpochMilli()))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "subscription-renewals-${next.toInstant().toEpochMilli()}",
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

class ReminderClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_TIMEZONE_CHANGED || intent.action == Intent.ACTION_TIME_CHANGED) {
            RenewalReminders.schedule(context)
        }
    }
}

class RenewalReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        if (inputData.getBoolean(RenewalReminders.DAILY, false)) RenewalReminders.scheduleNextDay(context)
        RenewalReminders.createChannel(context)
        if (!RenewalReminders.notificationsEnabled(context)) return@withContext Result.success()

        val result = deliveryLock.withLock {
            val store = LedgerStore.open(context)
            try {
                val now = ZonedDateTime.now()
                val today = now.withZoneSameInstant(BeijingCalendar.zone).toLocalDate().toEpochDay()
                val timing = RenewalReminders.timing(context)
                val scheduledAt = inputData.getLong(RenewalReminders.SCHEDULED_AT, 0L).takeIf { it > 0 }?.let(Instant::ofEpochMilli)
                val eligibleDay = timing.deliverySlot(now, scheduledAt)?.withZoneSameInstant(BeijingCalendar.zone)?.toLocalDate()?.toEpochDay()
                publishRenewalNotifications(context, store.awaitState(), today, timing, eligibleDay)
                Result.success()
            } catch (_: IOException) {
                android.util.Log.w("SubTrace", "提醒任务无法读取账本")
                if (runAttemptCount < 3) Result.retry() else Result.failure()
            } finally {
                store.close()
            }
        }
        result
    }

    private companion object {
        val deliveryLock = Mutex()
    }
}

internal fun publishRenewalNotifications(
    context: Context, ledger: LedgerState, today: Long, timing: ReminderTiming, eligibleDay: Long?,
) {
    if (Build.VERSION.SDK_INT >= 33 &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return

    val manager = NotificationManagerCompat.from(context)
    val deliveries = context.getSharedPreferences("renewal_deliveries", Context.MODE_PRIVATE)
    val visible = manager.activeNotifications.associateBy { it.tag }
    val payments = ledger.payments.values.groupBy { it.subscriptionId }
    val periods = ledger.subscriptions.mapValues { (id, subscription) -> subscription.reminderPeriod(payments[id].orEmpty(), today) }
    for ((key, value) in deliveries.all) {
        val path = Uri.parse(key).pathSegments
        val subscription = path.firstOrNull()?.let(ledger.subscriptions::get)
        val recordedExpiry = value as Long
        val offset = path.getOrNull(2)?.toIntOrNull()
        if (recordedExpiry < today - 90 || subscription == null) deliveries.edit().remove(key).apply()
        val overdue = offset == ReminderTiming.OVERDUE && timing.afterExpiry && recordedExpiry >= today - 7
        val period = subscription?.let { periods[it.id] }
        if (subscription == null || period == null || recordedExpiry != period.day || offset == null ||
            (!overdue && offset !in subscription.remindDays) || (recordedExpiry < today && !overdue)) {
            manager.cancel(key, 0)
            continue
        }
        val previous = visible[key]?.notification ?: continue
        val content = reminderContent(context, period.label, recordedExpiry, today, period.estimated)
        if (previous.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() != content.first ||
            previous.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() != content.second ||
            previous.extras.getString(RenewalReminders.EXTRA_RENEWAL_PROOF) != period.proof) {
            val update = renewalNotification(context, subscription, period, Uri.parse(key), content, previous)
            manager.notify(key, 0, update)
        }
    }

    if (eligibleDay == null) return
    for (subscription in ledger.subscriptions.values) {
        val period = periods[subscription.id] ?: continue
        val expiry = period.day
        val offset = timing.dueOffset(expiry - eligibleDay, subscription.remindDays) ?: continue
        if (expiry < today && (offset != ReminderTiming.OVERDUE || today - expiry > 7)) continue
        fun reminderUri(days: Int): Uri = Uri.Builder().scheme("subtrace").authority("renewal")
            .appendPath(subscription.id).appendPath(expiry.toString()).appendPath(days.toString()).build()
        val reminder = reminderUri(offset)
        val key = reminder.toString()
        val priorOffsets = (subscription.remindDays + ReminderTiming.OVERDUE).filter { deliveries.contains(reminderUri(it).toString()) }
        if (priorOffsets.any { it <= offset }) continue
        for (prior in priorOffsets) manager.cancel(reminderUri(prior).toString(), 0)

        val content = reminderContent(context, period.label, expiry, today, period.estimated)
        manager.notify(key, 0, renewalNotification(context, subscription, period, reminder, content))
        check(deliveries.edit().putLong(key, expiry).commit()) { "无法保存到期通知记录" }
    }
}

private fun reminderContent(context: Context, name: String, expiry: Long, today: Long, estimated: Boolean): Pair<String, String> {
    val daysRemaining = expiry - today
    val title = when {
        daysRemaining < 0 -> if (estimated) R.string.renewal_estimate_past else R.string.renewal_notification_past
        daysRemaining == 0L -> if (estimated) R.string.renewal_estimate_today else R.string.renewal_notification_today
        else -> if (estimated) R.string.renewal_estimate_in_days else R.string.renewal_notification_in_days
    }
    return context.getString(title, name, kotlin.math.abs(daysRemaining)) to
        context.getString(if (estimated) R.string.renewal_estimate_date else R.string.renewal_notification_date, LocalDate.ofEpochDay(expiry))
}

private fun renewalNotification(
    context: Context, subscription: Subscription, period: ReminderPeriod, reminder: Uri, content: Pair<String, String>, previous: Notification? = null,
): Notification {
    val target = period.proof?.let { reminder.buildUpon().appendQueryParameter("plan", it).build() } ?: reminder
    val destination = Intent(context, MainActivity::class.java)
        .setData(target)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(RenewalReminders.EXTRA_SUBSCRIPTION_ID, subscription.id)
        .putExtra(RenewalReminders.EXTRA_RENEWAL_DAY, period.day)
        .putExtra(RenewalReminders.EXTRA_RENEWAL_PROOF, period.proof)
    val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    val pending = PendingIntent.getActivity(context, 0, destination, flags)
    val register = PendingIntent.getActivity(context, 0, Intent(destination).setAction(RenewalReminders.REGISTER_RENEWAL), flags)
    return NotificationCompat.Builder(context, RenewalReminders.CHANNEL_ID)
        .addExtras(Bundle().apply { putString(RenewalReminders.EXTRA_RENEWAL_PROOF, period.proof) })
        .setSmallIcon(R.drawable.ic_subtrace)
        .setContentTitle(content.first)
        .setContentText(content.second)
        .setCategory(NotificationCompat.CATEGORY_REMINDER)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setOnlyAlertOnce(true)
        .setAutoCancel(true)
        .setContentIntent(pending)
        .addAction(0, context.getString(R.string.renewal_register), register)
        .apply { if (previous != null) setWhen(previous.`when`).setSilent(true) }
        .build()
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
