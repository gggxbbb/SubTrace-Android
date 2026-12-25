package icu.gxb.subtrace.platform

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.app.NotificationCompat
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.R
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.LedgerEventPayload
import icu.gxb.subtrace.data.eventlog.LedgerNotice
import icu.gxb.subtrace.data.eventlog.LedgerNoticeKind
import java.time.LocalDate
import java.util.UUID
import kotlinx.serialization.Serializable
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

internal const val EXTRA_REMINDER_TOKEN = "icu.gxb.subtrace.extra.REMINDER_TOKEN"
internal const val EXTRA_REMINDER_LEDGER = "icu.gxb.subtrace.extra.REMINDER_LEDGER"

@Serializable
internal data class ReminderNotificationBinding(val tag: String, val members: Map<String, ReminderCard>)

private fun notificationIndex(context: Context) = context.getSharedPreferences("reminder_notifications", Context.MODE_PRIVATE)

private fun notificationBindings(context: Context): Map<String, ReminderNotificationBinding> =
    notificationIndex(context).getString("bindings", null)?.let { Json.decodeFromString<Map<String, ReminderNotificationBinding>>(it) }.orEmpty()

internal fun reminderNotificationBinding(context: Context, token: String): ReminderNotificationBinding? = notificationBindings(context)[token]

internal fun reminderName(ledger: CompiledLedger, notice: LedgerNotice): String {
    val subscription = ledger.subscriptions.getValue(notice.subscription)
    val fact = ledger.facts.facts.getValue(notice.fact).payload
    val plan = ledger.entitlements[notice.fact]?.definition?.plan ?: when (fact) {
        is LedgerEventPayload.PlanSchedule -> fact.plan
        is LedgerEventPayload.PlanPrice -> fact.plan
        is LedgerEventPayload.EntitlementPause -> ledger.entitlements[fact.entitlement]?.definition?.plan
        else -> null
    }
    return listOfNotNull(subscription.profile.name, plan?.let { ledger.plans[it]?.name }?.takeUnless { it == subscription.profile.name }).joinToString(" · ")
}

/** 始终以系统当前可见的通知为准，更新后的摘要只保留仍然有效的事项。 */
@SuppressLint("MissingPermission")
internal fun publishReminderBatch(context: Context, today: Long, active: Map<String, ReminderCard>, fresh: Set<String>) {
    val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
    val visible = manager.activeNotifications.filter { it.tag?.startsWith("subtrace://notice/") == true }
    val newMembers = active.filterKeys { it in fresh }.toSortedMap()
    val newTag = newMembers.takeIf { it.isNotEmpty() }?.let(::batchTag)
    val previousBindings = notificationBindings(context)
    val bindings = previousBindings.filterValues { binding ->
        binding.members.any { (tag, card) -> active[tag]?.proof == card.proof }
    }.toMutableMap()
    val previousByTag = previousBindings.entries.associateBy { it.value.tag }
    val cancelled = mutableListOf<Pair<String, Int>>()
    val updates = mutableListOf<Pair<String, Notification>>()

    fun prepare(tag: String, members: Map<String, ReminderCard>, previousTag: String?, previous: Notification?) {
        val binding = ReminderNotificationBinding(tag, members)
        val old = previousByTag[tag]
        val token = old?.takeIf { it.value == binding }?.key ?: UUID.randomUUID().toString()
        if (old != null && old.key != token) bindings.remove(old.key)
        bindings[token] = binding
        val updated = reminderNotification(context, token, binding, today, previous)
        if (tag != previousTag || previous == null || notificationChanged(previous, updated)) updates.add(tag to updated)
    }

    for (entry in visible) {
        val tag = requireNotNull(entry.tag)
        if (tag == newTag) continue
        val token = entry.notification.extras.getString(EXTRA_REMINDER_TOKEN)
        val members = token?.let(previousBindings::get)?.members?.keys ?: setOf(tag)
        val surviving = members.filterNot { it in fresh }.mapNotNull { member -> active[member]?.let { member to it } }.toMap().toSortedMap()
        if (surviving.isEmpty()) {
            token?.let(bindings::remove)
            cancelled.add(tag to entry.id)
            continue
        }
        val targetTag = if (surviving.size == 1) surviving.keys.single() else tag
        if (targetTag != tag) {
            token?.let(bindings::remove)
            cancelled.add(tag to entry.id)
        }
        prepare(targetTag, surviving, tag, entry.notification)
    }

    if (newTag != null) {
        val previous = visible.singleOrNull { it.tag == newTag }?.notification
        prepare(newTag, newMembers, newTag, previous)
    }
    if (bindings != previousBindings) {
        check(notificationIndex(context).edit().putString("bindings", Json.encodeToString(bindings)).commit()) { "无法保存提醒通知索引" }
    }
    cancelled.forEach { (tag, id) -> manager.cancel(tag, id) }
    updates.forEach { (tag, notification) -> manager.notify(tag, 0, notification) }
}

private fun batchTag(members: Map<String, ReminderCard>): String = if (members.size == 1) members.keys.single() else
    "subtrace://notice/summary/${UUID.nameUUIDFromBytes(members.keys.joinToString("\n").toByteArray(Charsets.UTF_8))}"

private fun notificationChanged(previous: Notification, updated: Notification): Boolean =
    previous.channelId != updated.channelId ||
        previous.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() != updated.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ||
        previous.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() != updated.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ||
        previous.extras.getString(EXTRA_REMINDER_TOKEN) != updated.extras.getString(EXTRA_REMINDER_TOKEN)

private fun noticeContent(context: Context, card: ReminderCard, today: Long): Pair<String, String> {
    val name = card.name.take(160)
    val notice = card.proof
    val remaining = notice.day - today
    if (notice.kind in renewalKinds) {
        val estimated = notice.kind == LedgerNoticeKind.ESTIMATED_RENEWAL
        val title = when {
            remaining < 0 -> if (estimated) R.string.renewal_estimate_past else R.string.renewal_notification_past
            remaining == 0L -> if (estimated) R.string.renewal_estimate_today else R.string.renewal_notification_today
            remaining == 1L -> if (estimated) R.string.reminder_estimate_tomorrow else R.string.reminder_expiry_tomorrow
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
    val title = if (notice.kind == LedgerNoticeKind.CASH_PENDING) context.getString(R.string.reminder_cash_pending, name) else
        context.getString(when {
            remaining < 0 -> R.string.notice_in_past
            remaining == 0L -> R.string.notice_today
            remaining == 1L -> R.string.reminder_notice_tomorrow
            else -> R.string.notice_in_days
        }, name, label, kotlin.math.abs(remaining))
    return title to context.getString(R.string.notice_date, label, LocalDate.ofEpochDay(notice.day))
}

private fun reminderNotification(context: Context, token: String, binding: ReminderNotificationBinding, today: Long,
    previous: Notification? = null): Notification {
    val cards = binding.members.values
    val card = cards.singleOrNull()
    val identity = Uri.parse(binding.tag).buildUpon().appendQueryParameter("token", token).build()
    val destination = Intent(context, MainActivity::class.java).setData(identity)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_REMINDER_TOKEN, token)
    val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    if (card == null) {
        destination.action = RenewalReminders.OPEN_RECENT
        destination.putExtra(EXTRA_REMINDER_LEDGER, cards.first().proof.ledgerId)
    } else {
        destination.putExtra(RenewalReminders.EXTRA_SUBSCRIPTION_ID, card.subscriptionId)
            .putExtra(RenewalReminders.EXTRA_RENEWAL_DAY, card.proof.day)
            .putExtra(RenewalReminders.EXTRA_RENEWAL_PROOF, Json.encodeToString(card.proof))
    }
    val pending = PendingIntent.getActivity(context, 0, destination, flags)
    val dismiss = PendingIntent.getBroadcast(context, 0, Intent(context, ReminderNotificationReceiver::class.java)
        .setData(identity).putExtra(EXTRA_REMINDER_TOKEN, token), flags)
    val contents = cards.take(7).map { noticeContent(context, it, today) }
    val channel = if (cards.any { it.important }) RenewalReminders.IMPORTANT_CHANNEL_ID else RenewalReminders.CHANNEL_ID
    return NotificationCompat.Builder(context, channel)
        .addExtras(Bundle().apply {
            putString(EXTRA_REMINDER_TOKEN, token)
            if (card != null) putString(RenewalReminders.EXTRA_RENEWAL_PROOF, Json.encodeToString(card.proof))
        })
        .setSmallIcon(R.drawable.ic_subtrace)
        .setCategory(NotificationCompat.CATEGORY_REMINDER)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setOnlyAlertOnce(true)
        .setAutoCancel(true)
        .setContentIntent(pending)
        .setDeleteIntent(dismiss)
        .apply {
            if (card != null) {
                val content = contents.single()
                setContentTitle(content.first)
                setContentText(content.second)
                if (card.proof.kind.canRegister || card.proof.kind == LedgerNoticeKind.CASH_PENDING) {
                    val cash = card.proof.kind == LedgerNoticeKind.CASH_PENDING
                    val register = PendingIntent.getActivity(context, 0, Intent(destination).setAction(
                        if (cash) RenewalReminders.OPEN_CASH else RenewalReminders.REGISTER_RENEWAL), flags)
                    addAction(0, context.getString(if (cash) R.string.reminder_fill_amount else R.string.reminder_register_renewal), register)
                }
                val change = Intent(context, ReminderNotificationActivity::class.java).setData(identity)
                    .putExtra(EXTRA_REMINDER_TOKEN, token)
                addAction(0, context.getString(R.string.reminder_snooze), PendingIntent.getActivity(context, 0,
                    Intent(change).setAction(SHOW_REMINDER_SNOOZE), flags))
                addAction(0, context.getString(R.string.reminder_close_period), PendingIntent.getActivity(context, 0,
                    Intent(change).setAction(SHOW_REMINDER_CLOSE), flags))
            } else {
                setContentTitle(context.getString(R.string.reminder_summary_title, cards.size))
                setContentText(contents.joinToString("；") { it.first })
                val summaryStyle = NotificationCompat.InboxStyle()
                contents.forEach { summaryStyle.addLine("${it.first} · ${it.second}") }
                if (cards.size > contents.size) summaryStyle.setSummaryText(context.getString(R.string.reminder_summary_more, cards.size - contents.size))
                setStyle(summaryStyle)
            }
            if (previous != null) setWhen(previous.`when`).setSilent(true)
        }
        .build()
}
