package icu.gxb.subtrace.domain

import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import java.util.Currency
import java.util.Locale

const val DEFAULT_EXCHANGE_SOURCE = "https://open.er-api.com/v6/latest/{base}"

@Serializable
data class CurrencySwitch(val currency: String, val oldUnitsPerNew: String)

internal fun currencyAfter(switches: List<CurrencySwitch>): String = switches.lastOrNull()?.currency ?: "CNY"

internal fun openingUnitsPerCurrency(switches: List<CurrencySwitch>): BigDecimal {
    var previous = "CNY"
    return switches.fold(BigDecimal.ONE) { unit, step ->
        require(step.currency == currencyCode(step.currency) && step.currency != previous) { "主币种切换记录无效" }
        previous = step.currency
        val converted = unit.multiply(positiveExchange(step.oldUnitsPerNew)).bounded()
        positiveExchange(converted.plain())
    }
}

@Serializable
data class FxSettings(
    val apiTemplate: String = DEFAULT_EXCHANGE_SOURCE,
    val switches: List<CurrencySwitch> = emptyList(),
) {
    val baseCurrency: String get() = currencyAfter(switches)
    val anchorPerUnit: String get() = openingUnitsPerCurrency(switches).plain()

    fun rate(code: String, quote: BigDecimal, automatic: Boolean, inverse: Boolean = false, evidence: MarketQuoteEvidence? = null): Rate =
        Rate(code, quote.plain(), automatic, baseCurrency, switches.toList(), inverse, evidence)

    fun display(canonical: BigDecimal): BigDecimal =
        canonical.divide(openingUnitsPerCurrency(switches), 18, RoundingMode.HALF_UP).stripTrailingZeros()

    fun canonical(input: BigDecimal): BigDecimal =
        input.multiply(openingUnitsPerCurrency(switches)).bounded()

    fun inputBase(money: Money): String = display(money.base.toBigDecimal()).plain()

    fun validate() {
        openingUnitsPerCurrency(switches)
        sourceAddress()
    }

    private fun sourceAddress(): URI {
        require("{base}" in apiTemplate) { "汇率接口地址须含有 {base}" }
        val address = try { URI(apiTemplate.replace("{base}", "USD").replace("{token}", "placeholder")) }
        catch (_: URISyntaxException) { throw IllegalArgumentException("汇率接口地址格式无效") }
        require(address.scheme.equals("https", ignoreCase = true) && !address.host.isNullOrBlank()) { "请填写完整的 HTTPS 汇率接口地址" }
        return address
    }

    internal fun validateNetworkSource() {
        openingUnitsPerCurrency(switches)
        val address = sourceAddress()
        require(address.rawUserInfo == null && address.rawFragment == null) { "汇率地址不能包含身份凭据或片段" }
        val changed = URI(apiTemplate.replace("{base}", "CNY").replace("{token}", "another-placeholder"))
        require(address.scheme == changed.scheme && address.rawAuthority == changed.rawAuthority) { "币种变量只能出现在汇率地址的路径或查询参数中" }
        require(!containsSuspectedCredential(apiTemplate) && !containsSuspectedCredential(address.path.orEmpty()) &&
            !containsSuspectedCredential("https://${address.host}?${address.query.orEmpty()}")) { "请将汇率服务凭据填写在本机联网授权中" }
    }

    internal fun networkHost(): String = sourceAddress().host

    internal fun requestAddress(token: String?): URI {
        validateNetworkSource()
        require("{token}" !in apiTemplate || !token.isNullOrEmpty()) { "请为汇率接口设置本机令牌" }
        val encoded = token?.let { URLEncoder.encode(it, Charsets.UTF_8.name()) }.orEmpty()
        return URI.create(apiTemplate.replace("{base}", baseCurrency).replace("{token}", encoded))
    }
}

/** 报表沿用一个固定账本单位，切换主币种只更新显示和新录入所用的换算比例。 */
fun LedgerState.switchBase(newCode: String, oldUnitsPerNew: String): LedgerState {
    val currency = currencyCode(newCode)
    require(currency != fx.baseCurrency) { "请选择其他主币种" }
    val factor = positiveExchange(oldUnitsPerNew)
    val next = fx.copy(switches = fx.switches + CurrencySwitch(currency, factor.plain()))
    next.validate()
    val oldBase = fx.rate(fx.baseCurrency, BigDecimal.ONE, automatic = false)
    return copy(fx = next, rates = rates - currency + (oldBase.currency to oldBase))
}

fun LedgerState.money(amount: String, currency: String, manualBase: String?, previous: Money? = null): Money {
    val original = enteredDecimal(amount, "金额")
    val code = originalCurrencyCode(currency.ifBlank { fx.baseCurrency })
    val manual = manualBase?.trim()?.takeIf(String::isNotEmpty)?.let { text ->
        enteredDecimal(text, "折算金额")
    }
    if (previous != null && previous.currency == code && previous.amount.toBigDecimal().compareTo(original) == 0 &&
        (manual == null || manual.compareTo(fx.display(previous.base.toBigDecimal())) == 0)) return previous
    requireCurrencyPrecision(original, code)
    if (code != fx.baseCurrency && manual != null) requireCurrencyPrecision(manual, fx.baseCurrency)
    val atEntry = fx.switches.toList()
    val terms = when {
        code == fx.baseCurrency -> BookingTerms(fx.baseCurrency, atEntry)
        manual != null -> BookingTerms(fx.baseCurrency, atEntry, settled = manual.plain())
        else -> BookingTerms(fx.baseCurrency, atEntry,
            quote = rates[code] ?: throw IllegalArgumentException("请填写 $code 汇率或折算金额"),
            fractionDigits = currencyFractionDigits(fx.baseCurrency))
    }
    return Money(original.plain(), code, terms)
}

internal fun enteredDecimal(input: String, label: String): BigDecimal {
    val text = input.trim()
    require(!text.contains('e', ignoreCase = true)) { "${label}请使用普通十进制数字" }
    val value = text.toBigDecimalOrNull()
    require(value != null && value.signum() >= 0) { "${label}须为非负数字" }
    val normalized = value.stripTrailingZeros()
    require(normalized.precision() - minOf(0, normalized.scale()) <= 34) { "${label}超出支持的精度" }
    return normalized
}

internal fun requireCurrencyPrecision(value: BigDecimal, currency: String) {
    val digits = currencyFractionDigits(currency)
    require(value.stripTrailingZeros().scale() <= digits) { "$currency 金额最多保留 ${digits} 位小数" }
}

internal fun positiveExchange(text: String): BigDecimal {
    val decimal = text.trim().toBigDecimalOrNull()
    require(decimal != null && decimal.signum() > 0 && decimal.scale() in -34..18 &&
        decimal.precision() - minOf(0, decimal.scale()) <= 34) {
        "汇率须为正数，最多保留 18 位小数"
    }
    return decimal
}

internal fun currencyCode(input: String): String {
    val code = input.trim().uppercase(Locale.ROOT)
    require(runCatching { Currency.getInstance(code) }.isSuccess) { "请输入有效的三位币种代码" }
    return code
}

internal fun originalCurrencyCode(input: String): String {
    val code = input.trim().uppercase(Locale.ROOT)
    require(code.length == 3 && code.all { it in 'A'..'Z' }) { "原币代码须为三个英文字母" }
    return code
}

internal fun BigDecimal.plain(): String = stripTrailingZeros().toPlainString()

internal fun BigDecimal.bounded(): BigDecimal =
    if (scale() > 18) setScale(18, RoundingMode.HALF_UP).stripTrailingZeros() else stripTrailingZeros()
