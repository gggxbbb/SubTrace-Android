@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.FieldTemplate
import icu.gxb.subtrace.domain.Budget
import icu.gxb.subtrace.domain.ServiceTemplate
import icu.gxb.subtrace.domain.IconBrand
import icu.gxb.subtrace.domain.IconSymbol
import icu.gxb.subtrace.domain.IconTone
import icu.gxb.subtrace.domain.TrackingMode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonObject

@Serializable
internal data class SubscriptionProfile(
    val name: String,
    val registeredOn: BusinessDate,
    val category: LedgerId? = null,
    val trackingMode: TrackingMode = TrackingMode.CYCLE,
    val merchant: String? = null,
    val account: String? = null,
    val url: String? = null,
    val note: String = "",
    val linkedPackage: String? = null,
    val remindDays: List<Int> = listOf(7, 3, 0),
    val reportIncluded: Boolean? = null,
) {
    init {
        require(name.isNotBlank()) { "订阅名称不能为空" }
        require(remindDays.all { it >= 0 } && remindDays.distinct().size == remindDays.size) { "提醒天数必须是不同的非负整数" }
    }
}

@Serializable @SerialName("subscription.create")
internal data class SubscriptionCreate(val subscription: LedgerId, val profile: SubscriptionProfile) : LedgerEventPayload

@Serializable @SerialName("subscription.edit")
internal data class SubscriptionEdit(val subscription: LedgerId, val expected: LedgerId, val profile: SubscriptionProfile) : LedgerEventPayload

@Serializable @SerialName("subscription.archive")
internal data class SubscriptionArchive(val subscription: LedgerId, val on: BusinessDate) : LedgerEventPayload

@Serializable @SerialName("subscription.unarchive")
internal data class SubscriptionUnarchive(val subscription: LedgerId, val on: BusinessDate) : LedgerEventPayload

@Serializable @SerialName("subscription.remove")
internal data class SubscriptionRemove(val subscription: LedgerId, val on: BusinessDate, val retainCash: Boolean) : LedgerEventPayload

@Serializable @SerialName("subscription.merge")
internal data class SubscriptionMerge(val from: LedgerId, val into: LedgerId, val on: BusinessDate,
    val entitlements: List<LedgerId>, val cash: List<LedgerId>, val credits: List<LedgerId> = emptyList(),
    val plans: Map<LedgerId, LedgerId> = emptyMap(), val aliases: List<String> = emptyList()) : LedgerEventPayload {
    init {
        require(from != into) { "订阅合并的来源与目标必须不同" }
        require(entitlements.distinct().size == entitlements.size && cash.distinct().size == cash.size && credits.distinct().size == credits.size) { "重复移交记录" }
    }
}

@Serializable @SerialName("subscription.split")
internal data class SubscriptionSplit(val from: LedgerId, val into: LedgerId, val on: BusinessDate,
    val entitlements: List<LedgerId>, val cash: List<LedgerId>, val credits: List<LedgerId> = emptyList(),
    val plans: Map<LedgerId, LedgerId> = emptyMap()) : LedgerEventPayload {
    init {
        require(from != into) { "订阅拆分的来源与目标必须不同" }
        require(entitlements.distinct().size == entitlements.size && cash.distinct().size == cash.size && credits.distinct().size == credits.size) { "重复移交记录" }
    }
}

@Serializable @SerialName("category.create")
internal data class CategoryCreate(val category: LedgerId, val name: String) : LedgerEventPayload {
    init { require(name.isNotBlank()) { "分类名称不能为空" } }
}

@Serializable @SerialName("category.rename")
internal data class CategoryRename(val category: LedgerId, val expected: LedgerId, val name: String) : LedgerEventPayload {
    init { require(name.isNotBlank()) { "分类名称不能为空" } }
}

@Serializable @SerialName("category.move")
internal data class CategoryMove(val subscriptions: List<LedgerId>, val into: LedgerId?) : LedgerEventPayload {
    init { require(subscriptions.isNotEmpty() && subscriptions.distinct().size == subscriptions.size) { "分类成员无效" } }
}

@Serializable @SerialName("category.merge")
internal data class CategoryMerge(val from: LedgerId, val into: LedgerId) : LedgerEventPayload {
    init { require(from != into) { "分类合并的来源和目标必须不同" } }
}

@Serializable @SerialName("category.remove")
internal data class CategoryRemove(val category: LedgerId, val expected: LedgerId) : LedgerEventPayload

@Serializable @SerialName("service_template.define")
internal data class ServiceTemplateDefine(val template: ServiceTemplate) : LedgerEventPayload

@Serializable @SerialName("budget.define")
internal data class BudgetDefine(val budget: Budget) : LedgerEventPayload

@Serializable @SerialName("template.define")
internal data class TemplateDefine(val template: FieldTemplate) : LedgerEventPayload

@Serializable @SerialName("template.edit")
internal data class TemplateEdit(val template: FieldTemplate, val expected: LedgerId) : LedgerEventPayload

@Serializable @SerialName("template.select")
internal data class TemplateSelect(val subscription: LedgerId, val templateId: String?) : LedgerEventPayload

@Serializable @SerialName("field.value")
internal data class FieldValue(val subscription: LedgerId, val templateId: String, val fieldId: String, val value: String?) : LedgerEventPayload

@Serializable @SerialName("icon.define")
internal data class IconDefine(val hash: String, val argbZlib: String) : LedgerEventPayload {
    init {
        require(hash.matches(Regex("[0-9a-f]{64}")) && argbZlib.length in 1..88_000) { "图标标识或大小无效" }
    }
}

@Serializable
@JsonClassDiscriminator("kind")
internal sealed interface IconReference {
    @Serializable @SerialName("brand")
    data class Brand(val brand: IconBrand, val tone: IconTone = IconTone.SECONDARY) : IconReference

    @Serializable @SerialName("symbol")
    data class Symbol(val symbol: IconSymbol, val tone: IconTone = IconTone.PRIMARY) : IconReference

    @Serializable @SerialName("image")
    data class Image(val hash: String) : IconReference

    @Serializable @SerialName("linked_app")
    data class LinkedApp(val packageName: String) : IconReference
}

@Serializable @SerialName("icon.select")
internal data class IconSelect(val subscription: LedgerId, val icon: IconReference?) : LedgerEventPayload

@Serializable
internal enum class CreditSource {
    @SerialName("predeposit") PREDEPOSIT,
    @SerialName("refund") REFUND,
    @SerialName("gift") GIFT,
}

@Serializable @SerialName("merchant.credit")
internal data class MerchantCredit(val subscription: LedgerId, val amount: RecordedAmount,
    val on: BusinessDate, val expires: BusinessDate? = null, val source: CreditSource, val reference: LedgerId? = null,
    val booking: BookingEvidence? = null) : LedgerEventPayload {
    init { require(expires == null || expires.day >= on.day) { "商户余额有效期无效" } }
}

@Serializable @SerialName("merchant.spend")
internal data class MerchantSpend(val credit: LedgerId, val entitlement: LedgerId, val on: BusinessDate,
    val amount: RecordedAmount, val booking: BookingEvidence? = null) : LedgerEventPayload

@Serializable @SerialName("merchant.expire")
internal data class MerchantExpire(val credit: LedgerId, val on: BusinessDate) : LedgerEventPayload

@Serializable @SerialName("merchant.withdraw")
internal data class MerchantWithdraw(val credit: LedgerId, val on: BusinessDate, val amount: RecordedAmount,
    val booking: BookingEvidence? = null, val principalReduction: DecimalValue? = null,
    val confirmedExchangeDifference: DecimalValue? = null) : LedgerEventPayload {
    init { require(principalReduction?.number?.signum() != -1) { "余额提取本金无效" } }
}

@Serializable @SerialName("bundle.define")
internal data class BundleDefine(val bundle: LedgerId, val name: String) : LedgerEventPayload {
    init { require(name.isNotBlank()) { "联合会员名称不能为空" } }
}

@Serializable
internal enum class BundleMembershipAction {
    @SerialName("join") JOIN,
    @SerialName("leave") LEAVE,
}

@Serializable @SerialName("bundle.member")
internal data class BundleMember(val bundle: LedgerId, val subscription: LedgerId, val effective: BusinessDate,
    val action: BundleMembershipAction) : LedgerEventPayload

@Serializable @SerialName("bundle.purchase")
internal data class BundlePurchase(val bundle: LedgerId, val purchase: LedgerId, val cash: LedgerId,
    val members: List<LedgerId>, val on: BusinessDate, val archived: Boolean = false) : LedgerEventPayload {
    init { require(members.isNotEmpty() && members.distinct().size == members.size) { "联合购买成员无效" } }
}

@Serializable
internal enum class BundleAllocationMethod {
    @SerialName("complete_prices") COMPLETE_PRICES,
    @SerialName("equal") EQUAL,
}

@Serializable
internal data class BundleAllocationMember(val entitlement: LedgerId, val fixed: RecordedAmount.Known? = null,
    val price: LedgerId? = null, val weight: DecimalValue? = null, val gifted: Boolean = false)

@Serializable @SerialName("bundle.allocate")
internal data class BundleAllocate(val purchase: LedgerId, val method: BundleAllocationMethod,
    val members: List<BundleAllocationMember>, val frozen: Boolean) : LedgerEventPayload {
    init { require(members.isNotEmpty() && members.map { it.entitlement }.distinct().size == members.size) { "联合购买分摊成员无效" } }
}

@Serializable @SerialName("bundle.dissolve")
internal data class BundleDissolve(val bundle: LedgerId, val on: BusinessDate) : LedgerEventPayload

@Serializable
@JsonClassDiscriminator("kind")
internal sealed interface SettingValue {
    @Serializable @SerialName("boolean") data class BooleanValue(val value: Boolean) : SettingValue
    @Serializable @SerialName("text") data class TextValue(val value: String) : SettingValue
    @Serializable @SerialName("integer") data class IntegerValue(val value: Int) : SettingValue
    @Serializable @SerialName("text_list") data class TextList(val value: List<String>) : SettingValue
}

@Serializable @SerialName("setting.set")
internal data class SettingSet(val key: String, val value: SettingValue) : LedgerEventPayload {
    init { require(key.matches(Regex("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*"))) { "设置键无效" } }
}

@Serializable @SerialName("fact.correct")
internal data class FactCorrect(val target: LedgerId, val expected: LedgerId, val replacement: JsonObject,
    val replacementType: String? = null) : LedgerEventPayload

@Serializable @SerialName("fact.void")
internal data class FactVoid(val target: LedgerId, val expected: LedgerId, val reason: String) : LedgerEventPayload {
    init { require(reason.isNotBlank()) { "冲销原因不能为空" } }
}

@Serializable @SerialName("fact.adopt")
internal data class FactAdopt(val target: LedgerId, val from: LedgerId, val expected: LedgerId, val base: LedgerId? = null) : LedgerEventPayload

@Serializable @SerialName("fact.recover")
internal data class FactRecover(val target: LedgerId, val from: LedgerId, val expected: LedgerId) : LedgerEventPayload

@Serializable @SerialName("revision.restore")
internal data class RevisionRestore(val source: LedgerId, val records: List<LedgerId>? = null) : LedgerEventPayload

@Serializable @SerialName("revision.revert")
internal data class RevisionRevert(val source: LedgerId) : LedgerEventPayload

@Serializable @SerialName("revision.merge")
internal data class RevisionMerge(val source: LedgerId) : LedgerEventPayload
