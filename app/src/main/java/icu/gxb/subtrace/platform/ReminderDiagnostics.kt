package icu.gxb.subtrace.platform

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import icu.gxb.subtrace.R
import java.util.UUID
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

internal data class ReminderChannelStatus(
    val id: String,
    val importance: Int,
    val sound: Boolean,
)

internal data class ReminderSystemStatus(
    val notificationsEnabled: Boolean,
    val channels: List<ReminderChannelStatus>,
    val exactAlarmAllowed: Boolean,
    val backgroundRestricted: Boolean?,
    val batteryOptimizationExempt: Boolean,
    val powerSaveMode: Boolean,
    val interruptionFilter: Int,
    val vendor: ReminderVendorGuide?,
)

internal data class ReminderVendorGuide(val brand: String, val instructions: String)

internal enum class ReminderTestKind { IMMEDIATE, SCHEDULED }

internal data class ReminderTestResult(
    val id: String,
    val channelId: String,
    val plannedAt: Long,
    val triggeredAt: Long?,
    val publishedAt: Long?,
    val confirmedAt: Long?,
    val problem: String?,
)

internal object ReminderDiagnostics {
    private const val PREFERENCES = "reminder_diagnostics"
    private const val EXTRA_KIND = "kind"
    private const val EXTRA_TEST_ID = "test_id"
    private const val TEST_NOTIFICATION_TAG = "reminder_test"

    fun systemStatus(context: Context): ReminderSystemStatus {
        val notifications = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val alarms = requireNotNull(context.getSystemService(AlarmManager::class.java))
        val power = requireNotNull(context.getSystemService(PowerManager::class.java))
        val channelIds = listOf(RenewalReminders.CHANNEL_ID, RenewalReminders.IMPORTANT_CHANNEL_ID)
        if (channelIds.any { notifications.getNotificationChannel(it) == null }) RenewalReminders.createChannel(context)
        val channels = channelIds.map { id ->
            val channel = requireNotNull(notifications.getNotificationChannel(id))
            ReminderChannelStatus(id, channel.importance, channel.sound != null)
        }
        return ReminderSystemStatus(
            notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled(),
            channels = channels,
            exactAlarmAllowed = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms(),
            backgroundRestricted = if (Build.VERSION.SDK_INT >= 28) {
                requireNotNull(context.getSystemService(ActivityManager::class.java)).isBackgroundRestricted
            } else null,
            batteryOptimizationExempt = power.isIgnoringBatteryOptimizations(context.packageName),
            powerSaveMode = power.isPowerSaveMode,
            interruptionFilter = notifications.currentInterruptionFilter,
            vendor = vendorGuide(Build.MANUFACTURER, Build.BRAND),
        )
    }

    fun applicationNotificationSettings(context: Context) = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)

    fun channelSettings(context: Context, channelId: String) = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .putExtra(Settings.EXTRA_CHANNEL_ID, channelId)

    @androidx.annotation.RequiresApi(31)
    fun exactAlarmSettings(context: Context) = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri(context))

    fun applicationSettings(context: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(context))

    fun openSettings(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun packageUri(context: Context) = Uri.fromParts("package", context.packageName, null)

    fun changes(context: Context): Flow<Unit> = callbackFlow {
        val prefs = preferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(Unit)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private fun preferences(context: Context) = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    @Synchronized
    fun result(context: Context, kind: ReminderTestKind): ReminderTestResult? {
        val prefs = preferences(context)
        val id = prefs.getString(key(kind, "id"), null) ?: return null
        return ReminderTestResult(
            id = id,
            channelId = requireNotNull(prefs.getString(key(kind, "channel"), null)),
            plannedAt = prefs.getLong(key(kind, "planned"), 0),
            triggeredAt = prefs.timestamp(kind, "triggered"),
            publishedAt = prefs.timestamp(kind, "published"),
            confirmedAt = prefs.timestamp(kind, "confirmed"),
            problem = prefs.getString(key(kind, "problem"), null),
        )
    }

    private fun SharedPreferences.timestamp(kind: ReminderTestKind, field: String) =
        getLong(key(kind, field), 0).takeIf { it != 0L }

    private fun key(kind: ReminderTestKind, field: String) = "${kind.name}.$field"

    private fun save(context: Context, kind: ReminderTestKind, test: ReminderTestResult) {
        check(preferences(context).edit()
            .putString(key(kind, "id"), test.id)
            .putString(key(kind, "channel"), test.channelId)
            .putLong(key(kind, "planned"), test.plannedAt)
            .putLong(key(kind, "triggered"), test.triggeredAt ?: 0L)
            .putLong(key(kind, "published"), test.publishedAt ?: 0L)
            .putLong(key(kind, "confirmed"), test.confirmedAt ?: 0L)
            .putString(key(kind, "problem"), test.problem)
            .commit()) { "无法保存提醒测试记录" }
    }

    private fun newTest(context: Context, kind: ReminderTestKind, channelId: String, plannedAt: Long): ReminderTestResult {
        require(channelId == RenewalReminders.CHANNEL_ID || channelId == RenewalReminders.IMPORTANT_CHANNEL_ID)
        NotificationManagerCompat.from(context).cancel(TEST_NOTIFICATION_TAG, kind.ordinal)
        return ReminderTestResult(UUID.randomUUID().toString(), channelId, plannedAt, null, null, null, null)
            .also { save(context, kind, it) }
    }

    @Synchronized
    fun scheduleTest(context: Context, channelId: String, targetAt: Long = System.currentTimeMillis() + 120_000L) {
        newTest(context, ReminderTestKind.SCHEDULED, channelId, targetAt)
        ReminderDevice.scheduleTest(context, targetAt)
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    fun publishTest(context: Context, scheduledAt: Long?, channelId: String) {
        val kind = if (scheduledAt == null) ReminderTestKind.IMMEDIATE else ReminderTestKind.SCHEDULED
        val test = if (scheduledAt == null) {
            newTest(context, kind, channelId, System.currentTimeMillis())
        } else {
            result(context, kind)?.takeIf { it.plannedAt == scheduledAt && it.triggeredAt == null } ?: return
        }
        val triggered = test.copy(triggeredAt = System.currentTimeMillis())
        save(context, kind, triggered)
        val system = systemStatus(context)
        val problem = when {
            !system.notificationsEnabled -> "应用通知已关闭"
            system.channels.single { it.id == test.channelId }.importance == NotificationManager.IMPORTANCE_NONE -> "该通知渠道已关闭"
            else -> null
        }
        if (problem != null) {
            save(context, kind, triggered.copy(problem = problem))
            return
        }
        val confirmation = Intent(context, ReminderTestConfirmationReceiver::class.java)
            .setData(Uri.parse("subtrace://reminder-test/${test.id}"))
            .putExtra(EXTRA_TEST_ID, test.id)
            .putExtra(EXTRA_KIND, kind.name)
        val confirm = PendingIntent.getBroadcast(context, 0, confirmation, PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, test.channelId)
            .setSmallIcon(R.drawable.ic_subtrace)
            .setContentTitle(if (kind == ReminderTestKind.IMMEDIATE) "提醒通知测试" else "锁屏定时提醒测试")
            .setContentText("收到测试通知后，请确认已收到。")
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(0, "确认已收到", confirm)
            .build()
        NotificationManagerCompat.from(context).notify(TEST_NOTIFICATION_TAG, kind.ordinal, notification)
        save(context, kind, triggered.copy(publishedAt = System.currentTimeMillis()))
    }

    @Synchronized
    fun confirm(context: Context, kind: ReminderTestKind, id: String) {
        val result = result(context, kind)?.takeIf { it.id == id && it.publishedAt != null && it.confirmedAt == null } ?: return
        save(context, kind, result.copy(confirmedAt = System.currentTimeMillis()))
        NotificationManagerCompat.from(context).cancel(TEST_NOTIFICATION_TAG, kind.ordinal)
    }

    fun confirm(context: Context, intent: Intent) {
        val kind = ReminderTestKind.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_KIND) } ?: return
        val id = intent.getStringExtra(EXTRA_TEST_ID) ?: return
        confirm(context, kind, id)
    }
}

internal fun publishReminderTest(context: Context, scheduledAt: Long?, channelId: String = RenewalReminders.CHANNEL_ID) =
    ReminderDiagnostics.publishTest(context, scheduledAt, channelId)

class ReminderTestConfirmationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = ReminderDiagnostics.confirm(context, intent)
}

private fun vendorGuide(manufacturer: String, brand: String): ReminderVendorGuide? {
    val device = setOf(manufacturer.lowercase(), brand.lowercase())
    return when {
        device.any { it in setOf("xiaomi", "redmi", "poco") } -> ReminderVendorGuide(
            "小米 / Redmi / POCO", "搜索「自启动」「后台自启动」「闹钟和提醒」。")
        device.any { it in setOf("oppo", "oneplus") } -> ReminderVendorGuide(
            "OPPO / 一加", "搜索「应用耗电管理」「允许后台活动」「自启动」。")
        device.any { it in setOf("vivo", "iqoo") } -> ReminderVendorGuide(
            "vivo / iQOO", "核对「悬浮通知」「锁屏通知」「自启动」「后台耗电管理」。仅夜间延迟时检查睡眠模式。")
        "honor" in device -> ReminderVendorGuide(
            "荣耀", "检查「应用启动管理」中的手动管理、自启动及后台活动。若通知没有声音，检查通知类别、横幅、锁屏和免打扰。")
        "huawei" in device -> ReminderVendorGuide("华为", "搜索「应用启动管理」，手动检查允许自启动和后台活动。")
        "realme" in device -> ReminderVendorGuide("realme", "在「应用电池用量」中核对允许后台活动和自动启动。")
        else -> null
    }
}
