package icu.gxb.subtrace.platform

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.R
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.LedgerNotice
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.RepositoryState
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

class AgendaWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) = AgendaWidgets.request(context)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) =
        AgendaWidgets.request(context)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AgendaWidgets.MIDNIGHT) AgendaWidgets.request(context)
        else super.onReceive(context, intent)
    }

    override fun onDisabled(context: Context) = AgendaWidgets.schedule(context, null)
}

class AgendaWidgetWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        AgendaWidgets.refresh(applicationContext)
        Result.success()
    }
}

internal object AgendaWidgets {
    const val OPEN = "icu.gxb.subtrace.action.WIDGET_SUBSCRIPTION"
    const val MIDNIGHT = "icu.gxb.subtrace.action.WIDGET_NEW_DAY"
    private const val WORK = "agenda-widget-refresh"
    private val lock = Mutex()

    private fun preferences(context: Context) = context.getSharedPreferences("home_widget", Context.MODE_PRIVATE)

    fun namesVisible(context: Context, ledgerId: String) = preferences(context).getString("visible_ledger", null) == ledgerId

    suspend fun setNamesVisible(context: Context, ledgerId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        check(preferences(context).edit().putString("visible_ledger", ledgerId.takeIf { enabled }).commit()) {
            "无法保存小组件显示设置"
        }
        refresh(context)
    }

    fun request(context: Context) {
        val manager = context.getSystemService(AppWidgetManager::class.java) ?: return
        if (manager.getAppWidgetIds(ComponentName(context, AgendaWidgetProvider::class.java)).isEmpty()) return
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<AgendaWidgetWorker>().build())
    }

    fun schedule(context: Context, at: Long?) {
        val alarms = requireNotNull(context.getSystemService(AlarmManager::class.java))
        val intent = Intent(context, AgendaWidgetProvider::class.java).setAction(MIDNIGHT)
        val next = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        if (at == null) alarms.cancel(next) else alarms.set(AlarmManager.RTC, at, next)
    }

    suspend fun refresh(context: Context) = lock.withLock {
        val manager = context.getSystemService(AppWidgetManager::class.java) ?: return@withLock
        val ids = manager.getAppWidgetIds(ComponentName(context, AgendaWidgetProvider::class.java))
        if (ids.isEmpty()) return@withLock
        val state = LedgerStore.open(context).use { store ->
            store.repositoryStatus.first { it != RepositoryState.Loading }
        }
        val ledger = (state as? RepositoryState.Ready)?.ledger
        val date = ledger?.let { LocalDate.now(it.timezone) }
        val entries = if (ledger == null || date == null) emptyList() else {
            val today = date.toEpochDay()
            LedgerQueries(ledger).notices(today).filter { it.day >= today }
        }
        val visible = ledger != null && namesVisible(context, ledger.facts.ledgerId.value)
        for (id in ids) {
            val options = manager.getAppWidgetOptions(id)
            val configuration = context.resources.configuration
            val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val width = options.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
            val height = options.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
            val scale = configuration.fontScale.coerceAtLeast(1f)
            val count = ((height - 56) / (52 * scale)).toInt().coerceIn(1, 6)
            manager.updateAppWidget(id, render(context, ledger, date, entries.take(count), visible, width < 232 * scale))
        }
        if (ledger != null && date != null) {
            schedule(context, date.plusDays(1).atStartOfDay(ledger.timezone).toInstant().toEpochMilli())
        }
    }

    private fun render(context: Context, ledger: CompiledLedger?, today: LocalDate?, entries: List<LedgerNotice>,
                       visible: Boolean, narrow: Boolean): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.agenda_widget)
        val recent = Intent(context, MainActivity::class.java).setAction(RenewalReminders.OPEN_RECENT)
        views.setOnClickPendingIntent(android.R.id.background, PendingIntent.getActivity(context, 0, recent, PendingIntent.FLAG_IMMUTABLE))
        val inset = (8 * context.resources.displayMetrics.density).roundToInt()
        val horizontal = if (narrow) inset else inset * 2
        views.setViewPadding(android.R.id.background, horizontal, 0, horizontal, inset)
        views.setViewVisibility(R.id.widget_more, if (narrow) View.GONE else View.VISIBLE)
        // 桌面会在同一个视图上重新应用更新，清空最后一项时也要移除旧行和点击入口。
        views.removeAllViews(R.id.widget_items)
        views.setViewVisibility(R.id.widget_items, if (entries.isEmpty()) View.GONE else View.VISIBLE)
        views.setViewVisibility(R.id.widget_empty, if (entries.isEmpty()) View.VISIBLE else View.GONE)
        views.setTextViewText(R.id.widget_empty, context.getString(if (ledger == null) R.string.widget_unavailable else R.string.widget_empty))
        if (ledger == null || today == null || entries.isEmpty()) return views
        for (entry in entries) {
            val date = LocalDate.ofEpochDay(entry.day)
            val label = when (date) {
                today -> context.getString(R.string.widget_today)
                today.plusDays(1) -> context.getString(R.string.widget_tomorrow)
                else -> {
                    val day = "${date.monthValue}/${date.dayOfMonth}"
                    when {
                        date.year == today.year -> day
                        narrow -> "${date.year}\n$day"
                        else -> "${date.year}/$day"
                    }
                }
            }
            val kind = entry.kind.label(context)
            val row = RemoteViews(context.packageName, R.layout.agenda_widget_item)
            row.setTextViewText(R.id.widget_date, label)
            val name = if (visible) ledger.subscriptions.getValue(entry.subscription).profile.name else null
            row.setTextViewText(R.id.widget_title, name ?: kind)
            row.setTextViewText(R.id.widget_kind, kind)
            row.setViewVisibility(R.id.widget_kind, if (visible) View.VISIBLE else View.GONE)
            row.setContentDescription(R.id.widget_item, listOfNotNull(date.toString(), name, kind).joinToString("，"))
            val proof = entry.proof(ledger)
            val uri = Uri.Builder().scheme("subtrace").authority("widget").appendPath(proof.ledgerId)
                .appendPath(entry.subscription.value).appendPath(proof.fact).appendPath(proof.kind.name).build()
            val intent = Intent(context, MainActivity::class.java).setAction(OPEN).setData(uri)
                .putExtra(RenewalReminders.EXTRA_SUBSCRIPTION_ID, entry.subscription.value)
                .putExtra(RenewalReminders.EXTRA_RENEWAL_PROOF, Json.encodeToString(proof))
            row.setOnClickPendingIntent(R.id.widget_item, PendingIntent.getActivity(context, 0, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            views.addView(R.id.widget_items, row)
        }
        return views
    }
}
