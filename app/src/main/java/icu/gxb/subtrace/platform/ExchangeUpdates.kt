package icu.gxb.subtrace.platform

import android.content.Context
import androidx.work.Constraints
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.data.CurrencyRequest
import icu.gxb.subtrace.domain.FxSettings
import icu.gxb.subtrace.domain.MarketQuoteEvidence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

@Serializable
private data class MarketQuotes(
    val rates: Map<String, JsonElement>,
    val base_code: String? = null,
    val base: String? = null,
    val time_last_update_unix: Long? = null,
)

internal data class FetchedMarketQuotes(val rates: Map<String, BigDecimal>, val evidence: MarketQuoteEvidence)
internal data class FirstMarketQuote(val request: CurrencyRequest, val grant: ExchangeGrant, val value: BigDecimal, val evidence: MarketQuoteEvidence)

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

    internal fun schedule(context: Context, request: CurrencyRequest) {
        val manager = WorkManager.getInstance(context)
        if (request.rates.isEmpty() || ExchangeAuthorization.grantFor(context, request) == null) {
            manager.cancelUniqueWork(WORK)
            return
        }
        val request = PeriodicWorkRequestBuilder<ExchangeWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(1, TimeUnit.DAYS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        manager.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    internal suspend fun firstQuote(store: LedgerStore, context: Context, code: String): FirstMarketQuote {
        val request = store.currencyRequest()
        val grant = requireNotNull(ExchangeAuthorization.grantFor(context, request)) { "请先授权当前汇率接口联网" }
        val result = fetch(request.settings, setOf(code), ExchangeAuthorization.token(context, grant))
        return FirstMarketQuote(request, grant, requireNotNull(result.rates[code]) { "接口缺少 $code 的有效汇率" }, result.evidence)
    }

    suspend fun refresh(store: LedgerStore, context: Context): RateRefresh = refreshLock.withLock {
        val before = store.currencyRequest()
        val automatic = before.rates.keys
        if (automatic.isEmpty()) return@withLock RateRefresh(0, emptyList())
        val grant = requireNotNull(ExchangeAuthorization.grantFor(context, before)) { "请先授权当前汇率接口联网" }
        val quotes = try {
            fetch(before.settings, automatic, ExchangeAuthorization.token(context, grant))
        } catch (error: IOException) {
            rememberStatus(context, before, error.message ?: "请求汇率失败")
            throw error
        } catch (error: IllegalArgumentException) {
            rememberStatus(context, before, error.message ?: "汇率响应无效")
            throw error
        }
        val eligible = ExchangeAuthorization.whileGranted(context, grant) {
            store.applyCurrencyQuotes(before, quotes.rates, quotes.evidence)
        }.orEmpty()
        val report = RateRefresh(eligible.count(quotes.rates::containsKey), (eligible - quotes.rates.keys).sorted(), automatic.size - eligible.size)
        if (eligible.isNotEmpty()) rememberStatus(context, before, report.message)
        report
    }

    private fun rememberStatus(context: Context, request: CurrencyRequest, message: String) {
        context.getSharedPreferences(STATUS, Context.MODE_PRIVATE).edit()
            .putString("source", request.sourceIdentity().binding).putString("base", request.settings.baseCurrency)
            .putString("message", message).putLong("time", System.currentTimeMillis()).apply()
    }

    internal suspend fun fetch(settings: FxSettings, codes: Set<String>, token: String? = null): FetchedMarketQuotes = withContext(Dispatchers.IO) {
        val address = settings.requestAddress(token)
        val response = PublicExchangeNetwork.get(address.toString(), token.takeUnless { "{token}" in settings.apiTemplate })
        val document = try { json.decodeFromString<MarketQuotes>(response) }
        catch (_: SerializationException) { throw IllegalArgumentException("汇率接口响应格式无效") }
        val bases = listOfNotNull(document.base_code, document.base)
        require(bases.isNotEmpty() && bases.all { it == settings.baseCurrency }) { "汇率接口的基准币种与请求不一致" }
        val evidence = MarketQuoteEvidence(document.time_last_update_unix?.let {
            try { Instant.ofEpochSecond(it).atOffset(ZoneOffset.UTC).toString() }
            catch (_: java.time.DateTimeException) { throw IllegalArgumentException("汇率报价时间无效") }
        }, OffsetDateTime.now(ZoneOffset.UTC).toString(), "https://${address.host}${address.port.takeIf { it != -1 }?.let { ":$it" }.orEmpty()}")
        val rates = buildMap {
            for (code in codes) {
                val quote = (document.rates[code] as? JsonPrimitive)?.content?.toBigDecimalOrNull()
                if (quote != null && quote.signum() > 0 && quote.scale() in -34..18 && quote.precision() - minOf(0, quote.scale()) <= 34) {
                    val display = BigDecimal.ONE.divide(quote, 18, RoundingMode.HALF_UP)
                    if (display.signum() > 0 && settings.canonical(display).signum() > 0) put(code, quote)
                }
            }
        }
        FetchedMarketQuotes(rates, evidence)
    }
}

class ExchangeWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        LedgerStore.open(applicationContext).use { store ->
            val request = store.currencyRequest()
            if (ExchangeAuthorization.grantFor(applicationContext, request) != null) ExchangeUpdates.refresh(store, applicationContext)
        }
        Result.success()
    } catch (_: IOException) {
        android.util.Log.w("SubTrace", "汇率任务读取账本或网络请求失败")
        if (runAttemptCount < 3) Result.retry() else Result.failure()
    } catch (_: IllegalArgumentException) {
        android.util.Log.w("SubTrace", "汇率配置或响应无效")
        Result.failure()
    }
}
