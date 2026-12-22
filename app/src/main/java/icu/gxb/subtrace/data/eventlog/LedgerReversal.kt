package icu.gxb.subtrace.data.eventlog

import icu.gxb.subtrace.platform.newId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

internal data class MetadataReversal(val edits: List<LedgerEventPayload>, val handled: Set<LedgerId>, val preserved: List<String>)

internal sealed interface ReversalChoice {
    data object KeepPayment : ReversalChoice
    data object RemovePayment : ReversalChoice
    data class UseSource(val entitlement: LedgerId) : ReversalChoice
}

internal data class ReversalDependency(val target: LedgerId, val sources: List<LedgerId>)
internal data class ReversalResolution(val events: List<FactEvent>, val dependencies: List<ReversalDependency>)

internal fun resolveReversalDependencies(current: CompiledLedger, events: List<FactEvent>,
    choices: Map<LedgerId, ReversalChoice>): ReversalResolution {
    val result = events.toMutableList()
    val dependencies = mutableListOf<ReversalDependency>()
    val affected = events.mapNotNull { event -> (LedgerEventCodec.decode(event) as? FactVoid)?.target }.toMutableSet()
    val upgrades = current.facts.activeFacts.filter { it.payload is LedgerEventPayload.EntitlementChange }.toList()

    fun append(payload: LedgerEventPayload) { result.add(LedgerEventCodec.encode(LedgerId(newId()), payload)) }
    fun void(id: LedgerId) {
        val fact = current.facts.facts[id]?.takeIf { it.active } ?: return
        if (!affected.add(id)) return
        result.removeAll { (LedgerEventCodec.decode(it) as? FactCorrect)?.target == id }
        append(FactVoid(id, fact.version, "撤销升级关联"))
    }
    fun removePayment(target: LedgerId) {
        require(current.facts.activeFacts.none { (it.payload as? BundlePurchase)?.members?.contains(target) == true }) { "请在联合会员中处理该分摊记录" }
        val cash = current.allocations.filter { it.destination.reference == target }.map { it.cash }.toSet()
        require(current.allocations.none { it.cash in cash && it.destination.reference != target }) { "付款仍有其他分配，请先处理关联款项" }
        val refundIds = current.refunds.values.filter { it.payment in cash || it.entitlement == target }.map { it.id }.toSet()
        require(current.facts.activeFacts.none { (it.payload as? MerchantCredit)?.reference in cash + refundIds }) { "付款或退款仍有商户余额，请先处理该余额" }
        for (fact in current.facts.activeFacts) when (val payload = fact.payload) {
            is LedgerEventPayload.AllocationAssign -> if (payload.cash in cash || payload.destination.reference == target) void(fact.id)
            is LedgerEventPayload.EntitlementEnd -> if (payload.entitlement == target) void(fact.id)
            is LedgerEventPayload.EntitlementPause -> if (payload.entitlement == target) void(fact.id)
            is LedgerEventPayload.EntitlementChange -> if (payload.target == target) void(fact.id)
            is MerchantSpend -> if (payload.entitlement == target) void(fact.id)
            else -> Unit
        }
        for (fact in current.facts.activeFacts) when (val payload = fact.payload) {
            is LedgerEventPayload.AllocationAdjust -> if (payload.allocation in affected) void(fact.id)
            is LedgerEventPayload.EntitlementResume -> if (payload.pause in affected) void(fact.id)
            else -> Unit
        }
        refundIds.forEach(::void)
        cash.forEach(::void)
        void(target)
    }

    while (true) {
        val dependent = upgrades.firstOrNull { fact ->
            val payload = fact.payload as LedgerEventPayload.EntitlementChange
            fact.id !in affected && dependencies.none { it.target == payload.target } && payload.sources.any { it in affected }
        } ?: break
        val upgrade = dependent.payload as LedgerEventPayload.EntitlementChange
        val target = current.entitlements.getValue(upgrade.target)
        val day = upgrade.on.day.toEpochDay()
        val reserved = upgrades.filter { it.id != dependent.id && it.id !in affected }.flatMap {
            (it.payload as LedgerEventPayload.EntitlementChange).sources
        }.toSet()
        val candidates = current.entitlements.values.filter { it.subscription == target.subscription && it.id !in affected &&
            it.id != target.id && it.id !in reserved && it.id !in upgrade.sources && !it.lifetime &&
            it.definition.start <= day && day < requireNotNull(it.plannedEnd) }.map { it.id }
        dependencies.add(ReversalDependency(upgrade.target, candidates))
        when (val choice = choices[upgrade.target] ?: ReversalChoice.KeepPayment) {
            ReversalChoice.KeepPayment -> void(dependent.id)
            ReversalChoice.RemovePayment -> removePayment(upgrade.target)
            is ReversalChoice.UseSource -> {
                require(choice.entitlement in candidates) { "所选抵扣来源不再可用" }
                val reallocated = upgrade.sourceTransfers.filter { it.source in affected }
                require(reallocated.size <= 1) { "多个已指定转入金额的来源需要分别确认" }
                val transfers = upgrade.sourceTransfers.filter { it.source !in affected } + reallocated.map { it.copy(source = choice.entitlement) }
                val replacement = upgrade.copy(sources = upgrade.sources.filter { it !in affected } + choice.entitlement, sourceTransfers = transfers)
                append(FactCorrect(dependent.id, dependent.version, LedgerEventCodec.encode(dependent.id, replacement).data))
            }
        }
    }
    return ReversalResolution(result, dependencies)
}

/** 从目标操作前后的资料差异中撤销仍归属于该操作的字段。 */
internal fun reverseMetadata(before: CompiledLedger, after: CompiledLedger, current: CompiledLedger): MetadataReversal {
    val changed = (before.facts.facts.keys + after.facts.facts.keys).filter { before.facts.facts[it] != after.facts.facts[it] }
    val edits = mutableListOf<LedgerEventPayload>()
    val handled = mutableSetOf<LedgerId>()
    val preserved = mutableListOf<String>()
    val profiles = changed.mapNotNull { id ->
        when (val payload = after.facts.facts[id]?.payload ?: before.facts.facts[id]?.payload) {
            is SubscriptionEdit -> payload.subscription.takeIf { it in before.subscriptions && it in after.subscriptions && it in current.subscriptions }?.let { it to id }
            else -> null
        }
    }.groupBy({ it.first }, { it.second })
    val factsByVersion = current.facts.facts.values.associateBy { it.version } + after.facts.facts.values.associateBy { it.version }
    for ((id, factIds) in profiles) {
        handled.addAll(factIds)
        val initial = before.subscriptions.getValue(id).profile.asJson()
        val applied = after.subscriptions.getValue(id).profile.asJson()
        val latest = current.subscriptions.getValue(id)
        val existing = latest.profile.asJson()
        val modified = (initial.keys + applied.keys).filter { initial[it] != applied[it] }
        val laterChanges = mutableSetOf<String>()
        for (fact in current.facts.activeFacts) {
            if (after.facts.facts[fact.id]?.version == fact.version) continue
            when (val payload = fact.payload) {
                is SubscriptionEdit -> if (payload.subscription == id) {
                    val predecessor = when (val previous = factsByVersion[payload.expected]?.payload) {
                        is SubscriptionEdit -> previous.profile
                        is SubscriptionCreate -> previous.profile
                        else -> null
                    }
                    if (predecessor == null) laterChanges.addAll(modified)
                    else {
                        val old = predecessor.asJson()
                        val new = payload.profile.asJson()
                        laterChanges.addAll((old.keys + new.keys).filter { old[it] != new[it] })
                    }
                }
                is CategoryMove -> if (id in payload.subscriptions) laterChanges.add("category")
                is SubscriptionArchive -> if (payload.subscription == id) laterChanges.add("reportIncluded")
                else -> Unit
            }
        }
        val reversed = existing.toMutableMap()
        for (key in modified) {
            if (key in laterChanges || existing[key] != applied[key]) {
                preserved.add("保留订阅资料的后续修改 · ${profileFieldName(key)}")
                continue
            }
            initial[key]?.let { reversed[key] = it } ?: reversed.remove(key)
        }
        val profile = journalJson.decodeFromJsonElement<SubscriptionProfile>(JsonObject(reversed))
        if (profile != latest.profile) edits.add(SubscriptionEdit(id, latest.profileVersion, profile))
    }
    for (id in changed) {
        val fact = after.facts.facts[id] ?: continue
        when (val payload = fact.payload) {
            is CategoryRename -> {
                val initial = before.categories[payload.category] ?: continue
                val applied = after.categories[payload.category] ?: continue
                val latest = current.categories[payload.category] ?: continue
                handled.add(id)
                if (latest.version != applied.version) preserved.add("保留分类的后续名称")
                else if (latest.name != initial.name) edits.add(CategoryRename(latest.id, latest.version, initial.name))
            }
            is LedgerEventPayload.PlanRename -> {
                val initial = before.plans[payload.plan] ?: continue
                val applied = after.plans[payload.plan] ?: continue
                val latest = current.plans[payload.plan] ?: continue
                handled.add(id)
                if (latest.version != applied.version) preserved.add("保留套餐的后续名称")
                else if (latest.name != initial.name) edits.add(LedgerEventPayload.PlanRename(latest.id, latest.version, initial.name))
            }
            else -> Unit
        }
    }
    return MetadataReversal(edits.distinct(), handled, preserved.distinct())
}

private fun SubscriptionProfile.asJson() = journalJson.encodeToJsonElement(this).jsonObject

private fun profileFieldName(key: String) = when (key) {
    "name" -> "名称"
    "category" -> "分类"
    "registeredOn" -> "登记日期"
    "trackingMode" -> "记录方式"
    "merchant" -> "商户"
    "account" -> "账号"
    "url" -> "网址"
    "note" -> "备注"
    "linkedPackage" -> "关联应用"
    "remindDays" -> "提醒天数"
    "reportIncluded" -> "报表范围"
    else -> key
}
