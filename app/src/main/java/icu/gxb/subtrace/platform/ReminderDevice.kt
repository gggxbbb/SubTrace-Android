package icu.gxb.subtrace.platform

import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.data.eventlog.RepositoryState
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal data class ReminderHealth(
    val nextAt: Long?, val triggeredAt: Long?, val publishedAt: Long?, val problem: String?, val testAt: Long?,
)

@Serializable
private data class ReminderBook(
    val plan: ReminderPlan,
    val responses: Map<String, ReminderResponse>,
    val pending: Set<String> = emptySet(),
)

/** 每台设备独立持有计划及用户操作。闹钟路径只读取已准备好的计划。 */
internal object ReminderDevice {
    private const val BOOK = "book"
    private const val DIRTY = "dirty"
    private const val NEXT = "next"
    private const val TEST = "test"
    private const val TRIGGER = "trigger"
    private const val PUBLISHED = "published"
    private const val PROBLEM = "problem"
    private val lock = Any()
    private var writing = false
    private var generation = 0L

    private fun prefs(context: Context) = context.getSharedPreferences("reminder_device", Context.MODE_PRIVATE)
    private fun SharedPreferences.book(): ReminderBook? = getString(BOOK, null)?.let { Json.decodeFromString<ReminderBook>(it) }
    private fun SharedPreferences.timestamp(key: String) = getLong(key, 0L).takeIf { it > 0L }
    private fun SharedPreferences.Editor.save() = check(commit()) { "无法保存本机提醒状态" }

    fun changes(context: Context): Flow<Unit> = callbackFlow {
        val preferences = prefs(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        trySend(Unit)
        awaitClose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate()

    fun options(context: Context): ReminderOptions = with(prefs(context)) {
        ReminderOptions(getBoolean("exact", false), LocalTime.ofSecondOfDay(getLong("evening", 19 * 3600L)),
            getBoolean("quiet", false), LocalTime.ofSecondOfDay(getLong("quietStart", 22 * 3600L)),
            LocalTime.ofSecondOfDay(getLong("quietEnd", 8 * 3600L)))
    }

    fun updateOptions(context: Context, options: ReminderOptions) {
        synchronized(lock) {
            generation++
            prefs(context).edit().putBoolean(DIRTY, true).putBoolean("exact", options.exact)
                .putLong("evening", options.evening.toSecondOfDay().toLong()).putBoolean("quiet", options.quiet)
                .putLong("quietStart", options.quietStart.toSecondOfDay().toLong())
                .putLong("quietEnd", options.quietEnd.toSecondOfDay().toLong()).apply()
        }
        RenewalReminders.scanSoon(context)
    }

    private fun important(context: Context, ledger: String) =
        prefs(context).getStringSet("important.$ledger", emptySet()).orEmpty()

    fun isImportant(context: Context, ledgerId: String, subscriptionId: String) = subscriptionId in important(context, ledgerId)

    fun setImportant(context: Context, ledgerId: String, subscriptionId: String, enabled: Boolean) {
        synchronized(lock) {
            val previous = important(context, ledgerId)
            val selected = if (enabled) previous + subscriptionId else previous - subscriptionId
            generation++
            prefs(context).edit().putBoolean(DIRTY, true).putStringSet("important.$ledgerId", selected).apply()
        }
        RenewalReminders.scanSoon(context)
    }

    fun closedKeys(context: Context, ledgerId: String): Set<String> {
        val book = prefs(context).book()?.takeIf { it.plan.ledgerId == ledgerId } ?: return emptySet()
        return book.responses.filterValues { it.closed }.keys
    }

    fun pending(context: Context, ledgerId: String): List<ReminderCard> = pendingEntries(context, ledgerId).map { it.card }

    fun pendingEntries(context: Context, ledgerId: String): List<ReminderEntry> {
        val saved = prefs(context)
        if (saved.getBoolean(DIRTY, false)) return emptyList()
        val book = saved.book()?.takeIf { it.plan.ledgerId == ledgerId } ?: return emptyList()
        val now = System.currentTimeMillis()
        return book.plan.entries.filter { it.until > now && it.card.key in book.pending }
    }

    fun status(context: Context): ReminderHealth = with(prefs(context)) {
        ReminderHealth(timestamp(NEXT), timestamp(TRIGGER), timestamp(PUBLISHED), getString(PROBLEM, null), timestamp(TEST))
    }

    fun reportProblem(context: Context, problem: String) = prefs(context).edit().putString(PROBLEM, problem).apply()

    fun scheduleTest(context: Context, atMillis: Long) = synchronized(lock) {
        prefs(context).edit().putLong(TEST, atMillis).apply()
        ReminderAlarms.replace(context, ReminderAlarms.TEST, atMillis, options(context).exact)
    }

    fun runTest(context: Context, atMillis: Long) {
        synchronized(lock) {
            if (prefs(context).timestamp(TEST) != atMillis) return
            prefs(context).edit().remove(TEST).save()
        }
        publishReminderTest(context, atMillis)
    }

    fun resetSchedule(context: Context) = synchronized(lock) {
        generation++
        prefs(context).edit().putBoolean(DIRTY, true).remove(NEXT).apply()
        prefs(context).timestamp(TEST)?.let { ReminderAlarms.replace(context, ReminderAlarms.TEST, it, options(context).exact) }
    }

    fun ledgerWriting(context: Context, started: Boolean) {
        synchronized(lock) {
            generation++
            if (started) prefs(context).edit().putBoolean(DIRTY, true).save()
            writing = started
        }
        if (!started) RenewalReminders.scanSoon(context)
    }

    suspend fun rebuild(context: Context, store: LedgerStore, scheduledAt: Long) {
        val revision = synchronized(lock) { if (writing) return else generation }
        val ledger = store.awaitCompiled()
        val now = ZonedDateTime.now()
        val plan = reminderPlan(ledger, now, options(context), important(context, ledger.facts.ledgerId.value))
        synchronized(lock) {
            if (writing || generation != revision || (store.repositoryStatus.value as? RepositoryState.Ready)?.ledger !== ledger) return
            val saved = prefs(context)
            val old = saved.book()?.takeIf { it.plan.ledgerId == plan.ledgerId }
            val legacy = context.getSharedPreferences("renewal_deliveries", Context.MODE_PRIVATE)
            val replies = mutableMapOf<String, ReminderResponse>()
            for (entry in plan.entries) {
                val key = entry.card.key
                val previous = old?.responses?.get(key)
                if (previous != null) {
                    val scheduled = entry.slots.firstOrNull { it.tag == previous.tag }
                    replies[key] = when {
                        scheduled != null -> previous.copy(important = scheduled.important)
                        previous.tag?.contains("/snooze/") == true -> previous.copy(important = entry.card.important)
                        else -> previous.copy(tag = null)
                    }
                } else entry.slots.lastOrNull { legacy.contains(it.tag) }?.let {
                    replies[key] = ReminderResponse(rank = it.rank, tag = it.tag)
                }
            }
            val target = saved.timestamp(NEXT)
            if (target != null && target <= now.toInstant().toEpochMilli() || scheduledAt > 0L) {
                saved.edit().putLong(TRIGGER, now.toInstant().toEpochMilli()).apply()
            }
            deliver(context, ReminderBook(plan, replies), now)
            if (legacy.all.isNotEmpty()) legacy.edit().clear().apply()
            saved.timestamp(TEST)?.let { ReminderAlarms.replace(context, ReminderAlarms.TEST, it, options(context).exact) }
        }
    }

    fun trigger(context: Context, target: Long) {
        synchronized(lock) {
            val saved = prefs(context)
            if (saved.timestamp(NEXT) != target) return
            val now = ZonedDateTime.now()
            saved.edit().putLong(TRIGGER, now.toInstant().toEpochMilli()).apply()
            val book = saved.book()
            if (!writing && !saved.getBoolean(DIRTY, false) && book?.plan?.deviceZone == now.zone.id) {
                deliver(context, book, now)
            }
        }
        RenewalReminders.scanSoon(context)
    }

    fun act(context: Context, card: ReminderCard, action: ReminderAction): Boolean = synchronized(lock) {
        val saved = prefs(context)
        val book = saved.book() ?: return false
        if (writing || saved.getBoolean(DIRTY, false)) return false
        val now = ZonedDateTime.now()
        val entry = book.plan.entries.singleOrNull { it.card.key == card.key && it.card.proof == card.proof &&
            it.card.subscriptionId == card.subscriptionId } ?: return false
        val previous = book.responses[card.key] ?: ReminderResponse()
        if (previous.closed || entry.until <= now.toInstant().toEpochMilli() || card.key !in book.pending) return false
        val changed = when (action) {
            ReminderAction.OPEN -> previous.copy(opened = true)
            ReminderAction.DISMISS -> previous.copy(dismissed = true)
            ReminderAction.CLOSE -> previous.copy(closed = true, snooze = null, tag = null)
            else -> {
                val at = options(context).snoozeChoices(entry.until, now).singleOrNull { it.action == action }
                    ?.at?.toInstant()?.toEpochMilli() ?: return false
                previous.copy(snooze = at, tag = null)
            }
        }
        val updated = book.copy(responses = book.responses + (card.key to changed))
        deliver(context, updated, now)
        if (action == ReminderAction.CLOSE) RenewalReminders.scanSoon(context)
        true
    }

    fun actNotification(context: Context, token: String, action: ReminderAction): Boolean = synchronized(lock) {
        val saved = prefs(context)
        if (writing || saved.getBoolean(DIRTY, false)) return false
        val binding = reminderNotificationBinding(context, token) ?: return false
        val book = saved.book() ?: return false
        val now = ZonedDateTime.now()
        if (book.plan.deviceZone != now.zone.id) return false
        val zone = ZoneId.of(book.plan.ledgerZone)
        val options = options(context)
        val valid = book.plan.entries.filter { entry ->
            val response = book.responses[entry.card.key] ?: return@filter false
            val recorded = response.tag?.let(binding.members::get) ?: return@filter false
            !response.opened && !response.dismissed && recorded.key == entry.card.key &&
                recorded.subscriptionId == entry.card.subscriptionId && recorded.proof == entry.card.proof &&
                entry.decision(response, now, zone, options).pending
        }
        if (valid.isEmpty()) return false
        if (action != ReminderAction.OPEN && action != ReminderAction.DISMISS) {
            if (binding.members.size != 1) return false
            val entry = valid.singleOrNull() ?: return false
            return act(context, entry.card, action)
        }
        val responses = book.responses.toMutableMap()
        for (entry in valid) {
            val previous = responses.getValue(entry.card.key)
            responses[entry.card.key] = if (action == ReminderAction.OPEN) previous.copy(opened = true) else previous.copy(dismissed = true)
        }
        saved.edit().putString(BOOK, Json.encodeToString(book.copy(responses = responses))).save()
        true
    }

    private fun deliver(context: Context, book: ReminderBook, now: ZonedDateTime) {
        val options = options(context)
        val zone = ZoneId.of(book.plan.ledgerZone)
        val today = now.withZoneSameInstant(zone).toLocalDate().toEpochDay()
        val deviceDay = now.toLocalDate().toEpochDay()
        val millis = now.toInstant().toEpochMilli()
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val enabled = manager.areNotificationsEnabled()
        val ordinary = enabled && manager.getNotificationChannel(RenewalReminders.CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
        val important = enabled && manager.getNotificationChannel(RenewalReminders.IMPORTANT_CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
        val replies = book.responses.toMutableMap()
        val active = mutableMapOf<String, ReminderCard>()
        val fresh = mutableSetOf<String>()
        val pending = mutableSetOf<String>()
        var next = book.plan.refreshAt?.takeIf { it > millis } ?: Long.MAX_VALUE
        var checkAt = Long.MAX_VALUE
        var problem: String? = null
        for (entry in book.plan.entries) {
            val card = entry.card
            val before = replies[card.key] ?: ReminderResponse()
            val decision = entry.decision(before, now, zone, options)
            val slot = decision.due
            if (slot != null) {
                if (if (slot.important) important else ordinary) {
                    val snoozed = before.snooze != null
                    val previousCount = if (before.automaticDay == deviceDay) before.automaticCount else 0
                    replies[card.key] = before.copy(rank = slot.rank, tag = slot.tag, publishedAt = millis,
                        snooze = null, dismissed = false, opened = false, important = slot.important,
                        automaticDay = deviceDay, automaticCount = previousCount + if (snoozed) 0 else 1)
                    fresh.add(slot.tag)
                } else problem = if (!enabled) "应用通知已关闭" else if (slot.important) "重要提醒渠道已关闭" else "到期提醒渠道已关闭"
            }
            val response = replies[card.key]
            if (decision.pending) {
                pending.add(card.key)
                if (response?.tag != null && !response.dismissed && !response.opened &&
                    (if (response.important) important else ordinary)) {
                    active[response.tag] = card.copy(important = response.important)
                }
            }
            val future = if (slot != null && before.snooze != null && response?.snooze == null)
                entry.decision(requireNotNull(response), now, zone, options).next else decision.next
            if (future != null) {
                next = minOf(next, future.at)
                val verification = if (future.important) future else entry.slots.firstOrNull {
                    it.important && it.at > future.at && it.at < entry.until
                }
                if (verification != null) checkAt = minOf(checkAt, verification.at)
            }
        }
        val target = next.takeUnless { it == Long.MAX_VALUE }
        ReminderAlarms.replace(context, ReminderAlarms.DELIVER, target, options.exact && target != book.plan.refreshAt)
        if (checkAt != Long.MAX_VALUE) RenewalReminders.verifyImportant(context, checkAt)
        publishReminderBatch(context, today, active, fresh)
        val updated = book.copy(responses = replies, pending = pending)
        val change = prefs(context).edit().putString(BOOK, Json.encodeToString(updated)).putBoolean(DIRTY, false)
            .putLong(NEXT, target ?: 0L).putString(PROBLEM, problem)
        if (fresh.isNotEmpty()) change.putLong(PUBLISHED, millis)
        change.save()
    }
}
