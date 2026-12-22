package icu.gxb.subtrace.data.eventlog

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLClassLoader
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JsonlJournalTest {
    @get:Rule val directory = TemporaryFolder(File("build/journal-tests").apply { mkdirs() })

    @Test fun documentedBackupSampleRetainsFrozenSharesAfterPriceChange() {
        val source = File("../docs/examples/ledger-v1.jsonl")
        val backup = source.inputStream().use { LedgerBackupFiles.stage(it, directory.root) }
        try {
            val ledger = backup.compiled
            assertEquals(setOf("音乐", "视频"), ledger.subscriptions.values.map { it.profile.name }.toSet())
            assertEquals(1, ledger.cash.size)
            assertEquals(0, ledger.cash.values.single().value.known.compareTo("50".toBigDecimal()))
            val costs = ledger.entitlements.keys.map { LedgerQueries(ledger).entitlementCost(it).known.stripTrailingZeros().toPlainString() }
            assertEquals(setOf("20", "30"), costs.toSet())
            assertEquals(2, ledger.entitlements.size)
        } finally {
            LedgerBackupFiles.discard(backup)
        }
    }

    @Test fun canonicalDigestsMatchFixedInteroperabilityVectors() {
        val revisionId = "0190f2a0-7c3e-7a1b-9c2d-3e4f5a6b7c81"
        val writer = "0190f2a0-7c3e-7a1b-9c2d-3e4f5a6b7c82"
        val event = FactEvent("0190f2a0-7c3e-7a1b-9c2d-3e4f5a6b7c83", "cash.pay", 1, buildJsonObject {
            put("z", JsonPrimitive("CNY"))
            put("a", JsonPrimitive("300"))
        })
        val revision = JournalRevision(RevisionHeader(revisionId, emptyList(), writer, 1,
            "2026-12-22T09:00:00+08:00", "2026-12-22", JournalAction.UPDATE, "register"), listOf(event))
        val transaction = JournalTransaction("0190f2a0-7c3e-7a1b-9c2d-3e4f5a6b7c84", null, revisionId, listOf(revision))
        assertEquals("970f62b28321a3477f97bb8242ac0d691967d9a17eaf1c1a021c9202bab806ab", revision.digest())
        assertEquals("3a9af303cd8c4265c8e7918008acc0368dfb9836259a1a92d21af672aacbfd52", transaction.digest())
    }

    @Test fun rejectsDuplicatePropertiesAndExcessiveNestingBeforeAnyTransactionIsAccepted() {
        val duplicate = File(directory.root, "duplicate.jsonl")
        val deep = File(directory.root, "deep.jsonl")
        val ledgerId = id()
        duplicate.writeText("""{"kind":"header","kind":"header","v":1,"prevHash":null,"data":{"format":1,"ledgerId":"$ledgerId"}}""" + "\n")
        val nested = "[".repeat(65) + "0" + "]".repeat(65)
        deep.writeText("""{"kind":"header","v":1,"prevHash":null,"data":{"format":1,"ledgerId":$nested}}""" + "\n")
        for (file in listOf(duplicate, deep)) {
            val error = assertThrows(JournalReadException::class.java) { JsonlJournal(file).inspect() }
            assertEquals(1L, error.line)
        }
    }

    @Test fun completeTransactionsAreReopenedWithTheirOriginalFactsAndRetryIsIdempotent() {
        val file = File(directory.root, "ledger.jsonl")
        val ledgerId = id()
        val writer = id()
        val journal = JsonlJournal(file)
        journal.initialize(JournalHeader(ledgerId))
        val first = revision(writer, 1, emptyList(), "subscription.create")
        val second = revision(writer, 2, listOf(first.header.id), "cash.pay", "entitlement.grant", "allocation.assign")
        val t1 = transaction(null, first)
        val t2 = transaction(first.header.id, second)
        journal.append(t1)
        val expected = journal.append(t2)
        val bytes = file.readBytes()

        val reopened = JsonlJournal(file)
        assertEquals(expected, reopened.inspect())
        assertEquals(ledgerId, expected.header.ledgerId)
        assertEquals(listOf(first, second), expected.revisions.map(reopened::readRevision))
        assertEquals(second.header.id, expected.head)
        assertEquals(expected, reopened.append(t2))
        assertArrayEquals(bytes, file.readBytes())
        assertThrows(IllegalArgumentException::class.java) { reopened.append(t2.copy(id = id())) }
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun incompleteTransactionKeepsOnlyPreviousCommitAndRecoveryPreservesOriginalBytes() {
        val file = File(directory.root, "ledger.jsonl")
        val journal = JsonlJournal(file)
        journal.initialize(JournalHeader(id()))
        val writer = id()
        val first = revision(writer, 1, emptyList(), "subscription.create")
        val firstState = journal.append(transaction(null, first))
        val second = revision(writer, 2, listOf(first.header.id), "cash.pay", "entitlement.grant", "allocation.assign")
        val nextTransaction = transaction(first.header.id, second)
        journal.append(nextTransaction)
        val completeBytes = file.readBytes()
        file.writeBytes(completeBytes.copyOf(completeBytes.size - 25))
        val incompleteBytes = file.readBytes()

        val recovered = JsonlJournal(file)
        val inspection = recovered.inspect()
        assertTrue(inspection.incompleteTail)
        assertEquals(first.header.id, inspection.head)
        assertEquals(listOf(first), inspection.revisions.map(recovered::readRevision))
        assertEquals(firstState.committedBytes, inspection.committedBytes)
        assertThrows(IllegalStateException::class.java) { recovered.append(nextTransaction) }
        val original = File(directory.root, "damaged.jsonl")
        file.writeBytes(incompleteBytes.copyOf().apply { this[lastIndex] = (this[lastIndex] + 1).toByte() })
        assertThrows(IllegalArgumentException::class.java) { recovered.recoverTail(inspection, original) }
        assertFalse(original.exists())
        file.writeBytes(incompleteBytes)
        assertEquals(firstState, recovered.recoverTail(inspection, original))
        assertArrayEquals(incompleteBytes, original.readBytes())
        assertEquals(second.header.id, recovered.append(nextTransaction).head)
        assertArrayEquals(completeBytes, file.readBytes())
    }

    @Test fun exhaustedFileSystemKeepsTheLastCommitAndAllowsRecovery() {
        val configured = System.getenv("SUBTRACE_JOURNAL_CAPACITY_DIR")
        assumeTrue(configured != null)
        val mount = File(requireNotNull(configured))
        val storage = Files.getFileStore(mount.toPath())
        require(storage.totalSpace in 1L..(8L * 1024 * 1024)) { "容量验收必须使用独立的小容量文件系统" }
        val limited = TemporaryFolder(mount)
        limited.create()
        try {
            val file = limited.root.resolve("ledger.jsonl")
            val journal = JsonlJournal(file)
            val writer = id()
            journal.initialize(JournalHeader(id()))
            val root = revision(writer, 1, emptyList(), "ledger.init")
            val before = journal.append(transaction(null, root))
            val categories = List(120) { index ->
                LedgerEventCodec.encode(LedgerId(id()), CategoryCreate(LedgerId(id()), "容量验收 $index"))
            }
            val next = revision(writer, 2, listOf(root.header.id)).copy(events = categories)
            val pending = transaction(root.header.id, next)
            val padding = limited.root.resolve("capacity-reservation")
            FileOutputStream(padding).use { output ->
                val buffer = ByteArray(64 * 1024)
                var reserved = storage.usableSpace - 4096
                require(reserved > 0)
                while (reserved > 0) {
                    val count = minOf(reserved, buffer.size.toLong()).toInt()
                    output.write(buffer, 0, count)
                    reserved -= count
                }
                output.fd.sync()
            }
            assertTrue(storage.usableSpace <= 4096)
            assertThrows(IOException::class.java) { journal.append(pending) }
            val damaged = JsonlJournal(file).inspect()
            assertEquals(before.head, damaged.head)
            assertTrue(damaged.incompleteTail)
            assertEquals(before.committedBytes, damaged.committedBytes)
            val bytes = file.readBytes()
            assertTrue(padding.delete())
            val original = limited.root.resolve("interrupted-original.jsonl")
            assertEquals(before, journal.recoverTail(damaged, original))
            assertArrayEquals(bytes, original.readBytes())
            assertEquals(next.header.id, journal.append(pending).head)
            assertEquals(120, LedgerBackupFiles.inspect(file).compiled.categories.size)
        } finally {
            limited.delete()
        }
    }

    @Test fun terminatedWriterLeavesOnlyItsPreviousCommitVisible() {
        val file = directory.root.resolve("interrupted-process.jsonl")
        val journal = JsonlJournal(file)
        val writer = id()
        journal.initialize(JournalHeader(id()))
        val root = revision(writer, 1, emptyList(), "ledger.init")
        val before = journal.append(transaction(null, root))
        val classpath = (requireNotNull(System.getProperty("java.class.path")).split(File.pathSeparator) +
            generateSequence(javaClass.classLoader) { it.parent }.filterIsInstance<URLClassLoader>()
                .flatMap { it.urLs.asSequence() }.filter { it.protocol == "file" }.map { File(it.toURI()).absolutePath }.toList())
            .distinct().joinToString(File.pathSeparator)
        val windows = requireNotNull(System.getProperty("os.name")).startsWith("Windows")
        val launcher = File(requireNotNull(System.getProperty("java.home")), if (windows) "bin/java.exe" else "bin/java")
        val output = directory.root.resolve("interrupted-writer.log")
        val process = ProcessBuilder(launcher.absolutePath, "-cp", classpath, InterruptedJournalWriter::class.java.name,
            file.absolutePath, writer, root.header.id).redirectErrorStream(true).redirectOutput(output).start()
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            while (file.length() == before.fileBytes && process.isAlive && System.nanoTime() < deadline) Thread.sleep(5)
            assertTrue("写入进程未开始追加：${output.readText()}", file.length() > before.fileBytes)
            assertTrue("写入进程已提前退出：${output.readText()}", process.isAlive)
            process.destroyForcibly()
            assertTrue(process.waitFor(30, TimeUnit.SECONDS))
            val reopened = JsonlJournal(file)
            val inspection = reopened.inspect()
            assertTrue(inspection.incompleteTail)
            assertEquals(before.head, inspection.head)
            assertEquals(before.committedBytes, inspection.committedBytes)
            assertEquals(before, reopened.recoverTail(inspection, directory.root.resolve("interrupted-process-original.jsonl")))
            assertEquals(0, LedgerBackupFiles.inspect(file).compiled.categories.size)
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
                process.waitFor(30, TimeUnit.SECONDS)
            }
        }
    }

    @Test fun aChangedCompleteRecordFailsWithItsLineAndDoesNotChangeFile() {
        val file = File(directory.root, "ledger.jsonl")
        val journal = JsonlJournal(file)
        journal.initialize(JournalHeader(id()))
        journal.append(transaction(null, revision(id(), 1, emptyList(), "subscription.create")))
        val original = file.readLines().toMutableList()
        original[3] = original[3].replace("服务", "新服务")
        file.writeText(original.joinToString("\n", postfix = "\n"))
        val changed = file.readBytes()

        val error = assertThrows(JournalReadException::class.java) { JsonlJournal(file).inspect() }
        assertEquals(5L, error.line)
        assertArrayEquals(changed, file.readBytes())
    }

    @Test fun unknownEventVersionsAndOversizedRecordsGiveReadOnlyDiagnostics() {
        val file = File(directory.root, "future.jsonl")
        val journal = JsonlJournal(file)
        journal.initialize(JournalHeader(id()))
        journal.append(transaction(null, revision(id(), 1, emptyList(), "subscription.create")))
        val lines = file.readLines().toMutableList()
        lines[3] = lines[3].replace("\"type\":\"subscription.create\",\"v\":1", "\"type\":\"subscription.create\",\"v\":2")
        file.writeText(lines.joinToString("\n", postfix = "\n"))
        val before = file.readBytes()
        val unsupported = assertThrows(JournalUnsupportedException::class.java) { JsonlJournal(file).inspect() }
        assertEquals(4L, unsupported.line)
        assertArrayEquals(before, file.readBytes())

        val large = File(directory.root, "oversized.jsonl")
        large.writeBytes(ByteArray(JournalLimits.LINE_BYTES + 1) { ' '.code.toByte() })
        assertEquals(1L, assertThrows(JournalReadException::class.java) { JsonlJournal(large).inspect() }.line)
    }

    @Test fun duplicateFactIdentityIsRejectedBeforeAppendingAnyFrames() {
        val file = File(directory.root, "duplicate-event.jsonl")
        val journal = JsonlJournal(file)
        journal.initialize(JournalHeader(id()))
        val writer = id()
        val root = revision(writer, 1, emptyList(), "subscription.create")
        journal.append(transaction(null, root))
        val duplicate = revision(writer, 2, listOf(root.header.id), "cash.pay").copy(events = root.events)
        val original = file.readBytes()
        assertThrows(IllegalArgumentException::class.java) { journal.append(transaction(root.header.id, duplicate)) }
        assertArrayEquals(original, file.readBytes())
    }

    @Test fun concurrentAppendsAtTheSameHeadAllowExactlyOneCommit() {
        val file = File(directory.root, "ledger.jsonl")
        val journal = JsonlJournal(file)
        journal.initialize(JournalHeader(id()))
        val writer = id()
        val root = revision(writer, 1, emptyList(), "ledger.init")
        journal.append(transaction(null, root))
        val left = transaction(root.header.id, revision(writer, 2, listOf(root.header.id), "cash.pay"))
        val right = transaction(root.header.id, revision(writer, 2, listOf(root.header.id), "cash.pay"))
        val executor = Executors.newFixedThreadPool(2)
        try {
            val outcomes = executor.invokeAll(listOf(left, right).map { transaction ->
                Callable { runCatching { JsonlJournal(file).append(transaction) }.isSuccess }
            }).map { it.get() }
            assertEquals(listOf(false, true), outcomes.sorted())
            val reopened = journal.inspect()
            assertFalse(reopened.incompleteTail)
            assertEquals(2, reopened.revisions.size)
            assertTrue(reopened.head in setOf(left.newHead, right.newHead))
        } finally {
            executor.shutdown()
        }
    }

    @Test fun importedSiblingAndMergeKeepBothParentVersionsInAnAtomicTransaction() {
        val file = File(directory.root, "ledger.jsonl")
        val journal = JsonlJournal(file)
        journal.initialize(JournalHeader(id()))
        val firstWriter = id()
        val root = revision(firstWriter, 1, emptyList(), "ledger.init")
        val current = revision(firstWriter, 2, listOf(root.header.id), "subscription.create")
        journal.append(transaction(null, root))
        journal.append(transaction(root.header.id, current))
        val sibling = revision(id(), 1, listOf(root.header.id), "plan.define")
        val merge = revision(firstWriter, 3, listOf(current.header.id, sibling.header.id), "fact.correct").let {
            it.copy(header = it.header.copy(action = JournalAction.MERGE))
        }
        val imported = journal.append(JournalTransaction(id(), current.header.id, merge.header.id, listOf(sibling, merge)))
        assertEquals(listOf(root, current, sibling, merge), imported.revisions.map(journal::readRevision))
        assertEquals(merge.header.id, JsonlJournal(file).inspect().head)
    }

    @Test fun importRejectsAnInvalidHistoricalVersionEvenWhenTheHeadCanBeCompiled() {
        val file = File(directory.root, "invalid-history.jsonl")
        val journal = JsonlJournal(file)
        val ledger = id()
        val writer = id()
        journal.initialize(JournalHeader(ledger))
        val root = revision(writer, 1, emptyList(), "ledger.init")
        journal.append(transaction(null, root))
        val subscription = LedgerId(id())
        val plan = LedgerId(id())
        val date = BusinessDate("2026-12-22")
        val invalid = revision(writer, 2, listOf(root.header.id)).copy(events = listOf(
            LedgerEventCodec.encode(LedgerId(id()), SubscriptionCreate(subscription, SubscriptionProfile("会员", date))),
            LedgerEventCodec.encode(LedgerId(id()), LedgerEventPayload.EntitlementGrant(subscription, plan, EntitlementKind.FINITE, date, BusinessDate("2027-01-22")))))
        journal.append(transaction(root.header.id, invalid))
        val fixed = revision(writer, 3, listOf(invalid.header.id)).copy(events = listOf(
            LedgerEventCodec.encode(LedgerId(id()), LedgerEventPayload.PlanDefine(subscription, plan, "月度套餐"))))
        journal.append(transaction(invalid.header.id, fixed))
        val inspection = journal.inspect()
        val head = journal.readRevisions(inspection) { revisions -> LedgerCompiler.compile(FactCompiler.compile(LedgerId(ledger),
            LedgerId(fixed.header.id), inspection.revisions.map { it.header }, revisions)) }
        assertEquals(1, head.entitlements.size)
        val error = assertThrows(FactCompileException::class.java) { LedgerBackupFiles.inspect(file) }
        assertEquals(invalid.header.id, error.revision)
    }

    private fun transaction(head: String?, revision: JournalRevision) = JournalTransaction(id(), head, revision.header.id, listOf(revision))

    private fun revision(writer: String, sequence: Long, parents: List<String>, vararg types: String) = JournalRevision(
        RevisionHeader(id(), parents, writer, sequence, "2026-12-22T09:00:00+08:00", "2026-12-22", JournalAction.UPDATE, "更新账本"),
        types.map { type -> LedgerEventCodec.encode(LedgerId(id()), payload(type)) },
    )

    private fun payload(type: String): LedgerEventPayload {
        val subscription = LedgerId(id())
        val plan = LedgerId(id())
        val date = BusinessDate("2026-12-22")
        val amount = RecordedAmount.Known(DecimalValue("300"), CurrencyCode("CNY"))
        return when (type) {
            "ledger.init" -> LedgerEventPayload.LedgerInit(CurrencyCode("CNY"), "Asia/Shanghai")
            "subscription.create" -> SubscriptionCreate(subscription, SubscriptionProfile("服务", date))
            "cash.pay" -> LedgerEventPayload.CashPay(subscription = subscription, on = date, amount = amount, source = CashSource.MANUAL)
            "entitlement.grant" -> LedgerEventPayload.EntitlementGrant(subscription, plan, EntitlementKind.FINITE, date, BusinessDate("2027-12-22"))
            "allocation.assign" -> LedgerEventPayload.AllocationAssign(LedgerId(id()), AllocationDestination(AllocationTargetKind.ENTITLEMENT, LedgerId(id())), AllocationAmount.Full)
            "plan.define" -> LedgerEventPayload.PlanDefine(subscription, plan, "套餐")
            "fact.correct" -> FactCorrect(subscription, LedgerId(id()), LedgerEventCodec.encode(LedgerId(id()), SubscriptionCreate(subscription, SubscriptionProfile("服务", date))).data)
            else -> error("未声明测试事件类型 $type")
        }
    }

    private fun id() = UUID.randomUUID().toString()
}

internal object InterruptedJournalWriter {
    @JvmStatic fun main(args: Array<String>) {
        val file = File(args[0])
        val writer = args[1]
        val parent = args[2]
        fun id() = UUID.randomUUID().toString()
        val events = List(20_000) { index ->
            LedgerEventCodec.encode(LedgerId(id()), CategoryCreate(LedgerId(id()), "中断验收 $index"))
        }
        val header = RevisionHeader(id(), listOf(parent), writer, 2, "2026-12-22T09:01:00+08:00", "2026-12-22",
            JournalAction.UPDATE, "中断验收")
        JsonlJournal(file).append(JournalTransaction(id(), parent, header.id, listOf(JournalRevision(header, events))))
    }
}
