package icu.gxb.subtrace.platform

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.R
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.LedgerEventPayload
import icu.gxb.subtrace.data.eventlog.LedgerNotice
import icu.gxb.subtrace.data.eventlog.LedgerNoticeKind
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import java.time.LocalDate
import kotlinx.serialization.json.Json

private val renewalKinds = setOf(LedgerNoticeKind.RENEWAL, LedgerNoticeKind.ESTIMATED_RENEWAL, LedgerNoticeKind.EXPIRY)

/** 同一期普通续费、预计续费和到期提醒共用通知位置，权益版本用于验证通知跳转。 */
internal fun reminderTag(ledgerId: String, notice: LedgerNotice, offset: Int): String {
    val slot = if (notice.kind in renewalKinds) "renewal" else "${notice.kind.name.lowercase()}-${notice.fact.value}"
    return deliveryTag(ledgerId, notice.subscription.value, slot, notice.day, offset)
}

internal fun renewalTag(ledgerId: String, subscriptionId: String, day: Long, offset: Int): String =
    deliveryTag(ledgerId, subscriptionId, "renewal", day, offset)

private fun deliveryTag(ledgerId: String, subscriptionId: String, slot: String, day: Long, offset: Int): String =
    Uri.Builder().scheme("subtrace").authority("notice").appendPath(ledgerId).appendPath(subscriptionId)
        .appendPath(slot).appendPath(day.toString()).appendPath(offset.toString()).build().toString()

private data class Delivery(val notice: LedgerNotice, val offsets: List<Int>)

internal fun publishLedgerNotifications(context: Context, ledger: CompiledLedger, today: Long, timing: ReminderTiming, eligibleDay: Long?) {
    if (Build.VERSION.SDK_INT >= 33 &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return

    val manager = NotificationManagerCompat.from(context)
    val deliveries = context.getSharedPreferences("renewal_deliveries", Context.MODE_PRIVATE)
    val visible = manager.activeNotifications.associateBy { it.tag }
    val ledgerId = ledger.facts.ledgerId.value
    val knownOwners = ledger.subscriptions.values.filterNot { it.removed }.mapTo(mutableSetOf()) { it.id.value }
    val notices = LedgerQueries(ledger).notices(today).mapNotNull { notice ->
        val offsets = if (notice.kind == LedgerNoticeKind.CASH_PENDING) listOf(0) else ledger.subscriptions.getValue(notice.subscription).profile.remindDays
        if (offsets.isEmpty()) null else Delivery(notice, offsets)
    }
    val current = buildMap {
        for (delivery in notices) {
            val offsets = delivery.offsets + ReminderTiming.OVERDUE
            for (offset in offsets) put(reminderTag(ledgerId, delivery.notice, offset), delivery to offset)
        }
    }
    for ((key, value) in deliveries.all) {
        val uri = Uri.parse(key)
        val recordedDay = value as? Long
        val owner = uri.pathSegments.getOrNull(1)
        val present = current[key]
        val pending = present?.first?.notice?.kind == LedgerNoticeKind.CASH_PENDING
        if (uri.authority != "notice" || uri.pathSegments.firstOrNull() != ledgerId || recordedDay == null ||
            (recordedDay < today - 90 && !pending) || owner !in knownOwners) {
            deliveries.edit().remove(key).apply()
            manager.cancel(key, 0)
            continue
        }
        val delivery = present?.first
        val offset = present?.second
        val overdue = offset == ReminderTiming.OVERDUE && timing.afterExpiry && recordedDay in (today - 7)..today
        if (delivery == null || offset == null || (!overdue && offset !in delivery.offsets) || (recordedDay < today && !overdue && !pending)) {
            manager.cancel(key, 0)
            continue
        }
        val previous = visible[key]?.notification ?: continue
        val content = noticeContent(context, ledger, delivery.notice, today)
        val proof = Json.encodeToString(delivery.notice.proof(ledger))
        if (previous.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() != content.first ||
            previous.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() != content.second ||
            previous.extras.getString(RenewalReminders.EXTRA_RENEWAL_PROOF) != proof) {
            manager.notify(key, 0, noticeNotification(context, ledger, delivery.notice, key, content, previous))
        }
    }

    if (eligibleDay == null) return
    for (delivery in notices) {
        val notice = delivery.notice
        val pending = notice.kind == LedgerNoticeKind.CASH_PENDING
        val offset = (if (pending) 0.takeIf { notice.day <= eligibleDay } else timing.dueOffset(notice.day - eligibleDay, delivery.offsets)) ?: continue
        if (!pending && notice.day < today && (offset != ReminderTiming.OVERDUE || today - notice.day > 7)) continue
        val key = reminderTag(ledgerId, notice, offset)
        val prior = (delivery.offsets + ReminderTiming.OVERDUE).filter { deliveries.contains(reminderTag(ledgerId, notice, it)) }
        if (prior.any { it <= offset }) continue
        for (old in prior) manager.cancel(reminderTag(ledgerId, notice, old), 0)
        val previous = visible[key]?.notification
        val content = noticeContent(context, ledger, notice, today)
        manager.notify(key, 0, noticeNotification(context, ledger, notice, key, content, previous))
        check(deliveries.edit().putLong(key, notice.day).commit()) { "无法保存提醒投递记录" }
    }
}

private fun noticeContent(context: Context, ledger: CompiledLedger, notice: LedgerNotice, today: Long): Pair<String, String> {
    val subscription = ledger.subscriptions.getValue(notice.subscription)
    val fact = ledger.facts.facts.getValue(notice.fact).payload
    val plan = ledger.entitlements[notice.fact]?.definition?.plan ?: when (fact) {
        is LedgerEventPayload.PlanSchedule -> fact.plan
        is LedgerEventPayload.PlanPrice -> fact.plan
        is LedgerEventPayload.EntitlementPause -> ledger.entitlements[fact.entitlement]?.definition?.plan
        else -> null
    }
    val name = listOfNotNull(subscription.profile.name, plan?.let { ledger.plans[it]?.name }?.takeUnless { it == subscription.profile.name }).joinToString(" · ")
    val remaining = notice.day - today
    if (notice.kind in renewalKinds) {
        val estimated = notice.kind == LedgerNoticeKind.ESTIMATED_RENEWAL
        val title = when {
            remaining < 0 -> if (estimated) R.string.renewal_estimate_past else R.string.renewal_notification_past
            remaining == 0L -> if (estimated) R.string.renewal_estimate_today else R.string.renewal_notification_today
            else -> if (estimated) R.string.renewal_estimate_in_days else R.string.renewal_notification_in_days
        }
        val date = if (notice.kind == LedgerNoticeKind.EXPIRY) R.string.notice_cancelled_expiry else if (estimated) R.string.renewal_estimate_date else R.string.renewal_notification_date
        return context.getString(title, name, kotlin.math.abs(remaining)) to context.getString(date, LocalDate.ofEpochDay(notice.day))
    }
    val label = context.getString(when (notice.kind) {
        LedgerNoticeKind.TRIAL_END -> R.string.notice_trial_end
        LedgerNoticeKind.FIRST_CHARGE -> R.string.notice_first_charge
        LedgerNoticeKind.GRACE_END -> R.string.notice_grace_end
        LedgerNoticeKind.ADDON_END -> R.string.notice_addon_end
        LedgerNoticeKind.PRICE_INCREASE -> R.string.notice_price_increase
        LedgerNoticeKind.SERVICE_START -> R.string.notice_service_start
        LedgerNoticeKind.PAUSE_END -> R.string.notice_pause_end
        LedgerNoticeKind.PLAN_CHANGE -> R.string.notice_plan_change
        LedgerNoticeKind.CASH_PENDING -> R.string.notice_cash_pending
        else -> error("续费提醒已经处理")
    })
    val title = context.getString(when {
        remaining < 0 -> R.string.notice_in_past
        remaining == 0L -> R.string.notice_today
        else -> R.string.notice_in_days
    }, name, label, kotlin.math.abs(remaining))
    return title to context.getString(R.string.notice_date, label, LocalDate.ofEpochDay(notice.day))
}

private fun noticeNotification(context: Context, ledger: CompiledLedger, notice: LedgerNotice, tag: String,
    content: Pair<String, String>, previous: Notification? = null): Notification {
    val encoded = Json.encodeToString(notice.proof(ledger))
    val target = Uri.parse(tag).buildUpon().appendQueryParameter("fact", notice.fact.value)
        .appendQueryParameter("version", notice.version.value).appendQueryParameter("kind", notice.kind.name).build()
    val destination = Intent(context, MainActivity::class.java).setData(target)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(RenewalReminders.EXTRA_SUBSCRIPTION_ID, notice.subscription.value)
        .putExtra(RenewalReminders.EXTRA_RENEWAL_DAY, notice.day)
        .putExtra(RenewalReminders.EXTRA_RENEWAL_PROOF, encoded)
    val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    val pending = PendingIntent.getActivity(context, 0, destination, flags)
    return NotificationCompat.Builder(context, RenewalReminders.CHANNEL_ID)
        .addExtras(Bundle().apply { putString(RenewalReminders.EXTRA_RENEWAL_PROOF, encoded) })
        .setSmallIcon(R.drawable.ic_subtrace)
        .setContentTitle(content.first)
        .setContentText(content.second)
        .setCategory(NotificationCompat.CATEGORY_REMINDER)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setOnlyAlertOnce(true)
        .setAutoCancel(true)
        .setContentIntent(pending)
        .apply {
            if (notice.kind.canRegister) {
                val register = PendingIntent.getActivity(context, 0, Intent(destination).setAction(RenewalReminders.REGISTER_RENEWAL), flags)
                addAction(0, context.getString(R.string.renewal_register), register)
            }
            if (previous != null) setWhen(previous.`when`).setSilent(true)
        }
        .build()
}
