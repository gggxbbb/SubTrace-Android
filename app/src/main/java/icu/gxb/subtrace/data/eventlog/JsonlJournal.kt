package icu.gxb.subtrace.data.eventlog

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.core.StreamReadConstraints
import com.fasterxml.jackson.core.StreamReadFeature
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.nio.file.StandardCopyOption
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

internal open class JournalReadException(val line: Long, message: String, cause: Throwable? = null) :
    IOException("账本第 $line 行：$message", cause)

internal class JournalUnsupportedException(line: Long, message: String) : JournalReadException(line, message)

internal class UnsupportedJournalFormat(message: String) : IllegalArgumentException(message)

internal data class JournalInspection(
    val header: JournalHeader,
    val head: String?,
    val revisions: PersistentList<RevisionLocation>,
    val committedBytes: Long,
    val fileBytes: Long,
    val lastCommittedHash: String,
    val incompleteTail: Boolean,
    val tailFingerprint: String? = null,
)

internal data class RevisionLocation(
    val header: RevisionHeader,
    val eventCount: Int,
    val digest: String,
    val transactionId: String,
    val byteOffset: Long,
    val previousHash: String,
)

private data class ScanResult(val inspection: JournalInspection, val graph: JournalGraph)

private data class FileStamp(val size: Long, val modified: FileTime, val key: Any?)

private data class CachedScan(val stamp: FileStamp, val result: ScanResult)

private data class JournalLine(val bytes: ByteArray, val complete: Boolean)

private val frameParser = JsonFactory.builder()
    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(JournalLimits.JSON_DEPTH)
        .maxStringLength(JournalLimits.LINE_BYTES).maxNameLength(JournalLimits.LINE_BYTES).build())
    .build()

private fun decodeFrame(bytes: ByteArray): JournalFrame {
    val text = bytes.decodeToString(throwOnInvalidSequence = true)
    frameParser.createParser(text).use { parser ->
        while (parser.nextToken() != null) {
            // 读取全部 token，让库检查嵌套深度和重复属性。
        }
    }
    return journalJson.decodeFromString(text)
}

private class PendingRevision(val location: RevisionLocation) {
    private val digest = RevisionDigest(location.header)
    val eventIds = mutableListOf<String>()

    fun add(event: FactEvent) {
        LedgerEventCodec.decode(event)
        require(eventIds.size < location.eventCount) { "修改版本的事件数超出声明" }
        eventIds.add(event.id)
        digest.add(event)
    }

    fun finish(): VerifiedRevision {
        require(eventIds.size == location.eventCount) { "修改版本的事件数量不一致" }
        require(digest.finish() == location.digest) { "修改版本内容摘要不一致" }
        return VerifiedRevision(location.header, eventIds, location.digest)
    }
}

private class PendingTransaction(val begin: TransactionBegin) {
    private val revisions = mutableListOf<VerifiedRevision>()
    val locations = mutableListOf<RevisionLocation>()
    private var revision: PendingRevision? = null
    private var frames = 0

    init {
        requireJournalId(begin.id)
        require(begin.frames in 1..JournalLimits.TRANSACTION_FRAMES) { "事务声明的记录数无效" }
    }

    fun addRevision(frame: RevisionFrame, offset: Long, previousHash: String) {
        countFrame()
        revision?.let { revisions.add(it.finish()) }
        require(frame.eventCount in 1 until JournalLimits.TRANSACTION_FRAMES) { "修改版本声明的事件数无效" }
        val location = RevisionLocation(frame.header, frame.eventCount, frame.digest, begin.id, offset, previousHash)
        locations.add(location)
        revision = PendingRevision(location)
    }

    fun addEvent(frame: EventFrame) {
        countFrame()
        val current = requireNotNull(revision) { "事件缺少修改版本" }
        require(frame.transactionId == begin.id && frame.revisionId == current.location.header.id) { "事件所属事务或版本不一致" }
        current.add(frame.event)
    }

    fun commit(commit: TransactionCommit): VerifiedTransaction {
        require(commit.id == begin.id && commit.frames == frames && begin.frames == frames) { "事务提交的标识或记录数量不一致" }
        revisions.add(requireNotNull(revision) { "事务中没有修改版本" }.finish())
        val digest = transactionDigest(begin.id, begin.expectedHead, commit.newHead, revisions.map(VerifiedRevision::digest))
        require(digest == commit.digest) { "事务内容摘要不一致" }
        return VerifiedTransaction(begin.id, begin.expectedHead, commit.newHead, revisions, digest)
    }

    private fun countFrame() {
        frames++
        require(frames <= begin.frames) { "事务记录数超出声明" }
    }
}

/** 本模块负责物理文件与版本身份。领域编译器校验事件语义并提交已经通过预览的事件。 */
internal class JsonlJournal(private val file: File) {
    private val processLock = pathLocks.computeIfAbsent(file.canonicalPath) { Any() }
    private val lockFile = File(file.absoluteFile.parentFile, ".${file.name}.lock")
    private var cached: CachedScan? = null

    fun initialize(header: JournalHeader): JournalInspection = synchronized(processLock) {
        JournalGraph(header)
        val parent = requireNotNull(file.absoluteFile.parentFile)
        check(parent.isDirectory || parent.mkdirs()) { "无法创建账本目录" }
        withPathLock {
            check(!file.exists()) { "账本文件已经存在" }
            val stage = Files.createTempFile(parent.toPath(), ".${file.name}-", ".pending")
            try {
                FileChannel.open(stage, StandardOpenOption.WRITE).use { channel ->
                    val bytes = encodeFrame("header", null, journalJson.encodeToJsonElement(header).jsonObject)
                    channel.writeAll(bytes)
                    channel.force(true)
                }
                Files.move(stage, file.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } finally {
                Files.deleteIfExists(stage)
            }
        }
        inspect()
    }

    fun inspect(): JournalInspection = withFile(write = false) { channel ->
        scan(channel).also { cached = CachedScan(stamp(), it) }.inspection
    }

    fun append(transaction: JournalTransaction): JournalInspection = withFile(write = true) { channel ->
        val currentStamp = stamp()
        val scanned = cached?.takeIf { it.stamp == currentStamp && channel.matchesCommittedTail(it.result.inspection) }?.result
            ?: scan(channel)
        val before = scanned.inspection
        check(!before.incompleteTail) { "账本存在未提交的尾部事务，请先恢复" }
        val verified = transaction.verifyContent()
        if (scanned.graph.previouslyCommitted(verified)) {
            channel.force(true)
            return@withFile before
        }
        // 图索引会增长。如果随后写入失败，下一次读取从文件重新建立索引。
        cached = null
        scanned.graph.apply(verified)
        var total = before.fileBytes
        var finalHash = before.lastCommittedHash
        val appended = mutableListOf<RevisionLocation>()
        transaction.writeFrames(finalHash, verified) { frame, revision ->
            if (revision != null) appended.add(RevisionLocation(revision.header, revision.eventCount,
                revision.digest, transaction.id, total, finalHash))
            total = Math.addExact(total, frame.size.toLong())
            require(total <= JournalLimits.FILE_BYTES) { "账本文件大小超出上限" }
            finalHash = frame.sha256()
        }
        channel.position(before.fileBytes)
        transaction.writeFrames(before.lastCommittedHash, verified) { bytes, _ -> channel.writeAll(bytes) }
        channel.force(true)
        JournalInspection(before.header, scanned.graph.head, before.revisions.addAll(appended), total, total, finalHash, false)
            .also { cached = CachedScan(stamp(), ScanResult(it, scanned.graph)) }
    }

    /** 按已校验的版本位置读取事件，不需要重放前面的修改历史。 */
    fun readRevision(location: RevisionLocation): JournalRevision = withFile(write = false) { channel -> readRevision(channel, location) }

    fun <T> readRevisions(inspection: JournalInspection, consume: (Sequence<JournalRevision>) -> T): T = withFile(write = false) { channel ->
        require(channel.size() == inspection.fileBytes) { "账本文件已变更" }
        consume(inspection.revisions.asSequence().map { readRevision(channel, it) })
    }

    /** 固定一个已校验的提交边界并原样流式复制。 */
    fun exportTo(output: OutputStream): JournalInspection = withFile(write = false) { channel ->
        val inspection = scan(channel).inspection
        require(!inspection.incompleteTail) { "请先恢复账本尾部，再导出完整备份" }
        channel.position(0)
        val input = BufferedInputStream(Channels.newInputStream(channel))
        var remaining = inspection.committedBytes
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count < 0) throw IOException("导出期间账本文件截断")
            output.write(buffer, 0, count)
            remaining -= count
        }
        output.flush()
        inspection
    }

    fun replaceWith(expected: JournalInspection, backup: EventBackup): JournalInspection = synchronized(processLock) {
        withPathLock {
            val current = RandomAccessFile(file, "r").use { scan(it.channel).inspection }
            check(current == expected) { "账本版本已更新，请重新导入预览" }
            val stage = Files.createTempFile(requireNotNull(file.absoluteFile.parentFile).toPath(), ".${file.name}-", ".pending")
            try {
                FileChannel.open(stage, StandardOpenOption.WRITE).use { output ->
                    FileChannel.open(backup.file.toPath(), StandardOpenOption.READ).use { input ->
                        val buffer = ByteBuffer.allocate(64 * 1024)
                        var bytes = 0L
                        while (input.read(buffer) >= 0) {
                            buffer.flip()
                            bytes += buffer.remaining().toLong()
                            require(bytes <= JournalLimits.FILE_BYTES) { "备份文件超出容量限制" }
                            while (buffer.hasRemaining()) output.write(buffer)
                            buffer.clear()
                        }
                    }
                    output.force(true)
                }
                val verified = FileChannel.open(stage, StandardOpenOption.READ).use { scan(it).inspection }
                require(verified == backup.inspection && !verified.incompleteTail) { "备份在原子切换前的验证结果已改变" }
                Files.move(stage, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                cached = null
                verified
            } finally {
                Files.deleteIfExists(stage)
            }
        }
    }

    private fun readRevision(channel: FileChannel, location: RevisionLocation): JournalRevision {
        channel.position(location.byteOffset)
        val input = JournalLineReader(Channels.newInputStream(channel))
        var previousHash = location.previousHash
        fun nextFrame(): JournalFrame {
            val line = input.readLine(0) ?: throw IOException("修改版本记录不完整")
            require(line.complete) { "修改版本记录不完整" }
            val frame = decodeFrame(line.bytes)
            require(frame.v == 1 && frame.prevHash == previousHash) { "修改版本记录哈希链不一致" }
            previousHash = line.bytes.sha256()
            return frame
        }
        val first = nextFrame()
        require(first.kind == "revision") { "修改版本位置无效" }
        val revision = journalJson.decodeFromJsonElement<RevisionFrame>(first.data)
        require(revision.header == location.header && revision.digest == location.digest &&
            revision.eventCount == location.eventCount) { "修改版本已改变" }
        val events = buildList {
            repeat(location.eventCount) {
                val frame = nextFrame()
                require(frame.kind == "event") { "修改版本的事件记录不完整" }
                val event = journalJson.decodeFromJsonElement<EventFrame>(frame.data)
                require(event.revisionId == revision.header.id && event.transactionId == location.transactionId) { "事件所属事务或版本不一致" }
                add(event.event)
            }
        }
        return JournalRevision(revision.header, events).also { require(it.digest() == location.digest) { "修改版本内容摘要不一致" } }
    }

    /** 将明确未提交的尾部移除前，完整保留原始文件。 */
    fun recoverTail(expected: JournalInspection, originalCopy: File): JournalInspection = withFile(write = true) { channel ->
        cached = null
        val current = scan(channel).inspection
        require(expected.incompleteTail && current == expected) { "账本已改变，请重新检查恢复范围" }
        require(file.canonicalFile != originalCopy.canonicalFile) { "原始副本需要不同文件名" }
        val copiedDigest = MessageDigest.getInstance("SHA-256")
        FileChannel.open(originalCopy.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { backup ->
            channel.position(0)
            val buffer = ByteBuffer.allocate(64 * 1024)
            while (channel.read(buffer) != -1) {
                buffer.flip()
                copiedDigest.update(buffer.asReadOnlyBuffer())
                while (buffer.hasRemaining()) backup.write(buffer)
                buffer.clear()
            }
            backup.force(true)
            require(backup.size() == current.fileBytes) { "原始账本副本不完整" }
        }
        val readBackDigest = MessageDigest.getInstance("SHA-256")
        originalCopy.inputStream().buffered().use { input ->
            val bytes = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(bytes)
                if (count == -1) break
                readBackDigest.update(bytes, 0, count)
            }
        }
        require(MessageDigest.isEqual(copiedDigest.digest(), readBackDigest.digest())) { "原始账本副本校验失败" }
        channel.truncate(current.committedBytes)
        channel.force(true)
        scan(channel).also { cached = CachedScan(stamp(), it) }.inspection
    }

    private fun stamp(): FileStamp {
        val attributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        return FileStamp(attributes.size(), attributes.lastModifiedTime(), attributes.fileKey())
    }

    private fun FileChannel.matchesCommittedTail(inspection: JournalInspection): Boolean {
        if (inspection.incompleteTail || size() != inspection.committedBytes) return false
        val length = minOf(size(), JournalLimits.LINE_BYTES.toLong()).toInt()
        if (length == 0) return false
        var count = minOf(length, 4096)
        while (true) {
            val bytes = ByteBuffer.allocate(count)
            position(size() - count)
            while (bytes.hasRemaining()) if (read(bytes) <= 0) return false
            val data = bytes.array()
            if (data.last() != '\n'.code.toByte()) return false
            val previous = (data.lastIndex - 1 downTo 0).firstOrNull { data[it] == '\n'.code.toByte() }
            if (previous != null || count.toLong() == size()) {
                return data.copyOfRange((previous ?: -1) + 1, data.size).sha256() == inspection.lastCommittedHash
            }
            if (count == length) return false
            count = minOf(count * 2, length)
        }
    }

    private fun <T> withFile(write: Boolean, operation: (FileChannel) -> T): T = synchronized(processLock) {
        withPathLock {
            check(file.isFile) { "找不到账本文件" }
            RandomAccessFile(file, if (write) "rw" else "r").use { access -> operation(access.channel) }
        }
    }

    private fun <T> withPathLock(operation: () -> T): T =
        FileChannel.open(lockFile.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { lock ->
            lock.lock().use { operation() }
        }

    private fun scan(channel: FileChannel): ScanResult {
        val size = channel.size()
        if (size > JournalLimits.FILE_BYTES) throw JournalReadException(1, "账本文件大小超出上限")
        channel.position(0)
        val input = JournalLineReader(Channels.newInputStream(channel))
        var offset = 0L
        var line = 1L
        var previousHash: String? = null
        var committedHash: String? = null
        var committedBytes = 0L
        var header: JournalHeader? = null
        var graph: JournalGraph? = null
        var pending: PendingTransaction? = null
        val locations = persistentListOf<RevisionLocation>().builder()
        var partialLine = false
        var tailFingerprint: String? = null
        while (true) {
            val raw = input.readLine(line) ?: break
            if (!raw.complete) {
                partialLine = true
                tailFingerprint = (previousHash.orEmpty().encodeToByteArray() + raw.bytes).sha256()
                break
            }
            val lineOffset = offset
            offset += raw.bytes.size
            try {
                val frame = decodeFrame(raw.bytes)
                if (frame.v != 1) throw UnsupportedJournalFormat("文件帧格式不受支持：${frame.v}")
                require(frame.prevHash == previousHash) { "文件哈希链不一致" }
                val previousFrameHash = previousHash
                previousHash = raw.bytes.sha256()
                if (header == null) {
                    require(frame.kind == "header") { "缺少账本文件头" }
                    header = journalJson.decodeFromJsonElement<JournalHeader>(frame.data)
                    graph = JournalGraph(header)
                    committedBytes = offset
                    committedHash = previousHash
                } else {
                    val currentGraph = checkNotNull(graph)
                    when (frame.kind) {
                        "txn.begin" -> {
                            require(pending == null) { "上一个事务尚未提交" }
                            pending = PendingTransaction(journalJson.decodeFromJsonElement(frame.data))
                        }
                        "revision" -> requireNotNull(pending) { "修改版本缺少事务" }
                            .addRevision(journalJson.decodeFromJsonElement(frame.data), lineOffset, checkNotNull(previousFrameHash))
                        "event" -> requireNotNull(pending) { "事件缺少事务" }
                            .addEvent(journalJson.decodeFromJsonElement(frame.data))
                        "txn.commit" -> {
                            val completed = requireNotNull(pending) { "提交帧缺少事务" }
                            val transaction = completed.commit(journalJson.decodeFromJsonElement(frame.data))
                            require(!currentGraph.previouslyCommitted(transaction)) { "文件中含有重复提交的事务" }
                            currentGraph.apply(transaction)
                            locations.addAll(completed.locations)
                            pending = null
                            committedBytes = offset
                            committedHash = previousHash
                        }
                        else -> throw UnsupportedJournalFormat("不支持的文件帧类型")
                    }
                }
            } catch (error: UnsupportedLedgerEvent) {
                throw JournalUnsupportedException(line, checkNotNull(error.message))
            } catch (error: UnsupportedJournalFormat) {
                throw JournalUnsupportedException(line, checkNotNull(error.message))
            } catch (error: SerializationException) {
                throw JournalReadException(line, "JSONL 记录不符合格式规范")
            } catch (error: JsonProcessingException) {
                val column = error.location?.columnNr
                throw JournalReadException(line, if (column != null) "JSONL 格式或资源限制无效（第 $column 列）" else "JSONL 格式或资源限制无效")
            } catch (error: IllegalArgumentException) {
                throw JournalReadException(line, error.message ?: "账本记录无效", error)
            } catch (error: java.time.DateTimeException) {
                throw JournalReadException(line, "修改版本日期无效")
            } catch (error: ArithmeticException) {
                throw JournalReadException(line, "账本记录数值超出范围", error)
            } catch (error: java.nio.charset.CharacterCodingException) {
                throw JournalReadException(line, "JSONL 编码无效", error)
            }
            line++
        }
        val verifiedHeader = header ?: throw JournalReadException(1, "账本文件头缺失或未完整写入")
        val verifiedGraph = checkNotNull(graph)
        if (!partialLine && pending != null) tailFingerprint = previousHash
        return ScanResult(JournalInspection(verifiedHeader, verifiedGraph.head, locations.build(),
            committedBytes, size, checkNotNull(committedHash), partialLine || pending != null, tailFingerprint), verifiedGraph)
    }

    private companion object {
        val pathLocks = ConcurrentHashMap<String, Any>()
    }
}

private class JournalLineReader(private val input: java.io.InputStream) {
    private val buffer = ByteArray(64 * 1024)
    private var position = 0
    private var limit = 0

    fun readLine(line: Long): JournalLine? {
        if (limit < 0) return null
        val bytes = ByteArrayOutputStream()
        while (true) {
            if (position == limit) {
                limit = input.read(buffer)
                position = 0
                if (limit < 0) return if (bytes.size() == 0) null else JournalLine(bytes.toByteArray(), false)
            }
            val start = position
            while (position < limit && buffer[position] != '\n'.code.toByte()) position++
            val complete = position < limit
            if (complete) position++
            val count = position - start
            if (bytes.size() + count > JournalLimits.LINE_BYTES) throw JournalReadException(line, "JSONL 单行大小超出上限")
            bytes.write(buffer, start, count)
            if (complete) return JournalLine(bytes.toByteArray(), true)
        }
    }
}

private fun encodeFrame(kind: String, previousHash: String?, data: JsonObject): ByteArray {
    val frame = JournalFrame(kind, 1, previousHash, data)
    val element = journalJson.encodeToJsonElement(JournalFrame.serializer(), frame)
    val bytes = element.canonicalBytes() + byteArrayOf('\n'.code.toByte())
    require(bytes.size <= JournalLimits.LINE_BYTES) { "JSONL 单行大小超出上限" }
    return bytes
}

private fun JournalTransaction.writeFrames(previousHash: String, verified: VerifiedTransaction, output: (ByteArray, RevisionFrame?) -> Unit) {
    var hash = previousHash
    fun frame(kind: String, data: JsonObject, revision: RevisionFrame? = null) {
        val bytes = encodeFrame(kind, hash, data)
        output(bytes, revision)
        hash = bytes.sha256()
    }
    val frames = revisions.sumOf { 1 + it.events.size }
    frame("txn.begin", journalJson.encodeToJsonElement(TransactionBegin(id, expectedHead, frames)).jsonObject)
    for ((index, revision) in revisions.withIndex()) {
        val metadata = RevisionFrame(revision.header, revision.events.size, verified.revisions[index].digest)
        frame("revision", journalJson.encodeToJsonElement(metadata).jsonObject, metadata)
        for (event in revision.events) {
            frame("event", journalJson.encodeToJsonElement(EventFrame(id, revision.header.id, event)).jsonObject)
        }
    }
    frame("txn.commit", journalJson.encodeToJsonElement(TransactionCommit(id, frames, verified.digest, newHead)).jsonObject)
}

private fun FileChannel.writeAll(bytes: ByteArray) {
    val buffer = ByteBuffer.wrap(bytes)
    while (buffer.hasRemaining()) write(buffer)
}
