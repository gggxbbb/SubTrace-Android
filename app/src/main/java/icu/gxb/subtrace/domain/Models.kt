package icu.gxb.subtrace.domain

import kotlinx.serialization.Serializable

@Serializable
enum class TrackingMode { CYCLE, MANUAL }

@Serializable
enum class CycleUnit { DAY, WEEK, MONTH, YEAR, FIXED_DAYS }

@Serializable
enum class SubscriptionStatus { ACTIVE, CANCELLED, ARCHIVED }

@Serializable
enum class PaymentSource { AUTO, MANUAL, PROMO, BUNDLE }

@Serializable
data class Rate(
    val currency: String,
    val quote: String,
    val automatic: Boolean = false,
    val quotedIn: String = "CNY",
    val switches: List<CurrencySwitch> = emptyList(),
    val foreignUnitsPerBase: Boolean = false,
) {
    init { require(quotedIn == currencyAfter(switches)) { "报价币种与主币种切换记录不一致" } }

    val toBase: String get() {
        val value = positiveExchange(quote)
        val unit = openingUnitsPerCurrency(switches)
        return (if (foreignUnitsPerBase) unit.divide(value, 18, java.math.RoundingMode.HALF_UP)
            else unit.multiply(value).bounded()).plain()
    }
}

@Serializable
data class Subscription(
    val id: String,
    val name: String,
    val category: String = "",
    val startDay: Long,
    val mode: TrackingMode = TrackingMode.CYCLE,
    val cycleUnit: CycleUnit = CycleUnit.MONTH,
    val cycleCount: Int = 1,
    val anchorDay: Long = startDay,
    val standardPrice: Money? = null,
    val autoRenew: Boolean = true,
    val status: SubscriptionStatus = SubscriptionStatus.ACTIVE,
    val remindDays: List<Int> = listOf(7, 3, 0),
    val linkedPackage: String? = null,
    val inactiveSinceDay: Long? = null,
)

@Serializable
data class Payment(
    val id: String,
    val subscriptionId: String,
    val paidDay: Long,
    val startDay: Long,
    val endDay: Long,
    val amount: Money? = null,
    val refund: Money? = null,
    val source: PaymentSource = PaymentSource.MANUAL,
    val bundleId: String? = null,
    val note: String = "",
    val bundleWeight: Money? = null,
    val bundleFixed: Money? = null,
) {
    val refundedBase: String get() = refund?.base ?: "0"
}

@Serializable
data class Bundle(
    val id: String,
    val name: String,
    val total: Money,
    val paidDay: Long,
    val startDay: Long,
    val endDay: Long,
    val archived: Boolean = false,
)

@Serializable
data class BundleReceipt(
    val bundle: Bundle,
    val members: Map<String, BundleMemberFact>,
) {
    val memberIds: Set<String> get() = members.keys
}

@Serializable
data class BundleMemberFact(
    val subscriptionId: String,
    val startDay: Long,
    val endDay: Long,
    val weight: Money?,
    val fixed: Money?,
    val refund: Money?,
    val note: String = "",
) {
    val refundedBase: String get() = refund?.base ?: "0"
}

@Serializable
data class LedgerState(
    val subscriptions: Map<String, Subscription> = emptyMap(),
    val payments: Map<String, Payment> = emptyMap(),
    val bundles: Map<String, Bundle> = emptyMap(),
    val rates: Map<String, Rate> = emptyMap(),
    val fx: FxSettings = FxSettings(),
    val bundleReceipts: Map<String, BundleReceipt> = emptyMap(),
)
