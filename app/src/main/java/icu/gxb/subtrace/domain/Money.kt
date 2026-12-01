@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package icu.gxb.subtrace.domain

import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** 入账依据确定后，可随时计算这笔款项在历史主币种和账本单位下的金额。 */
@Serializable
data class Money(
    val amount: String,
    val currency: String,
    val terms: BookingTerms = BookingTerms("CNY"),
    @Transient private val allocatedBase: String? = null,
) {
    init {
        require(terms.quote == null || terms.quote.currency == currency) { "报价币种与付款币种不一致" }
        require(terms.settled != null || currency == terms.currency || terms.quote != null) { "外币付款缺少入账依据" }
    }
    val entryCurrency: String get() = terms.currency
    val entryBase: String get() = when {
        terms.settled != null -> terms.settled
        terms.quote == null -> amount
        else -> amount.toBigDecimal().multiply(terms.quote.toBase.toBigDecimal())
            .divide(openingUnitsPerCurrency(terms.switches), 18, RoundingMode.HALF_UP)
            .setScale(terms.fractionDigits, RoundingMode.HALF_UP).plain()
    }
    val base: String get() = allocatedBase ?: entryBase.toBigDecimal().multiply(openingUnitsPerCurrency(terms.switches)).bounded().plain()
}

@Serializable
data class BookingTerms(
    val currency: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val switches: List<CurrencySwitch> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val quote: Rate? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val fractionDigits: Int = 2,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val settled: String? = null,
) {
    init {
        require(currency == currencyAfter(switches)) { "入账币种与主币种切换记录不一致" }
        openingUnitsPerCurrency(switches)
        require(fractionDigits in 0..18 && (quote == null || settled == null)) { "入账汇率与折算金额不一致" }
    }
}

fun Money.allocatedPortion(originalAmount: BigDecimal, canonicalAmount: BigDecimal): Money {
    val portion = when {
        entryCurrency == currency -> originalAmount
        base.toBigDecimal().signum() == 0 -> BigDecimal.ZERO
        else -> canonicalAmount.multiply(entryBase.toBigDecimal()).divide(base.toBigDecimal(), 18, RoundingMode.HALF_UP)
    }
    return Money(originalAmount.plain(), currency, BookingTerms(entryCurrency, terms.switches, settled = portion.plain()), canonicalAmount.plain())
}
