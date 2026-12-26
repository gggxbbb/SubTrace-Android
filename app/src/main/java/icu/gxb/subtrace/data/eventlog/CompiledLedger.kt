package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.domain.FieldTemplate
import icu.gxb.subtrace.domain.Budget
import icu.gxb.subtrace.domain.ServiceTemplate
import icu.gxb.subtrace.domain.validatePlanning
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionIcon
import icu.gxb.subtrace.domain.domainFieldTemplate
import icu.gxb.subtrace.domain.validateFieldTemplates
import java.time.ZoneId

internal data class LedgerSubscription(
    val id: LedgerId,
    val profileVersion: LedgerId,
    val profile: SubscriptionProfile,
    val archived: Boolean = false,
    val removed: Boolean = false,
    val retainCash: Boolean = true,
    val template: String? = null,
    val fieldValues: Map<String, Map<String, String>> = emptyMap(),
    val icon: IconReference? = null,
    val aliases: List<String> = emptyList(),
)

internal data class LedgerPlan(val id: LedgerId, val subscription: LedgerId, val version: LedgerId, val name: String, val implicit: Boolean)

internal data class LedgerCategory(val id: LedgerId, val version: LedgerId, val name: String)

internal data class LedgerCash(
    val id: LedgerId,
    val subscription: LedgerId?,
    val bundle: LedgerId?,
    val on: Long,
    val original: RecordedAmount,
    val value: LedgerValue,
    val source: CashSource,
)

internal data class LedgerRefund(val id: LedgerId, val payment: LedgerId, val on: Long,
    val original: RecordedAmount, val value: LedgerValue, val principal: LedgerValue,
    val exchangeDifference: LedgerValue, val purpose: RefundPurpose, val entitlement: LedgerId?, val owner: LedgerId? = null)

internal data class LedgerCostEntry(val fact: LedgerId, val subscription: LedgerId?, val date: Long,
    val value: LedgerValue, val kind: AllocationTargetKind, val entitlement: LedgerId? = null)

internal data class LedgerAllocation(val fact: LedgerId, val cash: LedgerId, val destination: AllocationDestination, val amount: LedgerValue,
    val original: RecordedAmount.Known? = null)

internal data class LedgerUpgrade(val fact: LedgerId, val target: LedgerId, val remaining: LedgerValue,
    val transferred: LedgerValue, val loss: LedgerValue, val discount: LedgerValue, val sources: List<LedgerUpgradeSource> = emptyList())

internal data class LedgerUpgradeSource(val entitlement: LedgerId, val remaining: LedgerValue, val transferred: LedgerValue, val loss: LedgerValue)

internal data class LedgerMerchantBalance(val id: LedgerId, val subscription: LedgerId, val on: Long,
    val expires: Long?, val source: CreditSource, val original: RecordedAmount, val balance: LedgerValue,
    val giftRemaining: RecordedAmount.Known? = null, val principal: LedgerValue = balance,
    val remainingOriginal: RecordedAmount.Known? = original as? RecordedAmount.Known)

internal data class CompiledLedger(
    val facts: CompiledFacts,
    val subscriptions: Map<LedgerId, LedgerSubscription>,
    val categories: Map<LedgerId, LedgerCategory>,
    val plans: Map<LedgerId, LedgerPlan>,
    val exchange: LedgerExchange,
    val timezone: ZoneId,
    val settings: Map<String, SettingValue>,
    val templates: Map<String, FieldTemplate>,
    val icons: Map<String, SubscriptionIcon.Photo>,
    val entitlements: Map<LedgerId, EntitlementTimeline>,
    val cash: Map<LedgerId, LedgerCash>,
    val refunds: Map<LedgerId, LedgerRefund>,
    val allocations: List<LedgerAllocation>,
    val costs: List<EntitlementCost>,
    val entries: List<LedgerCostEntry>,
    val upgrades: List<LedgerUpgrade>,
    val merchantBalances: Map<LedgerId, LedgerMerchantBalance>,
    val diagnostics: List<LedgerDiagnostic>,
    val serviceTemplates: Map<String, ServiceTemplate>,
    val budgets: Map<String, Budget>,
)

internal data class LedgerDiagnostic(val fact: LedgerId, val message: String)

internal class LedgerProjection(val state: CompiledFacts) {
    val facts = state.activeFacts.toList()
    private val versions = buildMap {
        for (fact in facts) {
            put(fact.version, fact.id)
            for (version in fact.previousVersions) put(version, fact.id)
        }
    }

    fun matchesVersion(actual: LedgerId?, expected: LedgerId): Boolean =
        actual != null && versions[actual] != null && versions[actual] == versions[expected]
    val subscriptions = linkedMapOf<LedgerId, LedgerSubscription>()
    val categories = linkedMapOf<LedgerId, LedgerCategory>()
    val plans = linkedMapOf<LedgerId, LedgerPlan>()
    val settings = linkedMapOf<String, SettingValue>()
    val templates = linkedMapOf(domainFieldTemplate.id to domainFieldTemplate)
    val serviceTemplates = linkedMapOf<String, ServiceTemplate>()
    val budgets = linkedMapOf<String, Budget>()
    private val templateVersions = mutableMapOf<String, LedgerId>()
    val icons = linkedMapOf<String, SubscriptionIcon.Photo>()
    val diagnostics = mutableListOf<LedgerDiagnostic>()
    private val reassignedEntitlements = mutableMapOf<LedgerId, LedgerId>()
    private val reassignedCash = mutableMapOf<LedgerId, LedgerId>()
    private val reassignedCredits = mutableMapOf<LedgerId, LedgerId>()
    private val reassignedPlans = mutableMapOf<LedgerId, LedgerId>()
    private val reassignedConversionPlans = mutableMapOf<LedgerId, LedgerId>()
    private val transferDestinations = facts.flatMap { fact -> when (val change = fact.payload) {
        is SubscriptionMerge -> (change.entitlements + change.cash + change.credits).map { it to change.into }
        is SubscriptionSplit -> (change.entitlements + change.cash + change.credits).map { it to change.into }
        else -> emptyList()
    } }.groupBy({ it.first }, { it.second })
    val exchange: LedgerExchange
    val timezone: ZoneId

    init {
        val root = state.facts.getValue(requireNotNull(state.initializer)).payload as LedgerEventPayload.LedgerInit
        exchange = LedgerExchange(root.base, facts)
        for (fact in facts) {
            when (val payload = fact.payload) {
                is SubscriptionCreate -> {
                    require(payload.subscription !in subscriptions) { "订阅身份重复" }
                    subscriptions[payload.subscription] = LedgerSubscription(payload.subscription, fact.version, payload.profile)
                }
                is CategoryCreate -> {
                    require(payload.category !in categories) { "分类身份重复" }
                    categories[payload.category] = LedgerCategory(payload.category, fact.version, payload.name)
                }
                is LedgerEventPayload.PlanDefine -> {
                    require(payload.plan !in plans) { "套餐身份重复" }
                    plans[payload.plan] = LedgerPlan(payload.plan, payload.subscription, fact.version, payload.name, payload.implicit)
                }
                is ServiceTemplateDefine -> serviceTemplates[fact.id.value] = payload.template
                is BudgetDefine -> budgets[fact.id.value] = payload.budget
                is TemplateDefine -> {
                    require(payload.template.id !in templateVersions) { "模板身份重复" }
                    if (payload.template.id == domainFieldTemplate.id) {
                        val fields = payload.template.fields.associateBy { it.id }
                        require(domainFieldTemplate.fields.all { fields[it.id]?.type == it.type }) { "内置模板须保留原字段身份与类型" }
                    }
                    templates[payload.template.id] = payload.template
                    templateVersions[payload.template.id] = fact.version
                }
                is IconDefine -> {
                    require(payload.argbZlib.encodeToByteArray().sha256() == payload.hash) { "图标内容哈希不一致" }
                    require(payload.hash !in icons) { "同一图标内容已经定义" }
                    icons[payload.hash] = SubscriptionIcon.Photo(payload.argbZlib)
                }
                else -> Unit
            }
        }
        for (fact in facts) {
            when (val payload = fact.payload) {
                is SubscriptionEdit -> {
                    val record = subscription(payload.subscription)
                    require(matchesVersion(record.profileVersion, payload.expected)) { "订阅资料已变更" }
                    subscriptions[record.id] = record.copy(profileVersion = fact.version, profile = payload.profile)
                }
                is SubscriptionArchive -> updateSubscription(payload.subscription) {
                    it.copy(archived = true, profile = it.profile.copy(reportIncluded = it.profile.reportIncluded ?: true))
                }
                is SubscriptionUnarchive -> updateSubscription(payload.subscription) { it.copy(archived = false) }
                is SubscriptionRemove -> updateSubscription(payload.subscription) { it.copy(removed = true, retainCash = payload.retainCash) }
                is SubscriptionMerge -> {
                    moveOwnership(payload.from, payload.into, payload.entitlements, payload.cash, payload.credits, payload.plans)
                    updateSubscription(payload.into) { it.copy(aliases = (it.aliases + payload.aliases).distinct()) }
                    updateSubscription(payload.from) { it.copy(removed = true, retainCash = false) }
                }
                is SubscriptionSplit -> moveOwnership(payload.from, payload.into, payload.entitlements, payload.cash, payload.credits, payload.plans)
                is CategoryRename -> {
                    val category = requireNotNull(categories[payload.category]) { "找不到分类" }
                    require(matchesVersion(category.version, payload.expected)) { "分类版本已变更" }
                    categories[payload.category] = category.copy(version = fact.version, name = payload.name)
                }
                is CategoryMove -> {
                    require(payload.into == null || payload.into in categories) { "目标分类不存在" }
                    payload.subscriptions.forEach { id -> updateSubscription(id) { it.copy(profile = it.profile.copy(category = payload.into)) } }
                }
                is CategoryMerge -> {
                    require(payload.from in categories && payload.into in categories) { "待合并分类不存在" }
                    removeCategory(payload.from, payload.into)
                }
                is CategoryRemove -> {
                    require(matchesVersion(categories[payload.category]?.version, payload.expected)) { "分类不存在或版本已变更" }
                    removeCategory(payload.category, null)
                }
                is LedgerEventPayload.PlanRename -> {
                    val plan = requireNotNull(plans[payload.plan]) { "找不到套餐" }
                    require(matchesVersion(plan.version, payload.expected)) { "套餐版本已变更" }
                    plans[plan.id] = plan.copy(name = payload.name, version = fact.version)
                }
                is TemplateEdit -> {
                    val previous = requireNotNull(templates[payload.template.id]) { "找不到字段模板" }
                    require(matchesVersion(templateVersions[payload.template.id], payload.expected)) { "字段模板版本已变更" }
                    val newFields = payload.template.fields.associateBy { it.id }
                    require(previous.fields.all { old -> newFields[old.id]?.type == old.type }) { "已定义字段须保留原身份与类型" }
                    templates[payload.template.id] = payload.template
                    templateVersions[payload.template.id] = fact.version
                }
                is TemplateSelect -> updateSubscription(payload.subscription) { it.copy(template = payload.templateId) }
                is FieldValue -> updateSubscription(payload.subscription) { subscription ->
                    val group = subscription.fieldValues[payload.templateId].orEmpty()
                    val values = if (payload.value == null) group - payload.fieldId else group + (payload.fieldId to payload.value)
                    val groups = if (values.isEmpty()) subscription.fieldValues - payload.templateId else subscription.fieldValues + (payload.templateId to values)
                    subscription.copy(fieldValues = groups)
                }
                is IconSelect -> {
                    val icon = payload.icon
                    require(icon !is IconReference.Image || icon.hash in icons) { "引用的图标不存在" }
                    updateSubscription(payload.subscription) { it.copy(icon = icon) }
                }
                is SettingSet -> settings[payload.key] = payload.value
                else -> Unit
            }
        }
        require(subscriptions.values.all { it.profile.category == null || it.profile.category in categories }) { "订阅引用的分类不存在" }
        validatePlanning(serviceTemplates, budgets, categories.keys.mapTo(mutableSetOf()) { it.value })
        require(plans.values.all { it.subscription in subscriptions }) { "套餐引用的订阅不存在" }
        LedgerState(subscriptions = subscriptions.values.associate { record -> record.id.value to Subscription(
            record.id.value, record.profile.name, startDay = record.profile.registeredOn.day.toEpochDay(),
            templateId = record.template, fieldValues = record.fieldValues,
        ) }, fieldTemplates = templates).validateFieldTemplates()
        val businessZone = settings["business.timezone"]
        require(businessZone == null || businessZone is SettingValue.TextValue) { "业务时区设置类型无效" }
        timezone = icu.gxb.subtrace.domain.BusinessSettings((businessZone as? SettingValue.TextValue)?.value ?: root.timezone).zone
    }

    private fun moveOwnership(from: LedgerId, into: LedgerId, entitlements: List<LedgerId>, cash: List<LedgerId>, credits: List<LedgerId>, mappings: Map<LedgerId, LedgerId>) {
        subscription(from)
        subscription(into)
        fun payload(id: LedgerId) = requireNotNull(state.facts[id]) { "移交的事实不存在" }.takeIf { it.active }?.payload
        fun originalOwnerAllowed(id: LedgerId, raw: LedgerId?) = raw in setOf(from, into) ||
            state.facts.getValue(id).previousVersions.isNotEmpty() && raw in transferDestinations[id].orEmpty()
        for (id in entitlements) {
            val item = payload(id) ?: continue
            val (originalOwner, originalPlan) = when (item) {
                is LedgerEventPayload.EntitlementGrant -> item.subscription to item.plan
                is LedgerEventPayload.EntitlementHold -> item.subscription to item.plan
                is LedgerEventPayload.EntitlementTrial -> item.subscription to item.plan
                is LedgerEventPayload.EntitlementGrace -> item.subscription to item.plan
                else -> throw IllegalArgumentException("移交的事实不是服务权益")
            }
            require(reassignedEntitlements[id]?.let { it in setOf(from, into) } ?: originalOwnerAllowed(id, originalOwner)) { "权益属于其他订阅" }
            val previousPlan = reassignedPlans[id] ?: originalPlan
            val plan = mappings[previousPlan] ?: previousPlan
            val planOwner = plans[plan]?.subscription
            require(planOwner == into || state.facts.getValue(id).previousVersions.isNotEmpty() && planOwner in transferDestinations[id].orEmpty()) { "移交权益须指定目标套餐" }
            reassignedEntitlements[id] = into
            reassignedPlans[id] = plan
            val previousConversion = reassignedConversionPlans[id] ?: (item as? LedgerEventPayload.EntitlementTrial)?.convertsTo
            if (previousConversion != null) {
                val conversion = mappings[previousConversion] ?: previousConversion
                require(plans[conversion]?.subscription == into) { "试用权益须指定移交后的正式套餐" }
                reassignedConversionPlans[id] = conversion
            }
        }
        for (id in cash) {
            val payment = (payload(id) ?: continue) as? LedgerEventPayload.CashPay ?: throw IllegalArgumentException("移交的事实不是实际付款")
            require(reassignedCash[id]?.let { it in setOf(from, into) } ?: originalOwnerAllowed(id, payment.subscription)) { "付款属于其他订阅" }
            reassignedCash[id] = into
        }
        for (id in credits) {
            val credit = (payload(id) ?: continue) as? MerchantCredit ?: throw IllegalArgumentException("移交的事实不是商户余额")
            require(reassignedCredits[id]?.let { it in setOf(from, into) } ?: originalOwnerAllowed(id, credit.subscription)) { "余额属于其他订阅" }
            reassignedCredits[id] = into
        }
    }

    private fun removeCategory(id: LedgerId, replacement: LedgerId?) {
        categories.remove(id)
        subscriptions.values.filter { it.profile.category == id }.forEach { record ->
            subscriptions[record.id] = record.copy(profile = record.profile.copy(category = replacement))
        }
    }

    private fun updateSubscription(id: LedgerId, transform: (LedgerSubscription) -> LedgerSubscription) {
        subscriptions[id] = transform(subscription(id))
    }

    fun subscription(id: LedgerId): LedgerSubscription = requireNotNull(subscriptions[id]) { "找不到订阅" }

    fun cashOwner(id: LedgerId, original: LedgerId?): LedgerId? = (reassignedCash[id] ?: original)?.also { subscription(it) }
    fun creditOwner(id: LedgerId, original: LedgerId): LedgerId = (reassignedCredits[id] ?: original).also { subscription(it) }

    fun timelines(): Map<LedgerId, EntitlementTimeline> {
        val definitions = linkedMapOf<LedgerId, EntitlementDefinition>()
        for (fact in facts) {
            val definition = when (val payload = fact.payload) {
                is LedgerEventPayload.EntitlementGrant -> EntitlementDefinition(fact.id, payload.subscription, payload.plan,
                    EntitlementSource.GRANT, payload.start.day.toEpochDay(), payload.end?.day?.toEpochDay(), payload.kind,
                    payload.coverage, payload.term, payload.anchor, payload.declaredAmount)
                is LedgerEventPayload.EntitlementHold -> EntitlementDefinition(fact.id, payload.subscription, payload.plan,
                    EntitlementSource.HOLD, (payload.start?.day ?: minOf(payload.registeredOn.day, payload.end.day)).toEpochDay(),
                    payload.end.day.toEpochDay(), EntitlementKind.FINITE, payload.coverage, declaredAmount = payload.amount,
                    unknownStart = payload.start == null)
                is LedgerEventPayload.EntitlementTrial -> EntitlementDefinition(fact.id, payload.subscription, payload.plan,
                    EntitlementSource.TRIAL, payload.start.day.toEpochDay(), payload.end.day.toEpochDay(), EntitlementKind.FINITE,
                    CoverageKind.PRIMARY, declaredAmount = RecordedAmount.Known(DecimalValue("0"), exchange.initial.code), conversionPlan = payload.convertsTo)
                is LedgerEventPayload.EntitlementGrace -> EntitlementDefinition(fact.id, payload.subscription, payload.plan,
                    EntitlementSource.GRACE, payload.start.day.toEpochDay(), payload.end.day.toEpochDay(), EntitlementKind.FINITE,
                    CoverageKind.PRIMARY, declaredAmount = payload.amount)
                else -> continue
            }
            require(definition.subscription in subscriptions && plans[definition.plan]?.subscription == definition.subscription) { "权益引用的订阅或套餐无效" }
            val resolved = definition.copy(subscription = reassignedEntitlements[fact.id] ?: definition.subscription,
                plan = reassignedPlans[fact.id] ?: definition.plan,
                conversionPlan = reassignedConversionPlans[fact.id] ?: definition.conversionPlan)
            require(plans[resolved.plan]?.subscription == resolved.subscription) { "移交后的权益和套餐归属不一致" }
            require(resolved.conversionPlan == null || plans[resolved.conversionPlan]?.subscription == resolved.subscription) { "试用转入的套餐归属不一致" }
            definitions[fact.id] = resolved
        }
        val ends = mutableMapOf<LedgerId, Long>()
        val pauses = linkedMapOf<LedgerId, Pair<LedgerId, EntitlementPauseWindow>>()
        for (fact in facts) {
            when (val payload = fact.payload) {
                is LedgerEventPayload.EntitlementEnd -> {
                    require(matchesVersion(state.facts[payload.entitlement]?.version, payload.expected) && payload.entitlement in definitions) { "结束权益的版本已改变" }
                    val definition = definitions.getValue(payload.entitlement)
                    require(ends.put(payload.entitlement, maxOf(definition.start, payload.on.day.toEpochDay())) == null) { "同一权益重复结束" }
                }
                is LedgerEventPayload.EntitlementChange -> {
                    val target = requireNotNull(definitions[payload.target]) { "找不到升级目标权益" }
                    require(target.start == payload.on.day.toEpochDay()) { "套餐变更与新权益起日不一致" }
                    for (source in payload.sources) {
                        val old = requireNotNull(definitions[source]) { "找不到升级来源权益" }
                        require(old.subscription == target.subscription) { "同一套餐变更涉及不同订阅" }
                        val end = maxOf(old.start, payload.on.day.toEpochDay())
                        val existing = ends.put(source, end)
                        require(existing == null || existing == end) { "同一权益重复交回" }
                    }
                }
                is LedgerEventPayload.EntitlementPause -> {
                    require(payload.entitlement in definitions) { "找不到暂停权益" }
                    pauses[fact.id] = payload.entitlement to EntitlementPauseWindow(DayRange(payload.start.day.toEpochDay(), payload.end.day.toEpochDay()), payload.mode)
                }
                is LedgerEventPayload.EntitlementResume -> {
                    require(matchesVersion(state.facts[payload.pause]?.version, payload.expected)) { "暂停版本已改变" }
                    val (entitlement, pause) = requireNotNull(pauses[payload.pause]) { "找不到暂停记录" }
                    val end = payload.on.day.toEpochDay()
                    require(end in pause.range.start..pause.range.end) { "恢复日期超出暂停区间" }
                    pauses[payload.pause] = entitlement to pause.copy(range = DayRange(pause.range.start, end))
                }
                else -> Unit
            }
        }
        val byEntitlement = pauses.values.groupBy({ it.first }, { it.second }).mapValues { (_, windows) -> windows.filter { it.range.days > 0 } }
        val timelines = definitions.mapValues { (id, definition) -> EntitlementTimeline.build(definition, ends[id], byEntitlement[id].orEmpty()) }
        for (group in timelines.values.filter { it.definition.coverage == CoverageKind.PRIMARY }.groupBy { it.subscription }.values) {
            val coverage = group.flatMap { timeline -> timeline.serviceDays.map { it to timeline.id } }.sortedBy { it.first.start }
            var latest: Pair<DayRange, LedgerId>? = null
            for (entry in coverage) {
                val previous = latest
                if (previous != null && previous.first.end > entry.first.start && previous.second != entry.second) {
                    diagnostics.add(LedgerDiagnostic(entry.second, "主权益日期重叠，需要确认并行权益或更正日期"))
                }
                if (previous == null || entry.first.end > previous.first.end) latest = entry
            }
        }
        return timelines
    }
}
