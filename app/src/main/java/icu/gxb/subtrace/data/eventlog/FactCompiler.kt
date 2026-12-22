package icu.gxb.subtrace.data.eventlog

import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.serialization.SerializationException
import java.time.Instant
import java.time.OffsetDateTime

internal data class FactPosition(val instant: Instant, val writer: String, val revision: String, val event: String) : Comparable<FactPosition> {
    override fun compareTo(other: FactPosition): Int = compareValuesBy(this, other, FactPosition::instant, FactPosition::writer, FactPosition::revision, FactPosition::event)
}

internal data class EffectiveFact(
    val id: LedgerId,
    val version: LedgerId,
    val eventType: String,
    val payload: LedgerEventPayload,
    val position: FactPosition,
    val active: Boolean = true,
    val previousVersions: PersistentSet<LedgerId> = persistentSetOf(),
)

internal data class CompiledFacts(
    val ledgerId: LedgerId,
    val head: LedgerId? = null,
    val facts: PersistentMap<LedgerId, EffectiveFact> = persistentMapOf(),
    val initializer: LedgerId? = null,
) {
    val activeFacts: Sequence<EffectiveFact> get() = facts.values.asSequence().filter(EffectiveFact::active)
}

internal class FactCompileException(val revision: String, val event: String?, message: String) :
    IllegalArgumentException("版本 $revision${event?.let { "，事件 $it" }.orEmpty()}：$message")

/** 根据指定版本归约不可变事实。业务计算从有效事实构建独立的权益和金额索引。 */
internal object FactCompiler {
    fun apply(parent: CompiledFacts, revision: JournalRevision, secondary: CompiledFacts? = null, historical: CompiledFacts? = null): CompiledFacts {
        val header = revision.header
        require(header.parents.size == if (parent.head == null) 0 else if (secondary == null) 1 else 2) { "修改版本的父版本数量无效" }
        require(header.parents.firstOrNull() == parent.head?.value) { "修改版本与主父版本不一致" }
        require(header.parents.getOrNull(1) == secondary?.head?.value) { "修改版本与第二父版本不一致" }
        require(secondary == null || secondary.ledgerId == parent.ledgerId) { "第二父版本属于其他账本" }
        require((secondary != null) == (header.action == JournalAction.MERGE)) { "合并版本缺少父版本" }
        val facts = parent.facts.builder()
        var initializer = parent.initializer
        val eventIds = mutableSetOf<LedgerId>()
        val instant = OffsetDateTime.parse(header.recordedAt).toInstant()
        for (event in revision.events) {
            try {
                val eventId = LedgerId(event.id)
                val position = FactPosition(instant, header.writerId, header.id, event.id)
                require(eventIds.add(eventId)) { "修改版本内事件标识重复" }
                val payload = LedgerEventCodec.decode(event)
                when (payload) {
                    is FactCorrect -> {
                        val target = requireNotNull(facts[payload.target]) { "找不到被更正的事实" }
                        require(target.version == payload.expected) { "被更正的事实版本已改变" }
                        require(target.id != initializer) { "账本初始化事实不能更正" }
                        val replacementType = payload.replacementType ?: target.eventType
                        require(replacementType == target.eventType || setOf(replacementType, target.eventType) == setOf("entitlement.hold", "entitlement.grant")) {
                            "事实类型不能这样更正"
                        }
                        val replacement = LedgerEventCodec.decode(FactEvent(target.id.value, replacementType, 1, payload.replacement))
                        facts[target.id] = target.copy(version = eventId, eventType = replacementType, payload = replacement, position = position,
                            active = true, previousVersions = target.previousVersions.add(target.version))
                    }
                    is FactVoid -> {
                        val target = requireNotNull(facts[payload.target]) { "找不到被冲销的事实" }
                        require(target.active && target.version == payload.expected) { "被冲销的事实版本已改变" }
                        require(target.id != initializer) { "账本初始化事实不能冲销" }
                        facts[target.id] = target.copy(version = eventId, position = position, active = false,
                            previousVersions = target.previousVersions.add(target.version))
                    }
                    is FactAdopt -> {
                        val from = requireNotNull(secondary) { "采纳事实必须指定第二父版本" }
                        require(payload.from == from.head) { "采纳的事实来源版本不一致" }
                        val target = requireNotNull(from.facts[payload.target]) { "第二父版本缺少被采纳的事实" }
                        require(target.version == payload.expected && facts[payload.target]?.version == payload.base) { "待合并的事实版本已改变" }
                        require(target.id != initializer) { "账本初始化事实不能被合并替换" }
                        val previous = facts[target.id]
                        facts[target.id] = if (previous == null) target else target.copy(previousVersions =
                            target.previousVersions.add(previous.version).addAll(previous.previousVersions).remove(target.version))
                    }
                    is FactRecover -> {
                        val source = requireNotNull(historical) { "找不到恢复来源版本" }
                        require(header.action == JournalAction.RESTORE && header.source == payload.from.value &&
                            source.head == payload.from && source.ledgerId == parent.ledgerId) { "事实恢复来源不一致" }
                        val target = requireNotNull(source.facts[payload.target]) { "来源版本缺少待恢复事实" }
                        require(target.active && target.version == payload.expected && target.id !in facts && target.id != initializer) { "待恢复事实已改变" }
                        facts[target.id] = target.copy(version = eventId, position = position, previousVersions = target.previousVersions.add(target.version))
                    }
                    is RevisionRestore -> {
                        require(header.action == JournalAction.RESTORE && header.source == payload.source.value) { "恢复来源与修改版本不一致" }
                    }
                    is RevisionRevert -> {
                        require(header.action == JournalAction.REVERT && header.source == payload.source.value) { "撤销来源与修改版本不一致" }
                    }
                    is RevisionMerge -> {
                        require(header.action == JournalAction.MERGE && secondary?.head == payload.source) { "合并来源与修改版本不一致" }
                    }
                    else -> {
                        require(eventId !in facts) { "事实标识重复" }
                        expectedReference(payload)?.let { expected ->
                            require(facts[expected]?.let { it.version == expected && it.active } == true ||
                                facts.values.any { it.version == expected && it.active }) { "被引用事实的版本已改变" }
                        }
                        if (payload is LedgerEventPayload.LedgerInit) {
                            require(initializer == null && parent.head == null && facts.isEmpty()) { "账本初始化事实必须位于根版本开头" }
                            initializer = eventId
                        } else require(initializer != null) { "缺少账本初始化事实" }
                        facts[eventId] = EffectiveFact(eventId, eventId, event.type, payload, position)
                    }
                }
            } catch (error: SerializationException) {
                throw FactCompileException(header.id, event.id, "事实载荷不符合事件格式")
            } catch (error: IllegalArgumentException) {
                throw FactCompileException(header.id, event.id, error.message ?: "事实校验失败")
            }
        }
        require(initializer != null) { "账本必须包含有效的初始化事实" }
        return CompiledFacts(parent.ledgerId, LedgerId(header.id), facts.build(), initializer)
    }

    private fun expectedReference(payload: LedgerEventPayload): LedgerId? = when (payload) {
        is SubscriptionEdit -> payload.expected
        is CategoryRename -> payload.expected
        is CategoryRemove -> payload.expected
        is TemplateEdit -> payload.expected
        is LedgerEventPayload.PlanRename -> payload.expected
        is LedgerEventPayload.EntitlementEnd -> payload.expected
        is LedgerEventPayload.EntitlementResume -> payload.expected
        is LedgerEventPayload.AllocationAdjust -> payload.expected
        else -> null
    }

    fun compile(ledgerId: LedgerId, head: LedgerId?, headers: List<RevisionHeader>, revisions: Sequence<JournalRevision>,
        validateVersion: ((CompiledFacts) -> Unit)? = null): CompiledFacts {
        if (head == null) {
            require(headers.isEmpty()) { "非空账本缺少活动版本头" }
            return CompiledFacts(ledgerId)
        }
        val remaining = headers.flatMap(RevisionHeader::replayDependencies).groupingBy { it }.eachCount().toMutableMap()
        val states = mutableMapOf<String, CompiledFacts>()
        var selected: CompiledFacts? = null
        val input = revisions.iterator()
        for (header in headers) {
            require(input.hasNext()) { "修改版本序列不完整" }
            val revision = input.next()
            require(revision.header == header) { "修改版本元数据与索引不一致" }
            val parent = header.parents.firstOrNull()?.let(states::getValue) ?: CompiledFacts(ledgerId)
            val second = header.parents.getOrNull(1)?.let(states::getValue)
            val historical = header.source?.takeIf { header.action == JournalAction.RESTORE }?.let(states::getValue)
            val compiled = apply(parent, revision, second, historical)
            validateVersion?.invoke(compiled)
            if (compiled.head == head) selected = compiled
            if (remaining.getOrDefault(header.id, 0) > 0) states[header.id] = compiled
            for (parentId in header.replayDependencies()) {
                val count = remaining.getValue(parentId) - 1
                if (count == 0) {
                    remaining.remove(parentId)
                    states.remove(parentId)
                } else remaining[parentId] = count
            }
        }
        require(!input.hasNext()) { "修改版本序列包含索引之外的版本" }
        return requireNotNull(selected) { "找不到所选账本版本" }
    }
}
