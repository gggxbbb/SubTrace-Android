package icu.gxb.subtrace.data

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.data.eventlog.*
import icu.gxb.subtrace.domain.*
import icu.gxb.subtrace.platform.newId
import java.io.File
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LedgerScaleTest {
    @Test fun oneThousandEvents() = runBlocking { measure(1_000) }
    @Test fun tenThousandEvents() = runBlocking { measure(10_000) }
    @Test fun fiftyThousandEvents() = runBlocking { measure(50_000) }

    private suspend fun measure(target: Int) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "scale-${target}-${newId()}").apply { mkdirs() }
        val file = File(directory, "ledger.jsonl")
        val day = LocalDate.now().toEpochDay()
        val recorded = OffsetDateTime.now().toString()
        val start = BusinessDate(LocalDate.ofEpochDay(day - 20).toString())
        val end = BusinessDate(LocalDate.ofEpochDay(day + 10).toString())
        val random = Random(71)
        val photo = SubscriptionIcon.Photo.fromPixels(IntArray(128 * 128) { random.nextInt() })
        val owner = Subscription(newId(), "图片订阅", startDay = day - 20, icon = photo)
        val member = Subscription(newId(), "图片成员", startDay = day - 20, icon = photo)
        val other = Subscription(newId(), "独立付款", startDay = day - 20)
        val purchase = Bundle(newId(), "联合购买", Money("120", "CNY"), day - 20, day - 20, day + 10, allocationRule = AllocationRule.EQUAL)
        val payment = Payment(newId(), other.id, day - 20, day - 20, day + 10, Money("30", "CNY"))
        LedgerStore.openJournal(directory, newId()).use { seed ->
            seed.update("准备带真实权益的验收文件") { state ->
                Billing.saveBundle(state.copy(subscriptions = state.subscriptions + (other.id to other), payments = state.payments + (payment.id to payment)),
                    purchase, listOf(owner, member).map { BundlePart(it, day - 20, day + 10) })
            }
            val initial = seed.awaitCompiled()
            val cash = initial.cash.values.single { it.subscription == LedgerId(other.id) }
            val refund = LedgerCommand.Refund(LedgerId(other.id), cash.id, LedgerId(payment.id), LedgerId(newId()),
                CashDraft(day - 10, RecordedAmount.Known(DecimalValue("5"), CurrencyCode("CNY")), Money("5", "CNY")), RefundPurpose.PRICE_REDUCTION)
            seed.commitPrepared(requireNotNull(seed.prepareCommand("登记真实退款", initial.facts.head!!.value, refund)), true, null)
            val originalHead = seed.awaitCompiled().facts.head!!.value
            seed.update("更正原图标") { it.copy(subscriptions = it.subscriptions + (owner.id to owner.copy(icon = null))) }
            seed.restore(seed.previewRestore(originalHead, RecordRef(RecordKind.SUBSCRIPTION, owner.id)))
            val receipt = requireNotNull(seed.updateWithReceipt("更正订阅名称") { it.copy(subscriptions = it.subscriptions + (other.id to other.copy(name = "更正名称"))) })
            assertTrue(seed.undoRevision(receipt))
        }

        val journal = JsonlJournal(file)
        var inspection = journal.inspect()
        var count = inspection.revisions.sumOf { it.eventCount }
        val writer = newId()
        var sequence = 0L
        fun event(payload: LedgerEventPayload, id: LedgerId = LedgerId(newId())) = LedgerEventCodec.encode(id, payload)
        while (count + 5 <= target) {
            val revisions = mutableListOf<JournalRevision>()
            var parent = requireNotNull(inspection.head)
            repeat(minOf(10, (target - count) / 5)) {
                val events = mutableListOf<FactEvent>()
                repeat(minOf(20, (target - count) / 5)) {
                    val subscription = LedgerId(newId())
                    val plan = LedgerId(newId())
                    val entitlement = LedgerId(newId())
                    val cash = LedgerId(newId())
                    events += event(SubscriptionCreate(subscription, SubscriptionProfile("订阅 $count", start, trackingMode = TrackingMode.MANUAL)))
                    events += event(LedgerEventPayload.PlanDefine(subscription, plan, "标准套餐", implicit = true))
                    events += event(LedgerEventPayload.EntitlementGrant(subscription, plan, EntitlementKind.FINITE, start, end), entitlement)
                    events += event(LedgerEventPayload.CashPay(subscription, on = start, amount = RecordedAmount.Known(DecimalValue("30"), CurrencyCode("CNY")), source = CashSource.MANUAL), cash)
                    events += event(LedgerEventPayload.AllocationAssign(cash, AllocationDestination(AllocationTargetKind.ENTITLEMENT, entitlement), AllocationAmount.Full))
                    count += 5
                }
                if (events.isNotEmpty()) {
                    val header = RevisionHeader(newId(), listOf(parent), writer, ++sequence, recorded, start.value, JournalAction.UPDATE, "登记订阅")
                    revisions += JournalRevision(header, events)
                    parent = header.id
                }
            }
            inspection = journal.append(JournalTransaction(newId(), inspection.head, parent, revisions))
        }
        if (count < target) {
            val events = List(target - count) { index -> event(CategoryCreate(LedgerId(newId()), "验收分类 $index")) }
            val header = RevisionHeader(newId(), listOf(requireNotNull(inspection.head)), writer, ++sequence, recorded, start.value, JournalAction.UPDATE, "增加分类")
            inspection = journal.append(JournalTransaction(newId(), inspection.head, header.id, listOf(JournalRevision(header, events))))
        }
        assertEquals(target, inspection.revisions.sumOf { it.eventCount })
        val peak = AtomicLong(0)
        val running = AtomicBoolean(true)
        val sampler = thread(name = "ledger-memory-sampler") {
            while (running.get()) {
                peak.accumulateAndGet(Debug.getPss(), ::maxOf)
                SystemClock.sleep(200)
            }
        }
        val metrics = linkedMapOf<String, Long>()
        suspend fun <T> timed(name: String, block: suspend () -> T): T {
            val before = SystemClock.elapsedRealtime()
            val result = block()
            metrics[name] = SystemClock.elapsedRealtime() - before
            return result
        }
        try {
            val store = LedgerStore.openJournal(directory, writer)
            val compiled = timed("startup") { store.awaitCompiled() }
            assertEquals(1, compiled.icons.size)
            assertEquals(1, compiled.refunds.size)
            val screen = timed("projection") { store.awaitState() }
            assertEquals(photo, screen.subscriptions.getValue(owner.id).icon)
            val history = timed("history") { store.history.first() }
            assertEquals(inspection.revisions.size, history.size)
            assertTrue(history.any { it.action == RevisionAction.RESTORE })
            assertTrue(history.any { it.action == RevisionAction.REVERT })
            val first = timed("historical_open") { store.compiledAt(history.last().id) }
            assertTrue(first.entitlements.isEmpty())
            val added = Subscription(newId(), "追加验收", startDay = day)
            timed("append") { store.update("新增验收订阅") { it.copy(subscriptions = it.subscriptions + (added.id to added)) } }
            val latest = store.awaitCompiled()
            assertTrue(LedgerId(added.id) in latest.subscriptions)
            val exported = File(directory, "export.jsonl")
            timed("export") { LedgerBackupFiles.export(JsonlJournal(file), exported) }
            val imported = timed("import") { exported.inputStream().use { LedgerBackupFiles.stage(it, File(directory, "incoming")) } }
            assertEquals(latest.facts.head, imported.compiled.facts.head)
            assertEquals(latest.subscriptions, imported.compiled.subscriptions)
            assertEquals(latest.cash, imported.compiled.cash)
            assertEquals(latest.costs.groupBy { it.entitlement }, imported.compiled.costs.groupBy { it.entitlement })
            assertEquals(latest.refunds, imported.compiled.refunds)
            LedgerBackupFiles.discard(imported)
            store.close()
            Log.i("LedgerScale", "events=$target revisions=${inspection.revisions.size} bytes=${file.length()} photoBytes=${photo.argbZlib.length} peakPssKiB=${peak.get()} metricsMs=$metrics")
        } finally {
            running.set(false)
            sampler.join()
        }
    }
}
