@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package icu.gxb.subtrace.domain

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable

@Serializable
enum class TrackingMode { CYCLE, MANUAL, DATE_ONLY }

@Serializable
enum class CycleUnit { DAY, WEEK, MONTH, YEAR, FIXED_DAYS }

@Serializable
enum class SubscriptionStatus { ACTIVE, CANCELLED, ARCHIVED }

@Serializable
enum class PaymentSource { AUTO, MANUAL, PROMO, BUNDLE }

@Serializable
enum class AllocationRule { COMPLETE_PRICES, EQUAL, KNOWN_PRICES }

@Serializable
data class Rate(
    val currency: String,
    val quote: String,
    val automatic: Boolean = false,
    val quotedIn: String = "CNY",
    val switches: List<CurrencySwitch> = emptyList(),
    val foreignUnitsPerBase: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val marketEvidence: MarketQuoteEvidence? = null,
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
data class MarketQuoteEvidence(val quotedAt: String?, val fetchedAt: String, val source: String) {
    init {
        quotedAt?.let(java.time.OffsetDateTime::parse)
        java.time.OffsetDateTime.parse(fetchedAt)
        require(source.isNotBlank()) { "汇率报价来源不能为空" }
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
    val standardPrice: Money? = null,
    val status: SubscriptionStatus = SubscriptionStatus.ACTIVE,
    val remindDays: List<Int> = listOf(7, 3, 0),
    val linkedPackage: String? = null,
    val icon: SubscriptionIcon? = null,
    val expiryDay: Long? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val estimateFirstRenewal: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val reportIncluded: Boolean? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val categoryId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val templateId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val fieldValues: Map<String, Map<String, String>> = emptyMap(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val merchant: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val account: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val url: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val note: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val aliases: List<String> = emptyList(),
)

@Serializable
data class SubscriptionCategory(val id: String, val name: String) {
    val displayName: String get() = if (name == "未分类") "未分类（自定义分类）" else name
}

@Serializable
data class ServiceTerm(val unit: CycleUnit, val count: Int = 1)

@Serializable
enum class UpgradeCompensationMethod { MONEY, DAYS, NONE, UNKNOWN }

@Serializable
data class PlanUpgrade(
    val sourcePaymentId: String?,
    val previousPlan: String,
    val merchantCredit: Money? = null,
    val compensationMethod: UpgradeCompensationMethod = if (merchantCredit == null) UpgradeCompensationMethod.UNKNOWN else UpgradeCompensationMethod.MONEY,
    val compensatedDays: Int? = null,
    val referencePrice: Money? = null,
    val resetRenewalAnchor: Boolean = false,
    val additionalSources: List<String> = emptyList(),
    val sourceTransfers: Map<String, Money> = emptyMap(),
)

@Serializable
data class Payment(
    val id: String,
    val subscriptionId: String,
    val paidDay: Long?,
    val startDay: Long,
    val endDay: Long?,
    val amount: Money? = null,
    val refund: Money? = null,
    val source: PaymentSource = PaymentSource.MANUAL,
    val bundleId: String? = null,
    val note: String = "",
    val bundleWeight: Money? = null,
    val bundleFixed: Money? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val confirmedRefundExcess: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val planName: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val upgrade: PlanUpgrade? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val onlyExpiry: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val term: ServiceTerm? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val lifetime: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val refundDay: Long? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val cashIssue: CashIssue? = null,
) {
    init {
        require(cashIssue == null || paidDay != null && amount == null && !onlyExpiry) { "待确认的付款须对应已发生的现金变动" }
        require(cashIssue !is CashIssue.Pending || cashIssue.reminderDay == null || cashIssue.reminderDay >= requireNotNull(paidDay)) { "金额补录提醒日期无效" }
    }
    val refundedBase: String get() = refund?.base ?: "0"
}

@Serializable
data class Bundle(
    val id: String,
    val name: String,
    val total: Money,
    val paidDay: Long,
    val startDay: Long,
    val endDay: Long?,
    val archived: Boolean = false,
    val allocationRule: AllocationRule = AllocationRule.COMPLETE_PRICES,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val relationshipId: String? = null,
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
    val endDay: Long?,
    val weight: Money?,
    val fixed: Money?,
    val refund: Money?,
    val note: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val confirmedRefundExcess: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val lifetime: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val refundDay: Long? = null,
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
    val categories: Map<String, SubscriptionCategory> = emptyMap(),
    val fieldTemplates: Map<String, FieldTemplate> = emptyMap(),
    val backupPolicy: BackupPolicy = BackupPolicy(),
    val reminderPolicy: ReminderPolicy = ReminderPolicy(),
    val businessSettings: BusinessSettings = BusinessSettings(),
    val presentation: PresentationPreferences = PresentationPreferences(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val serviceTemplates: Map<String, ServiceTemplate> = emptyMap(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val budgets: Map<String, Budget> = emptyMap(),
)
