package icu.gxb.subtrace.platform

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.FxSettings
import icu.gxb.subtrace.domain.LedgerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.TimeUnit

@Serializable
private data class MarketQuotes(
    val rates: Map<String, JsonElement>,
    val base_code: String? = null,
    val base: String? = null,
)

data class RateRefresh(val updated: Int, val missing: List<String>, val changedSettings: Int = 0) {
    val message: String get() = buildString {
        append("已刷新 ").append(updated).append(" 个币种")
        if (missing.isNotEmpty()) append("，接口缺少有效汇率：").append(missing.joinToString("、"))
        if (changedSettings > 0) append("，已跳过设置变更的 ").append(changedSettings).append(" 个币种")
    }
}

object ExchangeUpdates {
    private const val WORK = "exchange-rates-daily"
    internal const val STATUS = "exchange-update-status"
    private val json = Json { ignoreUnknownKeys = true }
    private val refreshLock = Mutex()

    fun schedule(context: Context, state: LedgerState) {
        val manager = WorkManager.getInstance(context)
        if (state.rates.values.none { it.automatic }) {
            manager.cancelUniqueWork(WORK)
            return
        }
        val request = PeriodicWorkRequestBuilder<ExchangeWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(1, TimeUnit.DAYS)
            .build()
        manager.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    suspend fun firstQuote(settings: FxSettings, code: String): BigDecimal =
        requireNotNull(fetch(settings, setOf(code))[code]) { "接口缺少 $code 的有效汇率" }

    suspend fun refresh(store: LedgerStore, context: Context? = null): RateRefresh = refreshLock.withLock {
        val before = store.currencyRequest()
        val automatic = before.rates.keys
        if (automatic.isEmpty()) return@withLock RateRefresh(0, emptyList())
        val quotes = try {
            fetch(before.settings, automatic)
        } catch (error: IOException) {
            rememberStatus(context, before.settings, error.message ?: "请求汇率失败")
            throw error
        } catch (error: IllegalArgumentException) {
            rememberStatus(context, before.settings, error.message ?: "汇率响应无效")
            throw error
        }
        val eligible = store.applyCurrencyQuotes(before, quotes)
        val report = RateRefresh(eligible.count(quotes::containsKey), (eligible - quotes.keys).sorted(), automatic.size - eligible.size)
        if (eligible.isNotEmpty()) rememberStatus(context, before.settings, report.message)
        report
    }

    private fun rememberStatus(context: Context?, settings: FxSettings, message: String) {
        context?.getSharedPreferences(STATUS, Context.MODE_PRIVATE)?.edit()
            ?.putString("source", settings.apiTemplate)?.putString("base", settings.baseCurrency)
            ?.putString("message", message)?.putLong("time", System.currentTimeMillis())?.apply()
    }

    private suspend fun fetch(settings: FxSettings, codes: Set<String>): Map<String, BigDecimal> = withContext(Dispatchers.IO) {
        settings.validate()
        val url = URI.create(settings.apiTemplate.replace("{base}", settings.baseCurrency)).toURL()
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Accept", "application/json")
        try {
            val status = connection.responseCode
            if (status == 429 || status >= 500) throw IOException("汇率服务暂时不可用（HTTP $status）")
            require(status in 200..299) { "汇率接口返回 HTTP $status" }
            val document = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                json.decodeFromString<MarketQuotes>(reader.readText())
            }
            val resultBase = document.base_code ?: document.base
            require(resultBase == null || resultBase == settings.baseCurrency) { "汇率接口的基准币种与请求不一致" }
            buildMap {
                for (code in codes) {
                    val quote = (document.rates[code] as? JsonPrimitive)?.content?.toBigDecimalOrNull()
                    if (quote != null && quote.signum() > 0) {
                        val display = BigDecimal.ONE.divide(quote, 18, RoundingMode.HALF_UP)
                        if (display.signum() > 0 && settings.canonical(display).signum() > 0) put(code, quote)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }
}

class ExchangeWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        LedgerStore.open(applicationContext).use { store -> ExchangeUpdates.refresh(store, applicationContext) }
        Result.success()
    } catch (_: IOException) {
        android.util.Log.w("SubTrace", "汇率任务读取账本或网络请求失败")
        if (runAttemptCount < 3) Result.retry() else Result.failure()
    } catch (_: IllegalArgumentException) {
        android.util.Log.w("SubTrace", "汇率配置或响应无效")
        Result.failure()
    }
}
