package icu.gxb.subtrace.data.eventlog

import java.math.BigDecimal
import java.math.RoundingMode

internal enum class UnknownReason { USER, PENDING, EXCHANGE, ALLOCATION, COMPENSATION }

internal data class UnknownValue(val fact: LedgerId, val reason: UnknownReason)

internal data class LedgerValue(val known: BigDecimal, val unknown: Set<UnknownValue> = emptySet()) {
    val complete: Boolean get() = unknown.isEmpty()

    operator fun plus(other: LedgerValue) = LedgerValue(known + other.known, unknown + other.unknown)
    operator fun minus(other: LedgerValue) = LedgerValue(known - other.known, unknown + other.unknown)

    fun proportion(numerator: Long, denominator: Long): LedgerValue {
        require(denominator > 0 && numerator in 0..denominator)
        if (numerator == 0L) return ZERO
        if (numerator == denominator) return this
        return LedgerValue(known.multiply(BigDecimal.valueOf(numerator)).divide(BigDecimal.valueOf(denominator), 18, RoundingMode.HALF_UP), unknown)
    }

    fun withUnknown(fact: LedgerId, reason: UnknownReason) = copy(unknown = unknown + UnknownValue(fact, reason))

    companion object {
        val ZERO = LedgerValue(BigDecimal.ZERO)
        fun unknown(fact: LedgerId, reason: UnknownReason) = LedgerValue(BigDecimal.ZERO, setOf(UnknownValue(fact, reason)))
    }
}

internal fun Iterable<LedgerValue>.totalValue(): LedgerValue = fold(LedgerValue.ZERO, LedgerValue::plus)

/** 对实际原币本金累计折算，最后一份消耗包含尾差。 */
internal fun principalPortion(basis: LedgerValue, original: BigDecimal, before: BigDecimal, after: BigDecimal): LedgerValue {
    require(original.signum() >= 0 && before.signum() >= 0 && before <= after && after <= original) { "累计本金超出原金额" }
    if (original.signum() == 0 || before.compareTo(after) == 0) return LedgerValue.ZERO
    fun cumulative(value: BigDecimal) = when {
        value.signum() == 0 -> BigDecimal.ZERO
        value.compareTo(original) == 0 -> basis.known
        else -> basis.known.multiply(value).divide(original, 18, RoundingMode.HALF_UP)
    }
    return LedgerValue(cumulative(after) - cumulative(before), basis.unknown)
}

internal data class CurrencyPosition(val code: CurrencyCode, val unitsPerDisplay: BigDecimal)

/** 入账依据和显示币种分离，历史资金始终以固定单位计算。 */
internal class LedgerExchange(base: CurrencyCode, facts: List<EffectiveFact>) {
    val initial = CurrencyPosition(base, BigDecimal.ONE)
    private val positions = linkedMapOf<LedgerId, CurrencyPosition>()
    private val quotes = linkedMapOf<LedgerId, LedgerEventPayload.FxQuote>()
    val display: CurrencyPosition

    init {
        var current = initial
        for (fact in facts) {
            when (val event = fact.payload) {
                is LedgerEventPayload.FxQuote -> {
                    val position = positionAt(event.currencyVersion)
                    require(position.code == event.to) { "报价币种与确认的版本不一致" }
                    quotes[fact.id] = event
                }
                is LedgerEventPayload.FxSwitch -> {
                    require(event.from == current.code) { "主币种切换的来源不一致" }
                    current = CurrencyPosition(event.to, (current.unitsPerDisplay * event.oldUnitsPerNew.number).setScale(18, RoundingMode.HALF_UP).stripTrailingZeros())
                    require(current.unitsPerDisplay.signum() > 0) { "主币种切换比例超出支持精度" }
                    positions[fact.id] = current
                }
                else -> Unit
            }
        }
        display = current
    }

    private fun positionAt(version: LedgerId?): CurrencyPosition = version?.let {
        requireNotNull(positions[it]) { "找不到对应的币种版本" }
    } ?: initial

    fun value(fact: LedgerId, amount: RecordedAmount, evidence: BookingEvidence? = null): LedgerValue = when (amount) {
        RecordedAmount.UserUnknown -> LedgerValue.unknown(fact, UnknownReason.USER)
        RecordedAmount.Pending -> LedgerValue.unknown(fact, UnknownReason.PENDING)
        is RecordedAmount.Known -> {
            if (evidence == null) {
                if (amount.currency == initial.code || amount.value.number.signum() == 0) LedgerValue(amount.value.number)
                else LedgerValue.unknown(fact, UnknownReason.EXCHANGE)
            } else {
                val position = positionAt(evidence.currencyVersion)
                require(position.code == evidence.currency) { "入账币种与确认的版本不一致" }
                val settled = when {
                    evidence.settled != null -> {
                        require(amount.currency != evidence.currency || amount.value.number.compareTo(evidence.settled.number) == 0) { "同币种实际结算金额不一致" }
                        evidence.settled.number
                    }
                    evidence.quote != null -> {
                        val quote = requireNotNull(quotes[evidence.quote]) { "找不到确认的汇率报价" }
                        require(quote.from == amount.currency) { "入账汇率币种不一致" }
                        val quoted = if (quote.foreignUnitsPerBase) amount.value.number.divide(quote.rate.number, 18, RoundingMode.HALF_UP)
                            else amount.value.number.multiply(quote.rate.number)
                        val canonical = quoted.multiply(positionAt(quote.currencyVersion).unitsPerDisplay)
                        canonical.divide(position.unitsPerDisplay, evidence.fractionDigits, RoundingMode.HALF_UP)
                    }
                    amount.currency == evidence.currency -> amount.value.number
                    amount.value.number.signum() == 0 -> BigDecimal.ZERO
                    else -> null
                }
                if (settled == null) LedgerValue.unknown(fact, UnknownReason.EXCHANGE)
                else LedgerValue(settled.multiply(position.unitsPerDisplay).setScale(18, RoundingMode.HALF_UP).stripTrailingZeros())
            }
        }
    }

    fun displayValue(value: LedgerValue): LedgerValue = value.copy(known = value.known.divide(display.unitsPerDisplay, 18, RoundingMode.HALF_UP).stripTrailingZeros())
}
