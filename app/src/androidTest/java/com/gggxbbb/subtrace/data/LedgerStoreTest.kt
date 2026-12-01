package com.gggxbbb.subtrace.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gggxbbb.subtrace.domain.Billing
import com.gggxbbb.subtrace.domain.Bundle
import com.gggxbbb.subtrace.domain.BundlePart
import com.gggxbbb.subtrace.domain.Money
import com.gggxbbb.subtrace.domain.Payment
import com.gggxbbb.subtrace.domain.Rate
import com.gggxbbb.subtrace.domain.Subscription
import com.gggxbbb.subtrace.domain.newId
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LedgerStoreTest {
    @Test
    fun concurrentWritesAndValidationUseOneJournal() = runBlocking {
        store().use { store ->
            coroutineScope {
                launch { store.addSubscription("music", "音乐") }
                launch { store.addSubscription("video", "视频") }
            }
            val afterWrites = store.snapshot.first()
            assertEquals(setOf("music", "video"), afterWrites.state.subscriptions.keys)
            assertEquals(listOf(2L, 1L), afterWrites.history.map(Revision::sequence))
            assertEquals(listOf(afterWrites.history.last().id), afterWrites.newestRevision?.parents)
            expect<IllegalArgumentException> {
                store.update("添加付费") { it.copy(payments = mapOf("orphan" to payment("orphan", "missing"))) }
            }
            assertEquals(afterWrites, store.snapshot.first())
            store.addSubscription("storage", "存储")
            assertEquals(listOf(3L, 2L, 1L), store.history.first().map(Revision::sequence))
        }
    }

    @Test
    fun subscriptionRestoreKeepsCurrentPaymentsAndRecoversCoDeletedPayments() = runBlocking {
        store().use { store ->
            store.addSubscription("music", "音乐")
            val original = store.history.first().first()
            store.update("添加付费") {
                it.copy(payments = mapOf("first" to payment("first", "music"), "second" to payment("second", "music")))
            }
            store.update("编辑订阅") { state ->
                val renamed = state.subscriptions.getValue("music").copy(name = "会员")
                state.copy(subscriptions = mapOf(renamed.id to renamed))
            }
            val ref = RecordRef(RecordKind.SUBSCRIPTION, "music")
            val stale = store.previewRestore(original.id, ref)
            store.update("删除第一笔付费") { it.copy(payments = it.payments - "first") }
            expect<StalePreviewException> { store.restore(stale) }

            store.restore(store.previewRestore(original.id, ref))
            val settings = store.snapshot.first()
            assertEquals("音乐", settings.state.subscriptions.getValue("music").name)
            assertEquals(setOf("second"), settings.state.payments.keys)
            assertEquals(original.id, settings.newestRevision?.restoredFrom)

            store.update("删除订阅") { it.copy(subscriptions = emptyMap(), payments = emptyMap()) }
            val preview = store.previewRestore(original.id, ref)
            assertEquals(2, preview.added)
            store.restore(preview)
            val restored = store.snapshot.first()
            assertEquals("音乐", restored.state.subscriptions.getValue("music").name)
            assertEquals(setOf("second"), restored.state.payments.keys)
            assertEquals("删除订阅", restored.history[1].description)
        }
    }

    @Test
    fun bundleRestoreRelinksTheRecordedSplitsAndKeepsRateEdits() = runBlocking {
        store().use { store ->
            store.addSubscription("music", "音乐")
            store.addSubscription("video", "视频")
            val bundle = Bundle("bundle", "联合会员", Money("20", "CNY", "20"), START, START, START + 31)
            store.update("创建联合会员") { ledger ->
                val parts = ledger.subscriptions.values.map { BundlePart(it, START, START + 31, weightBase = "1") }
                Billing.saveBundle(ledger, bundle, parts)
            }
            val created = store.snapshot.first()
            val payment = created.state.payments.values.first()
            val createdRevision = requireNotNull(created.newestRevision).id
            expect<IllegalArgumentException> {
                store.previewRestore(createdRevision, RecordRef(RecordKind.PAYMENT, payment.id))
            }
            store.update("删除联合会员") { Billing.removeBundle(it, bundle.id) }
            store.update("保存汇率") { it.copy(rates = mapOf("USD" to Rate("USD", "7.2"))) }
            assertTrue(store.state.first().payments.values.all { it.bundleId == null })

            val scoped = store.previewRestore(createdRevision, RecordRef(RecordKind.BUNDLE, bundle.id))
            assertEquals(1, scoped.added)
            assertEquals(2, scoped.updated)
            store.restore(scoped)
            val recovered = store.state.first()
            assertEquals(created.state.bundles, recovered.bundles)
            assertEquals(created.state.payments, recovered.payments)
            assertEquals(mapOf("USD" to Rate("USD", "7.2")), recovered.rates)
        }
    }

    @Test
    fun backupRestoresTimelineAndProtectsDifferentHistories() = runBlocking {
        store().use { first ->
            first.addSubscription("music", "音乐")
            val old = first.exportBackup()
            first.addSubscription("video", "视频")
            val latest = first.exportBackup()

            store().use { second ->
                val fresh = second.previewImport(second.parseBackup(old))
                assertEquals(ImportKind.FRESH, fresh.kind)
                second.applyImport(fresh)
                val newer = second.previewImport(second.parseBackup(latest))
                assertEquals(ImportKind.NEWER, newer.kind)
                second.applyImport(newer)
                assertEquals(first.snapshot.first(), second.snapshot.first())
                assertEquals(ImportKind.CURRENT, second.previewImport(second.parseBackup(latest)).kind)

                val older = second.previewImport(second.parseBackup(old))
                assertEquals(ImportKind.OLDER, older.kind)
                assertFalse(older.requiresSafetyBackup)
                second.applyImport(older)
                val afterOlder = second.snapshot.first()
                assertEquals(setOf("music"), afterOlder.state.subscriptions.keys)
                assertEquals(3, afterOlder.history.size)
                assertEquals(RevisionAction.RESTORE_BACKUP, afterOlder.newestRevision?.action)
                assertNotEquals(first.history.first().first().actorId, afterOlder.newestRevision?.actorId)
                assertEquals(1L, afterOlder.newestRevision?.sequence)
                assertEquals(3, second.parseBackup(second.exportBackup()).revisionCount)

                val divergent = first.previewImport(first.parseBackup(second.exportBackup()))
                assertEquals(ImportKind.NEWER, divergent.kind)
                first.addSubscription("book", "电子书")
                expect<StalePreviewException> { first.applyImport(divergent) }
                val incoming = first.previewImport(first.parseBackup(second.exportBackup()))
                assertEquals(ImportKind.DIFFERENT, incoming.kind)
                expect<IllegalStateException> { first.applyImport(incoming, safetyBackupSaved = true) }
                val safety = first.exportSafetyBackup(incoming)
                expect<IllegalStateException> { first.applyImport(incoming) }
                assertEquals(3, first.parseBackup(safety).revisionCount)
                first.applyImport(incoming, safetyBackupSaved = true)
                assertEquals(second.snapshot.first(), first.snapshot.first())
                first.addSubscription("game", "游戏")
                val newHead = first.history.first().first()
                assertNotEquals(afterOlder.history.last().actorId, newHead.actorId)
                assertEquals(1L, newHead.sequence)
            }
            val prior = first.snapshot.first()
            expect<IllegalArgumentException> { first.parseBackup(latest.replaceFirst("\"format\":1", "\"format\":9")) }
            assertEquals(prior, first.snapshot.first())
        }
    }

    @Test
    fun importRejectsAnInvalidHeadAndConflictingRevisionIdentities() = runBlocking {
        store().use { store ->
            store.addSubscription("music", "音乐")
            val snapshot = store.snapshot.first()
            val archive = ledgerJson.decodeFromString<BackupArchive>(store.exportBackup())
            val revision = archive.revisions.single()
            expect<IllegalArgumentException> {
                store.parseBackup(ledgerJson.encodeToString(archive.copy(headId = null)))
            }

            val differentContents = archive.copy(
                datasetId = newId(),
                revisions = listOf(revision.copy(description = "修改了同一版本的内容")),
            )
            expect<IllegalArgumentException> {
                store.previewImport(store.parseBackup(ledgerJson.encodeToString(differentContents)))
            }

            val differentId = newId()
            val differentSequence = archive.copy(headId = differentId, revisions = listOf(revision.copy(id = differentId)))
            expect<IllegalArgumentException> {
                store.previewImport(store.parseBackup(ledgerJson.encodeToString(differentSequence)))
            }
            assertEquals(snapshot, store.snapshot.first())
        }
    }

    private fun store(): LedgerStore {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return LedgerStore(Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build(), newId())
    }

    private suspend fun LedgerStore.addSubscription(id: String, name: String) {
        update("添加订阅") { it.copy(subscriptions = it.subscriptions + (id to Subscription(id, name, startDay = START))) }
    }

    private inline fun <reified T : Throwable> expect(operation: () -> Unit) {
        try {
            operation()
        } catch (error: Throwable) {
            if (error is T) return
            throw error
        }
        fail("应当抛出 ${T::class.simpleName}")
    }

    private fun payment(id: String, subscriptionId: String) = Payment(
        id, subscriptionId, START, START, START + 31, Money("12", "CNY", "12"),
    )

    companion object {
        private const val START = 20_700L
    }
}
