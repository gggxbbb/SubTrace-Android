package icu.gxb.subtrace.platform

import android.Manifest
import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.util.Log
import icu.gxb.subtrace.R
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.LedgerNoticeKind
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.reminderPolicy
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class CalendarItem(val key: String, val title: String, val start: Long, val muted: Boolean)

internal data class CalendarSyncStatus(
    val enabled: Boolean, val permitted: Boolean, val minutes: Set<Int>, val problem: String?, val available: Boolean,
)

internal fun LedgerNoticeKind.label(context: Context): String = when (this) {
    LedgerNoticeKind.RENEWAL -> "到期"
    LedgerNoticeKind.ESTIMATED_RENEWAL -> "预计续费"
    LedgerNoticeKind.EXPIRY -> "到期不续"
    LedgerNoticeKind.TRIAL_END -> context.getString(R.string.notice_trial_end)
    LedgerNoticeKind.FIRST_CHARGE -> context.getString(R.string.notice_first_charge)
    LedgerNoticeKind.GRACE_END -> context.getString(R.string.notice_grace_end)
    LedgerNoticeKind.ADDON_END -> context.getString(R.string.notice_addon_end)
    LedgerNoticeKind.PRICE_INCREASE -> context.getString(R.string.notice_price_increase)
    LedgerNoticeKind.SERVICE_START -> context.getString(R.string.notice_service_start)
    LedgerNoticeKind.PAUSE_END -> context.getString(R.string.notice_pause_end)
    LedgerNoticeKind.PLAN_CHANGE -> context.getString(R.string.notice_plan_change)
    LedgerNoticeKind.CASH_PENDING -> "实付金额待确认"
}

/** 日历与近期页共用账本事项，只投影标题和时刻。每项的标识在改名和调整时间后保持稳定。 */
private fun calendarItems(context: Context, ledger: CompiledLedger, zone: ZoneId): List<CalendarItem> {
    val ledgerId = ledger.facts.ledgerId.value
    val today = LocalDate.now(ledger.timezone).toEpochDay()
    val time = ReminderTiming.from(reminderPolicy(ledger.settings)).time
    val closed = ReminderDevice.closedKeys(context, ledgerId)
    return LedgerQueries(ledger).notices(today).mapNotNull { notice ->
        if (notice.day < today) return@mapNotNull null
        val identity = "$ledgerId/${notice.subscription.value}/${notice.fact.value}/${notice.kind.name}"
        val name = ledger.subscriptions.getValue(notice.subscription).profile.name
        CalendarItem(
            UUID.nameUUIDFromBytes(identity.toByteArray()).toString(),
            "$name · ${notice.kind.label(context)}",
            reminderMoment(notice.day, time, ledger.timezone, zone).toInstant().toEpochMilli(),
            muted = reminderTag(ledgerId, notice, 0) in closed,
        )
    }
}

internal object SubscriptionCalendar {
    val permissions = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
    private val defaults = setOf(0, 1440)
    private val lock = Mutex()
    private val revision = MutableStateFlow(0L)
    private const val MINUTES = "sync_minutes"
    private const val PROBLEM = "sync_problem"
    private fun preferences(context: Context) = context.getSharedPreferences("reminder_calendar", Context.MODE_PRIVATE)

    fun account(context: Context) = Account("SubTrace", context.getString(R.string.calendar_account_type))

    private fun enabled(context: Context): Boolean {
        val owner = account(context)
        return owner in AccountManager.get(context).getAccountsByType(owner.type)
    }

    private fun permitted(context: Context) = permissions.all {
        context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    private fun available(context: Context) =
        context.packageManager.resolveContentProvider(CalendarContract.AUTHORITY, 0) != null

    private fun minutes(context: Context): Set<Int> =
        preferences(context).getStringSet(MINUTES, null)?.map(String::toInt)?.toSet() ?: defaults

    fun status(context: Context) = CalendarSyncStatus(
        enabled(context), permitted(context), minutes(context), preferences(context).getString(PROBLEM, null), available(context),
    )

    fun changes(context: Context): Flow<Unit> = revision.map { Unit }

    private suspend fun perform(context: Context, operation: suspend () -> Unit) = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                operation()
                preferences(context).edit().remove(PROBLEM).apply()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val reason = when (error) {
                    is SecurityException -> "请授予日历读写权限"
                    is java.io.IOException -> "无法读取本机账本，请检查账本状态"
                    else -> "系统日历同步失败，请检查系统日历和账户设置"
                }
                preferences(context).edit().putString(PROBLEM, reason).apply()
                throw error
            } finally {
                revision.update { it + 1 }
            }
        }
    }

    suspend fun enable(context: Context) = perform(context) {
        check(available(context)) { "设备缺少系统日历服务" }
        if (!permitted(context)) throw SecurityException("请授予日历读写权限")
        check(enabled(context) || AccountManager.get(context).addAccountExplicitly(account(context), null, null)) {
            "无法创建 SubTrace 日历账户"
        }
        publish(context)
    }

    suspend fun disable(context: Context) = perform(context) {
        if (!enabled(context)) return@perform
        val owner = account(context)
        if (permitted(context) && available(context)) SubscriptionCalendarProvider(context, owner).clear()
        check(AccountManager.get(context).removeAccountExplicitly(owner)) { "无法移除 SubTrace 日历账户" }
    }

    suspend fun setMinutes(context: Context, minutes: Set<Int>) = perform(context) {
        require(minutes.size <= 10 && minutes.all { it >= 0 }) { "提醒时间无效" }
        check(preferences(context).edit().putStringSet(MINUTES, minutes.map(Int::toString).toSet()).commit()) {
            "无法保存日历提醒时间"
        }
        if (enabled(context)) publish(context)
    }

    suspend fun refresh(context: Context) = perform(context) {
        if (enabled(context)) publish(context)
    }

    private suspend fun publish(context: Context) {
        if (!permitted(context)) throw SecurityException("请授予日历读写权限")
        check(available(context)) { "设备缺少系统日历服务" }
        val zone = ZoneId.systemDefault()
        val entries = LedgerStore.open(context).use { calendarItems(context, it.awaitCompiled(), zone) }
        if (enabled(context)) SubscriptionCalendarProvider(context, account(context)).sync(entries, zone, minutes(context))
    }

    /** 日历写入失败单独记录并在设置中提示，已成功的本机通知仍保持原有投递记录。 */
    suspend fun refreshIfEnabled(context: Context) {
        if (!enabled(context)) return
        try {
            refresh(context)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.e("SubTrace", "系统日历同步失败：${error.javaClass.simpleName}")
        }
    }
}
