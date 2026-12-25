@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package icu.gxb.subtrace.data.eventlog

import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlinx.serialization.SerialName
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@JvmInline
@Serializable
internal value class LedgerId(val value: String) {
    init { requireJournalId(value) }
}

@JvmInline
@Serializable
internal value class BusinessDate(val value: String) {
    init {
        val date = LocalDate.parse(value)
        require(date.year in 1..9999 && date.toString() == value) { "业务日期格式无效" }
    }

    val day: LocalDate get() = LocalDate.parse(value)
}

@JvmInline
@Serializable
internal value class DecimalValue(val value: String) {
    init {
        require(decimalPattern.matches(value)) { "金额或汇率须为十进制字符串" }
        val number = value.toBigDecimal()
        require(number.precision() <= 34 && number.scale() in 0..18) { "金额或汇率超出支持的精度" }
    }

    val number: BigDecimal get() = value.toBigDecimal()
}

private val decimalPattern = Regex("-?(0|[1-9][0-9]{0,33})(\\.[0-9]{1,18})?")

@JvmInline
@Serializable
internal value class CurrencyCode(val value: String) {
    init { require(value.matches(Regex("[A-Z]{3}"))) { "币种代码无效" } }
}

@Serializable
@JsonClassDiscriminator("kind")
internal sealed interface RecordedAmount {
    @Serializable @SerialName("known")
    data class Known(val value: DecimalValue, val currency: CurrencyCode) : RecordedAmount {
        init { require(value.number.signum() >= 0) { "金额必须为非负数" } }
    }

    @Serializable @SerialName("unknown_user")
    data object UserUnknown : RecordedAmount

    @Serializable @SerialName("unknown_pending")
    data object Pending : RecordedAmount

}

@Serializable
internal data class BookingEvidence(
    val currency: CurrencyCode,
    val fractionDigits: Int,
    val settled: DecimalValue? = null,
    val quote: LedgerId? = null,
    val currencyVersion: LedgerId? = null,
) {
    init {
        require(fractionDigits in 0..18) { "入账精度无效" }
        require(settled == null || quote == null) { "实际结算与报价不能同时指定" }
        require(settled?.number?.signum() != -1) { "实际结算金额必须为非负数" }
    }
}

@Serializable
internal enum class PeriodUnit {
    @SerialName("day") DAY,
    @SerialName("week") WEEK,
    @SerialName("month") MONTH,
    @SerialName("year") YEAR,
    @SerialName("fixed_days") FIXED_DAYS,
}

@Serializable
internal data class BillingPeriod(val unit: PeriodUnit, val count: Int) {
    init { require(count > 0) { "计费周期必须大于零" } }
}

@Serializable
internal data class CycleAnchor(val origin: BusinessDate, val day: Int, val month: Int? = null, val monthEnd: Boolean = false) {
    init {
        require(day in 1..31 && (month == null || month in 1..12)) { "周期锚点无效" }
    }
}

@Serializable
internal enum class CashSource {
    @SerialName("manual") MANUAL,
    @SerialName("auto") AUTOMATIC,
    @SerialName("promo") PROMOTION,
    @SerialName("bundle") BUNDLE,
    @SerialName("predeposit") PREDEPOSIT,
}

@Serializable
internal enum class RefundPurpose {
    @SerialName("price_reduction") PRICE_REDUCTION,
    @SerialName("early_end") EARLY_END,
    @SerialName("past_service") PAST_SERVICE,
    @SerialName("merchant_balance") MERCHANT_BALANCE,
    @SerialName("merchant_withdrawal") MERCHANT_WITHDRAWAL,
}

@Serializable
internal enum class EntitlementKind {
    @SerialName("finite") FINITE,
    @SerialName("lifetime") LIFETIME,
}

@Serializable
internal enum class CoverageKind {
    @SerialName("primary") PRIMARY,
    @SerialName("addon") ADDON,
    @SerialName("parallel") PARALLEL,
}

@Serializable
internal enum class PauseMode {
    @SerialName("extend") EXTEND,
    @SerialName("freeze") FREEZE,
}

@Serializable
@JsonClassDiscriminator("kind")
internal sealed interface UpgradeCompensation {
    @Serializable @SerialName("money")
    data class MoneyCredit(val amount: RecordedAmount, val booking: BookingEvidence? = null) : UpgradeCompensation

    @Serializable @SerialName("days")
    data class DaysCredit(val days: Int, val confirmedValue: RecordedAmount? = null, val booking: BookingEvidence? = null,
        val referencePrice: RecordedAmount.Known? = null, val referenceBooking: BookingEvidence? = null,
        val resetRenewalAnchor: Boolean = false) : UpgradeCompensation {
        init { require(days > 0) { "折算时长必须大于零" } }
    }

    @Serializable @SerialName("none")
    data object None : UpgradeCompensation

}

@Serializable
internal data class UpgradeSourceTransfer(val source: LedgerId, val amount: RecordedAmount.Known, val booking: BookingEvidence? = null)

@Serializable
@JsonClassDiscriminator("kind")
internal sealed interface AllocationAmount {
    @Serializable @SerialName("full")
    data object Full : AllocationAmount

    @Serializable @SerialName("fixed")
    data class Fixed(val amount: RecordedAmount, val booking: BookingEvidence? = null) : AllocationAmount
}

@Serializable
internal enum class AllocationTargetKind {
    @SerialName("entitlement") ENTITLEMENT,
    @SerialName("lifetime") LIFETIME,
    @SerialName("loss") LOSS,
    @SerialName("refund_adjustment") REFUND_ADJUSTMENT,
    @SerialName("unallocated") UNALLOCATED,
    @SerialName("merchant_balance") MERCHANT_BALANCE,
    @SerialName("exchange_adjustment") EXCHANGE_ADJUSTMENT,
}

@Serializable
internal data class AllocationDestination(val kind: AllocationTargetKind, val reference: LedgerId? = null)

internal interface ServiceRecord {
    val note: String
}

@Serializable
internal sealed interface LedgerEventPayload {
    @Serializable @SerialName("ledger.init")
    data class LedgerInit(val base: CurrencyCode, val timezone: String) : LedgerEventPayload {
        init { ZoneId.of(timezone) }
    }

    @Serializable @SerialName("cash.pay")
    data class CashPay(
        val subscription: LedgerId? = null,
        val bundle: LedgerId? = null,
        val on: BusinessDate,
        val amount: RecordedAmount,
        val booking: BookingEvidence? = null,
        val source: CashSource,
        val note: String = "",
        val pendingReminder: BusinessDate? = null,
    ) : LedgerEventPayload {
        init {
            require((subscription == null) != (bundle == null)) { "付款必须对应订阅或联合购买" }
            require(pendingReminder == null || amount == RecordedAmount.Pending && pendingReminder.day >= on.day) { "金额补录提醒日期无效" }
        }
    }

    @Serializable @SerialName("cash.refund")
    data class CashRefund(
        val payment: LedgerId,
        val on: BusinessDate,
        val amount: RecordedAmount,
        val booking: BookingEvidence? = null,
        val principalReduction: DecimalValue? = null,
        val purpose: RefundPurpose,
        val entitlement: LedgerId? = null,
        val confirmedExchangeDifference: DecimalValue? = null,
    ) : LedgerEventPayload {
        init {
            require(principalReduction?.number?.signum() != -1) { "退款本金无效" }
            require(purpose != RefundPurpose.MERCHANT_WITHDRAWAL) { "商户余额提取须使用独立事件" }
        }
    }

    @Serializable @SerialName("plan.define")
    data class PlanDefine(val subscription: LedgerId, val plan: LedgerId, val name: String, val implicit: Boolean = false) : LedgerEventPayload {
        init { require(name.isNotBlank()) { "套餐名称不能为空" } }
    }

    @Serializable @SerialName("plan.rename")
    data class PlanRename(val plan: LedgerId, val expected: LedgerId, val name: String) : LedgerEventPayload {
        init { require(name.isNotBlank()) { "套餐名称不能为空" } }
    }

    @Serializable @SerialName("plan.price")
    data class PlanPrice(val plan: LedgerId, val from: BusinessDate, val amount: RecordedAmount,
        val term: BillingPeriod, val booking: BookingEvidence? = null) : LedgerEventPayload

    @Serializable @SerialName("plan.schedule")
    data class PlanSchedule(val subscription: LedgerId, val plan: LedgerId, val from: BusinessDate,
        val term: BillingPeriod, val anchor: CycleAnchor, val estimated: Boolean = false) : LedgerEventPayload

    @Serializable @SerialName("entitlement.hold")
    data class EntitlementHold(val subscription: LedgerId, val plan: LedgerId, val registeredOn: BusinessDate,
        val start: BusinessDate? = null, val end: BusinessDate, val amount: RecordedAmount = RecordedAmount.UserUnknown,
        val coverage: CoverageKind = CoverageKind.PRIMARY,
        @EncodeDefault(EncodeDefault.Mode.NEVER) override val note: String = "") : LedgerEventPayload, ServiceRecord {
        init { require(start == null || start.day < end.day) { "已有权益服务区间无效" } }
    }

    @Serializable @SerialName("entitlement.grant")
    data class EntitlementGrant(
        val subscription: LedgerId,
        val plan: LedgerId,
        val kind: EntitlementKind,
        val start: BusinessDate,
        val end: BusinessDate? = null,
        val term: BillingPeriod? = null,
        val anchor: CycleAnchor? = null,
        val coverage: CoverageKind = CoverageKind.PRIMARY,
        val adjustmentReason: String? = null,
        val declaredAmount: RecordedAmount? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER) override val note: String = "",
    ) : LedgerEventPayload, ServiceRecord {
        init {
            if (kind == EntitlementKind.FINITE) require(end != null && end.day > start.day) { "固定权益服务区间无效" }
            else require(term == null && anchor == null && (end == null || end.day >= start.day)) { "终身权益期限无效" }
        }
    }

    @Serializable @SerialName("entitlement.trial")
    data class EntitlementTrial(val subscription: LedgerId, val plan: LedgerId, val start: BusinessDate, val end: BusinessDate,
        val convertsTo: LedgerId? = null, val firstChargeDate: BusinessDate? = null, val firstCharge: RecordedAmount? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER) override val note: String = "") : LedgerEventPayload, ServiceRecord {
        init { require(start.day < end.day && (firstChargeDate == null || firstChargeDate.day >= start.day)) { "试用日期无效" } }
    }

    @Serializable @SerialName("entitlement.end")
    data class EntitlementEnd(val entitlement: LedgerId, val expected: LedgerId, val on: BusinessDate) : LedgerEventPayload

    @Serializable @SerialName("entitlement.change")
    data class EntitlementChange(val sources: List<LedgerId>, val target: LedgerId, val on: BusinessDate,
        val compensation: UpgradeCompensation, val sourceTransfers: List<UpgradeSourceTransfer> = emptyList()) : LedgerEventPayload {
        init {
            require(sources.isNotEmpty() && sources.distinct().size == sources.size && target !in sources) { "套餐变更的权益来源无效" }
            require(sourceTransfers.isEmpty() || sourceTransfers.map { it.source }.let { ids -> ids.size == sources.size && ids.toSet() == sources.toSet() }) { "请确认每项旧权益的转入金额" }
        }
    }

    @Serializable @SerialName("entitlement.pause")
    data class EntitlementPause(val entitlement: LedgerId, val start: BusinessDate, val end: BusinessDate, val mode: PauseMode) : LedgerEventPayload {
        init { require(start.day < end.day) { "暂停日期无效" } }
    }

    @Serializable @SerialName("entitlement.resume")
    data class EntitlementResume(val pause: LedgerId, val expected: LedgerId, val on: BusinessDate) : LedgerEventPayload

    @Serializable @SerialName("entitlement.grace")
    data class EntitlementGrace(val subscription: LedgerId, val plan: LedgerId, val start: BusinessDate, val end: BusinessDate,
        val amount: RecordedAmount, @EncodeDefault(EncodeDefault.Mode.NEVER) override val note: String = "") : LedgerEventPayload, ServiceRecord {
        init { require(start.day < end.day) { "宽限期日期无效" } }
    }

    @Serializable @SerialName("renewal.cancel")
    data class RenewalCancel(val subscription: LedgerId, val effective: BusinessDate) : LedgerEventPayload

    @Serializable @SerialName("renewal.resume")
    data class RenewalResume(val subscription: LedgerId, val effective: BusinessDate) : LedgerEventPayload

    @Serializable @SerialName("allocation.assign")
    data class AllocationAssign(val cash: LedgerId, val destination: AllocationDestination, val amount: AllocationAmount) : LedgerEventPayload

    @Serializable @SerialName("allocation.transfer")
    data class AllocationTransfer(val entitlement: LedgerId, val destination: AllocationDestination, val on: BusinessDate,
        val amount: RecordedAmount, val booking: BookingEvidence? = null) : LedgerEventPayload

    @Serializable @SerialName("allocation.adjust")
    data class AllocationAdjust(val allocation: LedgerId, val expected: LedgerId, val on: BusinessDate,
        val destination: AllocationDestination, val amount: AllocationAmount) : LedgerEventPayload

    @Serializable @SerialName("fx.quote")
    data class FxQuote(val from: CurrencyCode, val to: CurrencyCode, val rate: DecimalValue, val quotedAt: String?,
        val fetchedAt: String, val source: String, val currencyVersion: LedgerId? = null,
        val foreignUnitsPerBase: Boolean = false) : LedgerEventPayload {
        init {
            require(rate.number.signum() > 0 && (from != to || rate.number.compareTo(BigDecimal.ONE) == 0)) { "汇率报价无效" }
            quotedAt?.let(OffsetDateTime::parse)
            OffsetDateTime.parse(fetchedAt)
        }
    }

    @Serializable @SerialName("fx.switch")
    data class FxSwitch(val from: CurrencyCode, val to: CurrencyCode, val oldUnitsPerNew: DecimalValue) : LedgerEventPayload {
        init { require(from != to && oldUnitsPerNew.number.signum() > 0) { "主币种切换依据无效" } }
    }

}

internal class UnsupportedLedgerEvent(type: String, version: Int) : IllegalArgumentException("不支持的事件格式：$type v$version")

internal object LedgerEventCodec {
    private val supportedTypes = LedgerEventPayload.serializer().descriptor.getElementDescriptor(1).elementNames.toSet()

    fun encode(id: LedgerId, payload: LedgerEventPayload): FactEvent {
        val body = journalJson.encodeToJsonElement(LedgerEventPayload.serializer(), payload).jsonObject
        val type = body.getValue("type").jsonPrimitive.content
        return FactEvent(id.value, type, 1, JsonObject(body - "type"))
    }

    fun decode(event: FactEvent): LedgerEventPayload {
        event.validateEnvelope()
        if (event.v != 1 || event.type !in supportedTypes) throw UnsupportedLedgerEvent(event.type, event.v)
        require("type" !in event.data) { "事件载荷不能重复声明类型" }
        return journalJson.decodeFromJsonElement(LedgerEventPayload.serializer(), JsonObject(event.data + ("type" to JsonPrimitive(event.type))))
    }
}
