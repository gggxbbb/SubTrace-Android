package icu.gxb.subtrace.data.eventlog

import java.security.MessageDigest
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.JsonPrimitive

@Serializable
internal data class FactEvent(
    val id: String,
    val type: String,
    val v: Int,
    val data: JsonObject,
)

@Serializable
internal enum class JournalAction { UPDATE, RESTORE, REVERT, MERGE }

@Serializable
internal data class RevisionHeader(
    val id: String,
    val parents: List<String>,
    val writerId: String,
    val sequence: Long,
    val recordedAt: String,
    val businessDate: String,
    val action: JournalAction,
    val description: String,
    val source: String? = null,
)

internal fun RevisionHeader.replayDependencies(): List<String> = (parents + listOfNotNull(source.takeIf { action == JournalAction.RESTORE })).distinct()

@Serializable
internal data class JournalRevision(val header: RevisionHeader, val events: List<FactEvent>)

@Serializable
internal data class JournalTransaction(
    val id: String,
    val expectedHead: String?,
    val newHead: String,
    val revisions: List<JournalRevision>,
)

@Serializable
internal data class JournalHeader(val ledgerId: String, val format: Int = 1)

@Serializable
internal data class JournalFrame(val kind: String, val v: Int, val prevHash: String?, val data: JsonObject)

@Serializable
internal data class TransactionBegin(val id: String, val expectedHead: String?, val frames: Int)

@Serializable
internal data class RevisionFrame(val header: RevisionHeader, val eventCount: Int, val digest: String)

@Serializable
internal data class EventFrame(val transactionId: String, val revisionId: String, val event: FactEvent)

@Serializable
internal data class TransactionCommit(val id: String, val frames: Int, val digest: String, val newHead: String)

internal object JournalLimits {
    const val FILE_BYTES = 512L * 1024 * 1024
    const val LINE_BYTES = 1024 * 1024
    const val JSON_DEPTH = 64
    const val TRANSACTION_FRAMES = 100_000
    const val EVENTS = 500_000
}

internal val journalJson = Json { encodeDefaults = true }

private fun JsonElement.canonical(): JsonElement = when (this) {
    is JsonObject -> JsonObject(entries.sortedBy { it.key }.associate { it.key to it.value.canonical() })
    is JsonArray -> JsonArray(map(JsonElement::canonical))
    else -> this
}

private fun JsonElement.requireBoundedDepth(depth: Int = 0) {
    when (this) {
        is JsonObject -> {
            require(depth < JournalLimits.JSON_DEPTH) { "JSONL 嵌套深度超出上限" }
            values.forEach { it.requireBoundedDepth(depth + 1) }
        }
        is JsonArray -> {
            require(depth < JournalLimits.JSON_DEPTH) { "JSONL 嵌套深度超出上限" }
            forEach { it.requireBoundedDepth(depth + 1) }
        }
        else -> Unit
    }
}

internal fun JsonElement.canonicalBytes(): ByteArray {
    requireBoundedDepth()
    return journalJson.encodeToString(JsonElement.serializer(), canonical()).encodeToByteArray()
}

private fun ByteArray.hex(): String = joinToString("") {
    (it.toInt() and 0xff).toString(16).padStart(2, '0')
}

internal fun ByteArray.sha256(): String = MessageDigest.getInstance("SHA-256").digest(this).hex()

private fun MessageDigest.line(value: JsonElement) {
    update(value.canonicalBytes())
    update('\n'.code.toByte())
}

internal class RevisionDigest(header: RevisionHeader) {
    private val digest = MessageDigest.getInstance("SHA-256").also {
        it.line(journalJson.encodeToJsonElement(header))
    }

    fun add(event: FactEvent) { digest.line(journalJson.encodeToJsonElement(event)) }

    fun finish(): String = digest.digest().hex()
}

internal fun JournalRevision.digest(): String = RevisionDigest(header).also { digest -> events.forEach(digest::add) }.finish()

@Serializable
private data class TransactionDigestHeader(val id: String, val expectedHead: String?, val newHead: String)

internal fun transactionDigest(id: String, expectedHead: String?, newHead: String, revisions: List<String>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.line(journalJson.encodeToJsonElement(TransactionDigestHeader(id, expectedHead, newHead)))
    for (revision in revisions) {
        digest.update(revision.encodeToByteArray())
        digest.update('\n'.code.toByte())
    }
    return digest.digest().hex()
}

internal fun JournalTransaction.digest(): String = transactionDigest(id, expectedHead, newHead, revisions.map(JournalRevision::digest))

internal data class VerifiedRevision(val header: RevisionHeader, val eventIds: List<String>, val digest: String)

internal data class VerifiedTransaction(
    val id: String,
    val expectedHead: String?,
    val newHead: String,
    val revisions: List<VerifiedRevision>,
    val digest: String,
)

internal fun JournalTransaction.verifyContent(): VerifiedTransaction {
    val verified = revisions.map { revision ->
        revision.events.forEach(LedgerEventCodec::decode)
        VerifiedRevision(revision.header, revision.events.map(FactEvent::id), revision.digest())
    }
    return VerifiedTransaction(id, expectedHead, newHead, verified, transactionDigest(id, expectedHead, newHead, verified.map(VerifiedRevision::digest)))
}

private val eventTypePattern = Regex("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+")

internal fun FactEvent.validateEnvelope() {
    requireJournalId(id)
    require(v > 0 && eventTypePattern.matches(type)) { "事件类型或版本无效" }
    data.requireBoundedText(type)
}

private fun JsonElement.requireBoundedText(eventType: String, key: String = "", depth: Int = 0) {
    when (this) {
        is JsonObject -> {
            require(depth < JournalLimits.JSON_DEPTH) { "JSONL 嵌套深度超出上限" }
            for ((name, value) in this) {
                require(name.length <= 65_536) { "字段名称长度超出上限" }
                value.requireBoundedText(eventType, name, depth + 1)
            }
        }
        is JsonArray -> {
            require(depth < JournalLimits.JSON_DEPTH) { "JSONL 嵌套深度超出上限" }
            for (value in this) value.requireBoundedText(eventType, key, depth + 1)
        }
        is JsonPrimitive -> if (isString) {
            val maximum = if (eventType == "icon.define" && key == "argbZlib") 88_000 else 65_536
            require(content.length <= maximum && content.encodeToByteArray().size <= maximum) { "字段内容长度超出上限" }
        }
    }
}

internal fun requireJournalId(value: String) {
    require(value.length == 36 && uuidPattern.matches(value)) { "标识格式无效" }
    require(UUID.fromString(value).toString() == value) { "标识格式无效" }
}

private val uuidPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

internal class JournalGraph(private val ledger: JournalHeader) {
    private val revisions = linkedMapOf<String, RevisionHeader>()
    private val eventIds = mutableSetOf<String>()
    private val writerSequences = mutableMapOf<String, Long>()
    private val transactionDigests = mutableMapOf<String, String>()
    var head: String? = null
        private set

    init {
        requireJournalId(ledger.ledgerId)
        if (ledger.format != 1) throw UnsupportedJournalFormat("账本文件格式不受支持：${ledger.format}")
    }

    fun previouslyCommitted(transaction: VerifiedTransaction): Boolean {
        val prior = transactionDigests[transaction.id] ?: return false
        require(prior == transaction.digest) { "相同事务标识对应不同内容" }
        return true
    }

    fun apply(transaction: VerifiedTransaction) {
        if (previouslyCommitted(transaction)) return
        requireJournalId(transaction.id)
        require(transaction.expectedHead == head) { "事务基准版本已变更" }
        require(transaction.revisions.isNotEmpty()) { "事务中没有修改版本" }
        val frameCount = transaction.revisions.sumOf { 1L + it.eventIds.size }
        require(frameCount <= JournalLimits.TRANSACTION_FRAMES) { "事务记录数超出上限" }
        val added = linkedMapOf<String, RevisionHeader>()
        val addedEvents = mutableSetOf<String>()
        val updatedSequences = mutableMapOf<String, Long>()
        for (revision in transaction.revisions) {
            val header = revision.header
            requireJournalId(header.id)
            requireJournalId(header.writerId)
            require(header.id !in revisions && header.id !in added) { "修改版本标识重复" }
            require(header.parents.distinct().size == header.parents.size) { "修改版本存在重复父版本" }
            require(header.parents.all { it in revisions || it in added }) { "找不到修改版本的父版本" }
            if (header.parents.isEmpty()) {
                require(revisions.isEmpty() && added.isEmpty() && header.action != JournalAction.MERGE) { "账本只能有一个根版本" }
            } else {
                require(header.parents.size == if (header.action == JournalAction.MERGE) 2 else 1) { "修改版本的父版本数量无效" }
            }
            require(header.sequence > 0 && header.sequence == Math.incrementExact(updatedSequences[header.writerId]
                ?: writerSequences[header.writerId] ?: 0L)) { "写入者版本序号无效" }
            OffsetDateTime.parse(header.recordedAt)
            LocalDate.parse(header.businessDate)
            require(header.description.isNotBlank() && header.description.length <= 65_536) { "操作说明无效" }
            val source = header.source
            require(source == null || source in revisions || source in added) { "找不到历史操作的来源版本" }
            when (header.action) {
                JournalAction.RESTORE, JournalAction.REVERT -> require(source != null) { "历史操作缺少来源版本" }
                JournalAction.UPDATE, JournalAction.MERGE -> require(source == null) { "修改版本的来源字段无效" }
            }
            require(revision.eventIds.isNotEmpty()) { "修改版本没有事件" }
            for (eventId in revision.eventIds) {
                require(eventId !in eventIds && addedEvents.add(eventId)) { "事件标识重复" }
                require(eventIds.size + addedEvents.size <= JournalLimits.EVENTS) { "事件数量超出上限" }
            }
            added[header.id] = header
            updatedSequences[header.writerId] = header.sequence
        }
        require(transaction.newHead in added) { "事务活动版本头无效" }
        if (head != null) {
            val pending = ArrayDeque<String>()
            val visited = mutableSetOf<String>()
            pending.add(transaction.newHead)
            while (pending.isNotEmpty()) {
                val id = pending.removeLast()
                if (visited.add(id) && id != head) {
                    pending.addAll((added[id] ?: revisions.getValue(id)).parents)
                }
            }
            require(head in visited) { "事务活动版本头必须继承当前版本" }
        }
        revisions.putAll(added)
        eventIds.addAll(addedEvents)
        writerSequences.putAll(updatedSequences)
        transactionDigests[transaction.id] = transaction.digest
        head = transaction.newHead
    }
}
