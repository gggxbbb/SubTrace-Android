package icu.gxb.subtrace.data

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.data.eventlog.BillingPeriod
import icu.gxb.subtrace.data.eventlog.CurrencyCode
import icu.gxb.subtrace.data.eventlog.DecimalValue
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.PeriodUnit
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundlePart
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.StartupPage
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

@RunWith(AndroidJUnit4::class)
class LedgerStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val day = 20_700L

    private fun directory() = File(context.cacheDir, "ledger-tests/${newId()}")
    private fun store() = LedgerStore.openJournal(directory(), newId())
    private fun subscription(name: String) = Subscription(newId(), name, startDay = day, mode = TrackingMode.MANUAL)
    private fun payment(subscription: Subscription, start: Long = day) =
        Payment(newId(), subscription.id, start, start, start + 30, Money("30", "CNY"))

    @Test
    fun futurePriceAppearsInRevisionHistoryAndCanBeRestoredIndependently() = runBlocking {
        store().use { ledger ->
            val subscription = subscription("价格历史")
            ledger.update("登记价格历史订阅") { it.copy(subscriptions = mapOf(subscription.id to subscription)) }
            val plan = ledger.awaitCompiled().plans.values.single { it.subscription == LedgerId(subscription.id) }.id
            val effective = icu.gxb.subtrace.platform.BeijingCalendar.today() + 20
            val term = BillingPeriod(PeriodUnit.MONTH, 1)
            suspend fun recordPrice(value: String) {
                val original = RecordedAmount.Known(DecimalValue(value), CurrencyCode("CNY"))
                val prepared = requireNotNull(ledger.preparePlanPrice(plan, term, effective, original, Money(value, "CNY")))
                ledger.commitPrepared(prepared, null)
            }
            recordPrice("20")
            val prior = ledger.history.first().first()
            val record = prior.changes.single { it.record.kind == RecordKind.PLAN_PRICE }.record
            assertEquals(ChangeKind.ADDED, prior.changes.single { it.record == record }.kind)
            recordPrice("25")
            val change = ledger.history.first().first().changes.single { it.record == record }
            assertEquals(ChangeKind.UPDATED, change.kind)
            val preview = ledger.previewRestore(prior.id, record)
            assertTrue(preview.changes.any { it.record == record })
            ledger.restore(preview)
            assertEquals("20", LedgerQueries(ledger.awaitCompiled()).suggestPrice(plan, term, effective)?.amount?.value?.value)
            assertEquals(setOf(subscription.id), ledger.awaitState().subscriptions.keys)
        }
    }

    @Test
    fun replayingIndependentSubscriptionsKeepsSettingsInTheirOwnRevision() = runBlocking {
        val path = directory()
        val writer = newId()
        val music = subscription("音乐")
        val paid = payment(music)
        val saved = LedgerStore.openJournal(path, writer).use { ledger ->
            assertTrue(ledger.history.first().single().changes.isEmpty())
            ledger.update("选择启动页面和业务时区") {
                it.copy(presentation = it.presentation.copy(defaultPage = StartupPage.REPORTS.name),
                    businessSettings = it.businessSettings.copy(timezone = "Asia/Tokyo"))
            }
            val settings = ledger.history.first().first()
            assertEquals(setOf(RecordKind.PRESENTATION_SETTINGS, RecordKind.BUSINESS_SETTINGS),
                settings.changes.map { it.record.kind }.toSet())
            assertEquals(ChangeKind.UPDATED, settings.changes.single { it.record.kind == RecordKind.PRESENTATION_SETTINGS }.kind)
            ledger.update("添加音乐和付款") {
                it.copy(subscriptions = mapOf(music.id to music), payments = mapOf(paid.id to paid))
            }
            val snapshot = ledger.snapshot.first()
            assertEquals(setOf(RecordKind.SUBSCRIPTION, RecordKind.PAYMENT),
                snapshot.history.first().changes.map { it.record.kind }.toSet())
            snapshot
        }
        LedgerStore.openJournal(path, writer).use { ledger ->
            assertEquals(saved, ledger.snapshot.first())
        }
    }

    @Test
    fun concurrentWritesAreSerializedAndReopenTheSameRealFile() = runBlocking {
        val path = directory()
        val writer = newId()
        val first = subscription("音乐")
        val second = subscription("视频")
        val final = LedgerStore.openJournal(path, writer).use { ledger ->
            coroutineScope {
                launch { ledger.update("添加音乐") { it.copy(subscriptions = it.subscriptions + (first.id to first)) } }
                launch { ledger.update("添加视频") { it.copy(subscriptions = it.subscriptions + (second.id to second)) } }
            }
            val recorded = ledger.snapshot.first()
            assertEquals(setOf(first.id, second.id), recorded.state.subscriptions.keys)
            assertEquals(listOf(3L, 2L, 1L), recorded.history.map(Revision::sequence))
            val missing = payment(subscription("不存在的订阅"))
            assertTrue(runCatching { ledger.update("无效付款") { it.copy(payments = mapOf(missing.id to missing)) } }.isFailure)
            assertEquals(recorded, ledger.snapshot.first())
            recorded
        }
        assertTrue(path.resolve("ledger.jsonl").isFile)
        LedgerStore.openJournal(path, writer).use { assertEquals(final, it.snapshot.first()) }
    }

    @Test
    fun backupAndRevisionReadsAwaitTheLedgerOnReopen() = runBlocking {
        val path = directory()
        val writer = newId()
        val saved = LedgerStore.openJournal(path, writer).use { ledger ->
            val music = subscription("音乐")
            ledger.update("添加音乐") { it.copy(subscriptions = mapOf(music.id to music)) }
            ledger.snapshot.first()
        }
        val head = saved.history.first().id
        LedgerStore.openJournal(path, writer).use { ledger ->
            val staged = ledger.stageBackup()
            try {
                assertEquals(head, staged.version.head)
                val backup = ledger.readBackup(context.contentResolver, Uri.fromFile(staged.content))
                try {
                    assertEquals(head, backup.headId)
                    assertEquals(saved.history.size, backup.revisionCount)
                } finally { ledger.discardBackup(backup) }
            } finally { ledger.discardBackup(staged) }
        }
        LedgerStore.openJournal(path, writer).use { ledger ->
            assertEquals(saved.state, ledger.snapshotAt(head))
        }
    }

    @Test
    fun encryptedBackupVerifiesAndRestoresExactCompiledHistory() = runBlocking {
        val path = directory()
        val writer = newId()
        val password = "encrypted backup android validation"
        LedgerStore.openJournal(path, writer).use { ledger ->
            val subscription = subscription("加密备份验收")
            ledger.update("登记订阅") { it.copy(subscriptions = mapOf(subscription.id to subscription)) }
            val original = ledger.awaitCompiled()
            val staged = ledger.stageBackup(password)
            val file = File(path, staged.version.filename())
            val uri = Uri.fromFile(file)
            try {
                assertTrue(staged.version.encrypted)
                assertTrue(staged.version.filename().endsWith(".jsonl.age"))
                assertEquals(staged.version, ledger.writeBackup(staged, context.contentResolver, uri))
                assertTrue(file.inputStream().buffered().use(AgeBackupFiles::isEncrypted))
                assertTrue(runCatching { ledger.readBackup(context.contentResolver, uri) }.exceptionOrNull() is BackupPassphraseRequired)
                assertTrue(runCatching { ledger.readBackup(context.contentResolver, uri, "incorrect") }.isFailure)
                val restored = ledger.readBackup(context.contentResolver, uri, password)
                try {
                    assertEquals(original.facts.head?.value, restored.headId)
                    assertEquals(original.facts.facts, restored.eventBackup.compiled.facts.facts)
                } finally { ledger.discardBackup(restored) }
                RandomAccessFile(file, "rw").use { it.setLength(it.length() - 1) }
                assertTrue(runCatching { BackupDocuments.verify(context.contentResolver, uri, staged.version.proof) }.exceptionOrNull() is BackupVerificationException)
                assertTrue(runCatching { ledger.readBackup(context.contentResolver, uri, password) }.isFailure)
            } finally {
                ledger.discardBackup(staged)
                file.delete()
            }
        }
    }

    @Test
    fun encryptedSafetyBackupRestoresTheLedgerBeforeReplacingIt() = runBlocking {
        val path = directory()
        LedgerStore.openJournal(path, newId()).use { current ->
            val originalSubscription = subscription("原账本订阅")
            current.update("登记原账本订阅") { it.copy(subscriptions = mapOf(originalSubscription.id to originalSubscription)) }
            val original = current.awaitCompiled()
            store().use { incoming ->
                val replacementSubscription = subscription("另一账本订阅")
                incoming.update("登记另一账本订阅") { it.copy(subscriptions = mapOf(replacementSubscription.id to replacementSubscription)) }
                val preview = current.previewImport(current.parseBackup(incoming.exportBackup()))
                assertEquals(ImportKind.DIFFERENT, preview.kind)
                val safety = File(path, "validated-safety.jsonl.age")
                val uri = Uri.fromFile(safety)
                val passphrase = "different ledger safety backup"
                try {
                    current.exportSafetyBackup(preview, context.contentResolver, uri, passphrase)
                    val recovered = current.readBackup(context.contentResolver, uri, passphrase)
                    try {
                        assertEquals(original.facts.head?.value, recovered.headId)
                        assertEquals(original.facts.facts, recovered.eventBackup.compiled.facts.facts)
                    } finally { current.discardBackup(recovered) }
                    current.applyImport(preview, safetyBackupSaved = true)
                    assertEquals(setOf(replacementSubscription.id), current.awaitState().subscriptions.keys)
                } finally {
                    current.discardImport(preview)
                    safety.delete()
                }
            }
        }
    }

    @Test
    fun undoUsesThePersistedRevisionAndRejectsAnOutdatedReceipt() = runBlocking {
        store().use { ledger ->
            val subscription = subscription("音乐")
            val created = requireNotNull(ledger.updateWithReceipt("登记订阅") { it.copy(subscriptions = mapOf(subscription.id to subscription)) })
            val first = ledger.snapshot.first()
            val deleted = requireNotNull(ledger.updateWithReceipt("删除订阅") { it.copy(subscriptions = emptyMap()) })
            assertFalse(ledger.undoRevision(created))
            assertTrue(ledger.undoRevision(deleted))
            val restored = ledger.snapshot.first()
            assertEquals(first.state, restored.state)
            assertEquals(RevisionAction.REVERT, restored.newestRevision?.action)
            assertEquals(deleted.appliedHead, restored.newestRevision?.restoredFrom)
            assertEquals(listOf(deleted.appliedHead, created.appliedHead), restored.history.drop(1).take(2).map(Revision::id))
            assertFalse(ledger.undoRevision(deleted))
        }
    }

    @Test
    fun savingPreparedScreenUsesItsExactRevisionAndRejectsAChangedHead() = runBlocking {
        store().use { ledger ->
            val subscription = subscription("音乐")
            ledger.update("登记订阅") { it.copy(subscriptions = mapOf(subscription.id to subscription)) }
            val first = payment(subscription)
            val prepared = requireNotNull(ledger.prepareScreen("登记付款") { it.copy(payments = mapOf(first.id to first)) })
            val receipt = ledger.commitPrepared(prepared, null)
            assertEquals(prepared.preview.transaction.newHead, receipt.appliedHead)
            val saved = (ledger.repositoryStatus.value as icu.gxb.subtrace.data.eventlog.RepositoryState.Ready).ledger
            assertEquals(prepared.preview.result, saved)
            val second = payment(subscription, day + 30)
            val stale = requireNotNull(ledger.prepareScreen("登记另一笔付款") { it.copy(payments = it.payments + (second.id to second)) })
            ledger.update("修改订阅名称") { it.copy(subscriptions = mapOf(subscription.id to subscription.copy(name = "影音"))) }
            val error = runCatching { ledger.commitPrepared(stale, null) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException && error.message.orEmpty().contains("版本已更新"))
            assertEquals(setOf(first.id), ledger.state.first().payments.keys)
        }
    }

    @Test
    fun singleSubscriptionRestoreKeepsUnrelatedExistingPayments() = runBlocking {
        store().use { ledger ->
            val subscription = subscription("音乐")
            val payment = payment(subscription)
            ledger.update("登记订阅") { it.copy(subscriptions = mapOf(subscription.id to subscription)) }
            val original = ledger.history.first().first()
            ledger.update("登记付款并改名") { it.copy(subscriptions = mapOf(subscription.id to subscription.copy(name = "会员")), payments = mapOf(payment.id to payment)) }
            val ref = RecordRef(RecordKind.SUBSCRIPTION, subscription.id)
            ledger.restore(ledger.previewRestore(original.id, ref))
            assertEquals(subscription, ledger.state.first().subscriptions.getValue(subscription.id))
            assertEquals(payment, ledger.state.first().payments.getValue(payment.id))
        }
    }

    @Test
    fun eitherDeletionCanRestoreItsOwnPayments() = runBlocking {
        store().use { ledger ->
            val subscription = subscription("音乐")
            val first = payment(subscription)
            val second = payment(subscription, day + 30)
            val ref = RecordRef(RecordKind.SUBSCRIPTION, subscription.id)
            ledger.update("登记及付款") { it.copy(subscriptions = mapOf(subscription.id to subscription), payments = mapOf(first.id to first)) }
            ledger.update("第一次删除") { it.copy(subscriptions = emptyMap(), payments = emptyMap()) }
            val firstDeletion = ledger.history.first().first()
            ledger.restore(ledger.previewRestore(firstDeletion.id, ref))
            ledger.update("登记第二笔付款") { it.copy(payments = mapOf(second.id to second)) }
            ledger.update("第二次删除") { it.copy(subscriptions = emptyMap(), payments = emptyMap()) }
            val secondDeletion = ledger.history.first().first()
            val secondPreview = ledger.previewRestore(secondDeletion.id, ref)
            assertEquals(secondDeletion.parents.single(), secondPreview.revision.id)
            assertEquals(setOf(ref, RecordRef(RecordKind.PAYMENT, second.id)), secondPreview.changes.map { it.record }.toSet())
            ledger.restore(ledger.previewRestore(firstDeletion.id, ref))
            assertEquals(mapOf(first.id to first), ledger.state.first().payments)
        }
    }

    @Test
    fun confirmedBundleAllocationDoesNotChangeWithLaterStandardPrice() = runBlocking {
        store().use { ledger ->
            val first = subscription("音乐").copy(standardPrice = Money("20", "CNY"))
            val second = subscription("视频").copy(standardPrice = Money("30", "CNY"))
            val bundle = Bundle(newId(), "双会员", Money("50", "CNY"), day, day, day + 30)
            ledger.update("联合购买") { Billing.saveBundle(it, bundle, listOf(BundlePart(first, day, day + 30), BundlePart(second, day, day + 30))) }
            val paid = ledger.state.first().payments.mapValues { it.value.amount }
            ledger.update("调整标准价") { it.copy(subscriptions = it.subscriptions + (first.id to first.copy(standardPrice = Money("60", "CNY")))) }
            assertEquals(paid, ledger.state.first().payments.mapValues { it.value.amount })
            val backup = ledger.parseBackup(ledger.exportBackup())
            assertEquals(1, backup.eventBackup.compiled.cash.size)
            assertEquals(2, backup.eventBackup.compiled.entitlements.size)
        }
    }

    @Test
    fun backupPreviewDistinguishesHistoricalAndDifferentLedgers() = runBlocking {
        store().use { first ->
            val music = subscription("音乐")
            first.update("登记音乐") { it.copy(subscriptions = mapOf(music.id to music)) }
            val old = first.exportBackup()
            val video = subscription("视频")
            first.update("登记视频") { it.copy(subscriptions = it.subscriptions + (video.id to video)) }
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
                val earlier = second.previewImport(second.parseBackup(old))
                assertEquals(ImportKind.OLDER, earlier.kind)
                second.applyImport(earlier)
                assertEquals(setOf(music.id), second.state.first().subscriptions.keys)
                assertEquals(4, second.history.first().size)
                store().use { separate ->
                    val different = second.previewImport(second.parseBackup(separate.exportBackup()))
                    assertEquals(ImportKind.DIFFERENT, different.kind)
                    assertTrue(different.requiresSafetyBackup)
                    assertTrue(runCatching { second.applyImport(different) }.isFailure)
                    val safety = second.exportSafetyBackup(different)
                    assertEquals(4, second.parseBackup(safety).revisionCount)
                    second.applyImport(different, safetyBackupSaved = true)
                    assertTrue(second.state.first().subscriptions.isEmpty())
                }
            }
        }
    }
}
