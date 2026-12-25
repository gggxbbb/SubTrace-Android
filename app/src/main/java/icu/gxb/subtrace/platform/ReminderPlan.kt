package icu.gxb.subtrace.platform

import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.LedgerNoticeKind
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.reminderPolicy
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.serialization.Serializable

internal data class ReminderOptions(
    val exact: Boolean = false,
    val evening: LocalTime = LocalTime.of(19, 0),
    val quiet: Boolean = false,
    val quietStart: LocalTime = LocalTime.of(22, 0),
    val quietEnd: LocalTime = LocalTime.of(8, 0),
) {
    init { require(!quiet || quietStart != quietEnd) { "静默开始和结束时间须不同" } }
}

internal enum class ReminderAction { HALF_HOUR, TWO_HOURS, TONIGHT, CLOSE, OPEN, DISMISS }

@Serializable
internal data class ReminderCard(
    val key: String, val subscriptionId: String, val name: String, val proof: ReminderProof, val important: Boolean,
)

internal val LedgerNoticeKind.supportsImportant: Boolean get() = when (this) {
    LedgerNoticeKind.RENEWAL, LedgerNoticeKind.ESTIMATED_RENEWAL, LedgerNoticeKind.EXPIRY,
    LedgerNoticeKind.FIRST_CHARGE, LedgerNoticeKind.TRIAL_END, LedgerNoticeKind.GRACE_END,
    LedgerNoticeKind.ADDON_END, LedgerNoticeKind.PRICE_INCREASE -> true
    else -> false
}

internal fun importantNoticeDays(ledger: CompiledLedger, subscription: String, today: Long): List<Long> =
    LedgerQueries(ledger).notices(today).asSequence()
        .filter { it.subscription.value == subscription && it.kind.supportsImportant && it.day >= today }
        .map { it.day }.distinct().sorted().toList()

/** 选取落在指定账本业务日期内的设备当地时刻。夏令时短日缺少该时刻时使用该日的首个有效时刻。 */
internal fun reminderMoment(day: Long, time: LocalTime, ledgerZone: ZoneId, deviceZone: ZoneId = ZoneId.systemDefault()): ZonedDateTime {
    val date = LocalDate.ofEpochDay(day)
    val start = date.atStartOfDay(ledgerZone).withZoneSameInstant(deviceZone)
    val candidate = start.toLocalDate().atTime(time).atZone(deviceZone)
    val target = if (candidate < start) candidate.toLocalDate().plusDays(1).atTime(time).atZone(deviceZone) else candidate
    return target.takeIf { it.withZoneSameInstant(ledgerZone).toLocalDate() == date } ?: start
}

internal fun ReminderOptions.afterQuiet(moment: ZonedDateTime): ZonedDateTime {
    if (!quiet) return moment
    val time = moment.toLocalTime()
    val overnight = quietStart > quietEnd
    val inside = if (overnight) time >= quietStart || time < quietEnd else time >= quietStart && time < quietEnd
    if (!inside) return moment
    val date = if (overnight && time >= quietStart) moment.toLocalDate().plusDays(1) else moment.toLocalDate()
    return date.atTime(quietEnd).atZone(moment.zone)
}

internal data class SnoozeChoice(val action: ReminderAction, val at: ZonedDateTime, val deferredByQuietHours: Boolean)

internal fun ReminderOptions.snoozeChoice(
    action: ReminderAction, now: ZonedDateTime = ZonedDateTime.now(),
): SnoozeChoice? {
    val time = when (action) {
        ReminderAction.HALF_HOUR -> now.plusMinutes(30)
        ReminderAction.TWO_HOURS -> now.plusHours(2)
        ReminderAction.TONIGHT -> now.with(evening).takeIf { it > now } ?: return null
        else -> error("该操作没有指定稍后提醒时间")
    }
    val at = afterQuiet(time)
    return SnoozeChoice(action, at, at.isAfter(time))
}

internal fun ReminderOptions.snoozeChoices(until: Long, now: ZonedDateTime): List<SnoozeChoice> =
    listOf(ReminderAction.HALF_HOUR, ReminderAction.TWO_HOURS, ReminderAction.TONIGHT)
        .mapNotNull { action -> snoozeChoice(action, now) }
        .filter { it.at.isAfter(now) && it.at.toInstant().toEpochMilli() < until }
        .distinctBy { it.at.toInstant() }
        .sortedBy { it.at.toInstant() }

private val minimumGap = Duration.ofHours(4)

internal fun importantReminderMoments(
    day: Long, morning: LocalTime, options: ReminderOptions, ledgerZone: ZoneId, deviceZone: ZoneId = ZoneId.systemDefault(),
): List<ZonedDateTime> {
    val moments = listOf(morning, options.evening)
        .map { options.afterQuiet(reminderMoment(day - 1, it, ledgerZone, deviceZone)) }
        .filter { it.withZoneSameInstant(ledgerZone).toLocalDate().toEpochDay() == day - 1 }
        .sorted()
    return if (moments.size == 2 && Duration.between(moments.first(), moments.last()) < minimumGap)
        moments.take(1) else moments
}

@Serializable
internal data class ReminderSlot(val at: Long, val rank: Long, val tag: String, val important: Boolean)

@Serializable
internal data class ReminderEntry(val card: ReminderCard, val slots: List<ReminderSlot>, val until: Long)

@Serializable
internal data class ReminderPlan(
    val ledgerId: String, val ledgerZone: String, val deviceZone: String,
    val entries: List<ReminderEntry>, val refreshAt: Long?,
)

@Serializable
internal data class ReminderResponse(
    val rank: Long = Long.MIN_VALUE, val tag: String? = null, val publishedAt: Long? = null,
    val closed: Boolean = false, val snooze: Long? = null, val opened: Boolean = false, val dismissed: Boolean = false,
    val automaticDay: Long? = null, val automaticCount: Int = 0, val important: Boolean = false,
)

internal fun reminderPlan(
    ledger: CompiledLedger, now: ZonedDateTime, options: ReminderOptions, importantIds: Set<String>,
): ReminderPlan {
    val id = ledger.facts.ledgerId.value
    val zone = ledger.timezone
    val today = now.withZoneSameInstant(zone).toLocalDate().toEpochDay()
    val timing = ReminderTiming.from(reminderPolicy(ledger.settings))
    val horizon = now.plusDays(14).toInstant().toEpochMilli()
    var refresh: Long? = null
    val entries = LedgerQueries(ledger).notices(today).mapNotNull { notice ->
        val owner = notice.subscription.value
        val pending = notice.kind == LedgerNoticeKind.CASH_PENDING
        val important = owner in importantIds && notice.kind.supportsImportant
        val offsets = if (pending) listOf(0) else ledger.subscriptions.getValue(notice.subscription).profile.remindDays
        if (offsets.isEmpty() && !important) return@mapNotNull null
        val overdue = !pending && offsets.isNotEmpty() && timing.afterExpiry &&
            notice.kind !in setOf(LedgerNoticeKind.SERVICE_START, LedgerNoticeKind.PAUSE_END, LedgerNoticeKind.PLAN_CHANGE)
        val until = if (pending) Long.MAX_VALUE else LocalDate.ofEpochDay(notice.day + if (overdue) 8 else 1)
            .atStartOfDay(zone).toInstant().toEpochMilli()
        if (now.toInstant().toEpochMilli() >= until) return@mapNotNull null
        val key = reminderTag(id, notice, 0)
        val slots = buildList {
            for (offset in offsets + if (overdue) listOf(ReminderTiming.OVERDUE) else emptyList()) {
                if (important && offset == 1) continue
                val moment = options.afterQuiet(reminderMoment(notice.day - offset, timing.time, zone, now.zone))
                add(ReminderSlot(moment.toInstant().toEpochMilli(), -2L * offset, reminderTag(id, notice, offset),
                    important && offset == 0))
            }
            if (important) importantReminderMoments(notice.day, timing.time, options, zone, now.zone).forEachIndexed { index, time ->
                val tag = reminderTag(id, notice, 1) + if (index == 1) "/evening" else ""
                add(ReminderSlot(time.toInstant().toEpochMilli(), -2L + index, tag, true))
            }
        }.sortedBy { it.rank }
        val next = slots.filter { it.at > horizon }.minOfOrNull { it.at }
        if (next != null) refresh = minOf(refresh ?: Long.MAX_VALUE, next - Duration.ofDays(7).toMillis())
        val scheduled = slots.filter { it.at <= horizon }
        if (scheduled.isEmpty()) return@mapNotNull null
        ReminderEntry(ReminderCard(key, owner, reminderName(ledger, notice), notice.proof(ledger), important), scheduled, until)
    }
    return ReminderPlan(id, zone.id, now.zone.id, entries, refresh)
}

internal data class ReminderDecision(val due: ReminderSlot?, val next: ReminderSlot?, val pending: Boolean)

internal fun ReminderEntry.decision(
    response: ReminderResponse, now: ZonedDateTime, ledgerZone: ZoneId, options: ReminderOptions,
): ReminderDecision {
    val millis = now.toInstant().toEpochMilli()
    val empty = ReminderDecision(null, null, false)
    if (response.closed || millis >= until) return empty
    val today = now.withZoneSameInstant(ledgerZone).toLocalDate().toEpochDay()
    val valid = slots.filter { slot ->
        card.proof.kind == LedgerNoticeKind.CASH_PENDING || if (today > card.proof.day) slot.rank > 0 else slot.rank <= 0
    }
    val reached = valid.lastOrNull { it.at <= millis }
    val pending = reached != null || (response.tag != null && valid.any { it.rank == response.rank })
    val quietUntil = options.afterQuiet(now).toInstant().toEpochMilli()
    val snooze = response.snooze
    if (snooze != null && snooze < until) {
        val at = maxOf(snooze, quietUntil)
        val rank = maxOf(response.rank, reached?.rank ?: Long.MIN_VALUE)
        val slot = ReminderSlot(at, rank, "${card.key}/snooze/$snooze", card.important)
        return if (at > millis) ReminderDecision(null, slot, false) else ReminderDecision(slot, null, true)
    }
    val future = slots.firstOrNull { it.rank > response.rank && it.at > millis && it.at < until }
    val due = reached?.takeIf { it.rank > response.rank } ?: return ReminderDecision(null, future, pending)
    if (quietUntil > millis) {
        return ReminderDecision(null, due.copy(at = quietUntil).takeIf { quietUntil < until } ?: future, pending)
    }
    val count = if (response.automaticDay == now.toLocalDate().toEpochDay()) response.automaticCount else 0
    val recent = response.publishedAt?.let { Duration.between(Instant.ofEpochMilli(it), Instant.ofEpochMilli(due.at)) < minimumGap } == true
    if (count >= 2 || (recent && (due.rank == -1L || response.tag?.contains("/snooze/") == true))) {
        return ReminderDecision(null, future, pending)
    }
    return ReminderDecision(due, future, pending)
}
