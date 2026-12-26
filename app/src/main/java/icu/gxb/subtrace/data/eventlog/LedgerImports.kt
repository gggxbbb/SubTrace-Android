package icu.gxb.subtrace.data.eventlog

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

internal enum class LedgerImportKind { FRESH, CURRENT, FORWARD, OLDER, DIVERGED, DIFFERENT }
internal enum class MergeChoice { LOCAL, INCOMING }

internal data class LedgerMergeConflict(val fact: LedgerId, val local: EffectiveFact?, val incoming: EffectiveFact?,
    val fields: Set<String> = emptySet())

internal data class LedgerMergeResult(val conflicts: List<LedgerMergeConflict>, val adopted: List<FactAdopt>,
    val voided: List<FactVoid>, val edits: List<LedgerEventPayload>)

internal data class LedgerImportPreview(
    val kind: LedgerImportKind,
    val backup: EventBackup,
    val currentHead: LedgerId,
    val currentLedger: LedgerId,
    val common: LedgerId? = null,
    val conflicts: List<LedgerMergeConflict> = emptyList(),
    val adopted: List<FactAdopt> = emptyList(),
    val credentials: Set<String> = emptySet(),
    val prepared: LedgerPreview? = null,
    val safetyBackup: EventBackup? = null,
)

internal object LedgerImports {
    fun classify(current: RepositoryState.Ready, incoming: EventBackup): Pair<LedgerImportKind, LedgerId?> {
        val local = current.inspection
        val remote = incoming.inspection
        if (local.header.ledgerId != remote.header.ledgerId) {
            val facts = current.ledger.facts.facts.values
            val fresh = local.revisions.size == 1 && facts.size in 1..2 &&
                facts.all { it.payload is LedgerEventPayload.LedgerInit || it.payload == initialHomeSetting }
            return (if (fresh) LedgerImportKind.FRESH else LedgerImportKind.DIFFERENT) to null
        }
        val localVersions = local.revisions.associateBy { it.header.id }
        val remoteVersions = remote.revisions.associateBy { it.header.id }
        val writerSequences = local.revisions.associate { (it.header.writerId to it.header.sequence) to it.header.id }
        for (revision in remote.revisions) {
            val same = localVersions[revision.header.id]
            require(same == null || same.header == revision.header && same.digest == revision.digest) { "相同版本身份对应不同内容" }
            val known = writerSequences[revision.header.writerId to revision.header.sequence]
            require(known == null || known == revision.header.id) { "同写入者版本序号对应不同版本" }
        }
        val localHead = requireNotNull(local.head)
        val remoteHead = requireNotNull(remote.head)
        val localAncestors = ancestors(localHead, localVersions)
        val remoteAncestors = ancestors(remoteHead, remoteVersions)
        if (localHead == remoteHead && remoteVersions.keys.all { it in localVersions }) return LedgerImportKind.CURRENT to LedgerId(localHead)
        if (localHead in remoteAncestors && localVersions.keys.all { it in remoteVersions }) return LedgerImportKind.FORWARD to LedgerId(localHead)
        if (remoteHead in localAncestors && remoteVersions.keys.all { it in localVersions }) return LedgerImportKind.OLDER to LedgerId(remoteHead)
        val common = localAncestors.intersect(remoteAncestors)
        require(common.isNotEmpty()) { "同一账本缺少共同历史" }
        val parentsOfCommon = common.flatMap { id -> localVersions.getValue(id).header.parents }.toSet()
        val nearest = common - parentsOfCommon
        require(nearest.size == 1) { "存在多个共同历史，需要先确认合并基准" }
        return LedgerImportKind.DIVERGED to LedgerId(nearest.single())
    }

    private fun ancestors(head: String, versions: Map<String, RevisionLocation>): Set<String> {
        val seen = mutableSetOf<String>()
        val pending = ArrayDeque<String>()
        pending.add(head)
        while (pending.isNotEmpty()) {
            val id = pending.removeLast()
            if (seen.add(id)) pending.addAll(versions.getValue(id).header.parents)
        }
        return seen
    }

    fun merge(baseLedger: CompiledLedger, localLedger: CompiledLedger, incomingLedger: CompiledLedger,
        choices: Map<LedgerId, MergeChoice>): LedgerMergeResult {
        val base = baseLedger.facts
        val local = localLedger.facts
        val incoming = incomingLedger.facts
        val conflicts = mutableListOf<LedgerMergeConflict>()
        val adopted = mutableListOf<FactAdopt>()
        val voided = mutableListOf<FactVoid>()
        val edits = mutableListOf<LedgerEventPayload>()
        val handled = mutableSetOf<LedgerId>()
        val localGroups = branchMutations(base, local)
        val incomingGroups = branchMutations(base, incoming)
        for (key in localGroups.keys.intersect(incomingGroups.keys)) {
            val ours = localGroups.getValue(key)
            val theirs = incomingGroups.getValue(key)
            if (ours.map { it.id }.toSet() == theirs.map { it.id }.toSet()) continue
            val localLast = ours.last()
            val incomingLast = theirs.last()
            handled.addAll(ours.map { it.id })
            handled.addAll(theirs.map { it.id })
            val localProfile = localLast.payload as? SubscriptionEdit
            val incomingProfile = incomingLast.payload as? SubscriptionEdit
            if (localProfile != null && incomingProfile != null && localProfile.subscription == incomingProfile.subscription) {
                val id = localProfile.subscription
                val original = baseLedger.subscriptions.getValue(id).profile
                val current = localLedger.subscriptions.getValue(id)
                val remote = incomingLedger.subscriptions.getValue(id)
                val merge = mergeProfile(original, current.profile, remote.profile, choices[incomingLast.id])
                if (merge.second.isNotEmpty()) conflicts.add(LedgerMergeConflict(incomingLast.id, localLast, incomingLast, merge.second))
                else if (merge.first != current.profile) edits.add(SubscriptionEdit(id, current.profileVersion, merge.first))
                continue
            }
            val setting = localLast.payload as? SettingSet
            val choice = choices[incomingLast.id] ?: when {
                localLast.payload == incomingLast.payload -> MergeChoice.LOCAL
                setting != null && setting.key !in setOf("business.timezone", "fx.source") && !setting.key.startsWith("fx.") ->
                    if (incomingLast.position > localLast.position) MergeChoice.INCOMING else MergeChoice.LOCAL
                else -> null
            }
            if (choice == null) conflicts.add(LedgerMergeConflict(incomingLast.id, localLast, incomingLast))
            else if (choice == MergeChoice.INCOMING) {
                for (fact in ours) if (fact.id !in theirs.map { it.id }) voided.add(FactVoid(fact.id, fact.version, "合并历史分支"))
                for (fact in theirs) adopted.add(FactAdopt(fact.id, requireNotNull(incoming.head), fact.version, local.facts[fact.id]?.version))
            }
        }
        val ids = base.facts.keys + local.facts.keys + incoming.facts.keys
        for (id in ids) {
            if (id in handled) continue
            val ancestor = base.facts[id]
            val ours = local.facts[id]
            val theirs = incoming.facts[id]
            if (ours == theirs || theirs == ancestor) continue
            val chosen = choices[id] ?: when {
                ours == ancestor -> MergeChoice.INCOMING
                ours?.active == theirs?.active && ours?.payload == theirs?.payload -> MergeChoice.LOCAL
                else -> null
            }
            if (chosen == null) conflicts.add(LedgerMergeConflict(id, ours, theirs))
            else if (chosen == MergeChoice.INCOMING && theirs != null) adopted.add(FactAdopt(id, requireNotNull(incoming.head), theirs.version, ours?.version))
        }
        return LedgerMergeResult(conflicts, adopted, voided, edits)
    }

    private fun branchMutations(base: CompiledFacts, branch: CompiledFacts): Map<String, List<EffectiveFact>> =
        branch.activeFacts.filter { it.id !in base.facts }.mapNotNull { fact -> mutationKey(fact.payload)?.let { it to fact } }
            .groupBy({ it.first }, { it.second }).mapValues { (_, entries) -> entries.sortedBy { it.position } }

    private fun mutationKey(payload: LedgerEventPayload): String? = when (payload) {
        is SubscriptionEdit -> "subscription:${payload.subscription.value}"
        is SubscriptionArchive -> "subscription-status:${payload.subscription.value}"
        is SubscriptionUnarchive -> "subscription-status:${payload.subscription.value}"
        is SubscriptionRemove -> "subscription-status:${payload.subscription.value}"
        is CategoryRename -> "category:${payload.category.value}"
        is CategoryRemove -> "category:${payload.category.value}"
        is TemplateEdit -> "template:${payload.template.id}"
        is ServiceTemplateDefine -> "service-template:${payload.template.name}"
        is BudgetDefine -> payload.budget.let { "budget:${it.period}:${it.basis}:${it.category?.id ?: if (it.category == null) "all" else "uncategorized"}" }
        is TemplateSelect -> "template-selection:${payload.subscription.value}"
        is FieldValue -> "field:${payload.subscription.value}:${payload.templateId}:${payload.fieldId}"
        is IconDefine -> "icon:${payload.hash}"
        is IconSelect -> "icon-selection:${payload.subscription.value}"
        is SettingSet -> "setting:${payload.key}"
        is LedgerEventPayload.PlanRename -> "plan:${payload.plan.value}"
        is LedgerEventPayload.PlanPrice -> "price:${payload.plan.value}:${payload.term.unit}:${payload.term.count}:${payload.from.value}"
        is LedgerEventPayload.PlanSchedule -> "schedule:${payload.plan.value}:${payload.from.value}"
        is LedgerEventPayload.FxSwitch -> "fx-switch"
        is BundleAllocate -> "bundle-allocation:${payload.purchase.value}"
        else -> null
    }

    private fun mergeProfile(base: SubscriptionProfile, local: SubscriptionProfile, incoming: SubscriptionProfile,
        choice: MergeChoice?): Pair<SubscriptionProfile, Set<String>> {
        val original = journalJson.encodeToJsonElement(base).jsonObject
        val ours = journalJson.encodeToJsonElement(local).jsonObject
        val theirs = journalJson.encodeToJsonElement(incoming).jsonObject
        val conflicts = mutableSetOf<String>()
        val result = ours.toMutableMap()
        for ((key, value) in theirs) {
            if (value == original[key] || value == ours[key]) continue
            if (ours[key] == original[key] || choice == MergeChoice.INCOMING) result[key] = value
            else if (choice == null) conflicts.add(key)
        }
        return journalJson.decodeFromJsonElement<SubscriptionProfile>(JsonObject(result)) to conflicts
    }
}
