package icu.gxb.subtrace.data.eventlog

internal enum class LedgerImportKind { FRESH, CURRENT, FORWARD, OLDER, DIVERGED, DIFFERENT }
internal enum class MergeChoice { LOCAL, INCOMING }

internal data class LedgerMergeConflict(val fact: LedgerId, val local: EffectiveFact?, val incoming: EffectiveFact?)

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
            val fresh = local.revisions.size == 1 && current.ledger.facts.facts.values.singleOrNull()?.payload is LedgerEventPayload.LedgerInit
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

    fun merge(base: CompiledFacts, local: CompiledFacts, incoming: CompiledFacts,
        choices: Map<LedgerId, MergeChoice>): Pair<List<LedgerMergeConflict>, List<FactAdopt>> {
        val conflicts = mutableListOf<LedgerMergeConflict>()
        val adopted = mutableListOf<FactAdopt>()
        val ids = base.facts.keys + local.facts.keys + incoming.facts.keys
        for (id in ids) {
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
        return conflicts to adopted
    }
}
