package icu.gxb.subtrace.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PlanUpgrade
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.createCategory
import icu.gxb.subtrace.domain.moveCategoryMembers
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OperationRevertTest {
    private fun store() = LedgerStore(
        Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, LedgerDatabase::class.java).build(),
        newId(),
    )

    @Test
    fun revertsBatchOnceAndKeepsLaterMembershipEvenWhenItComesBack() = runBlocking {
        store().use { store ->
            val study = SubscriptionCategory("study", "学习")
            val work = SubscriptionCategory("work", "工作")
            val personal = SubscriptionCategory("personal", "个人")
            val members = listOf("a", "b", "c", "d").associateWith {
                Subscription(it, "订阅$it", study.name, startDay = 0, categoryId = study.id)
            }
            store.update("新建订阅") { it.copy(subscriptions = members).createCategory(study).createCategory(work).createCategory(personal) }
            store.update("批量移动") { it.moveCategoryMembers(study, work, members.keys) }
            val operation = store.history.first().first().id
            store.update("另行归类") { it.moveCategoryMembers(work, personal, setOf("c", "d")) }
            store.update("移回工作") { it.moveCategoryMembers(personal, work, setOf("d")) }
            val renewal = Payment("renewal", "a", 15, 15, 46, Money("150", "CNY"))
            store.update("续费") { it.copy(payments = mapOf(renewal.id to renewal)) }

            val beforeRevert = store.state.first()
            val preview = store.previewRevert(operation)
            assertNull(preview.blockedReason)
            assertEquals(setOf("a", "b"), preview.changes.map { it.record.id }.toSet())
            assertEquals(2, preview.preserved.size)
            assertEquals("2 项将移回学习，1 项保留在个人，1 项保留在工作", preview.categorySummary)
            store.revert(preview)
            val result = store.state.first()
            assertEquals(listOf("学习", "学习", "个人", "工作"), listOf("a", "b", "c", "d").map { result.subscriptions.getValue(it).category })
            assertEquals(renewal, result.payments[renewal.id])
            val reversal = store.history.first().first()
            assertEquals(RevisionAction.REVERT, reversal.action)
            assertEquals(operation, reversal.restoredFrom)
            val again = store.previewRevert(operation)
            assertFalse(again.canApply)
            assertEquals("这次移动已被后续修改取代", again.categorySummary)
            try {
                store.revert(preview)
                fail("账本发生变化后应重新预览")
            } catch (_: StalePreviewException) {
                assertEquals(result, store.state.first())
            }
            store.revert(store.previewRevert(reversal.id))
            assertEquals(beforeRevert, store.state.first())
            assertEquals(beforeRevert, store.parseBackup(store.exportBackup()).records.toState())
        }
    }

    @Test
    fun reversesUpgradeWithIndependentCashOrCorrectedSourceOrExplicitRemoval() = runBlocking {
        store().use { store ->
            val subscription = Subscription("video", "视频", startDay = 0)
            val lite = Payment("lite", subscription.id, 0, 0, 365, Money("100", "CNY"), planName = "Lite")
            val standard = Payment("standard", subscription.id, 183, 183, 548, Money("150", "CNY"),
                planName = "Standard", upgrade = PlanUpgrade(lite.id, "Lite", Money("50", "CNY")))
            val pro = Payment("pro", subscription.id, 250, 250, 615, Money("80", "CNY"), note = "订单已确认",
                planName = "Pro", upgrade = PlanUpgrade(standard.id, "Standard", Money("10", "CNY")))
            store.update("开通 Lite") { it.copy(subscriptions = mapOf(subscription.id to subscription), payments = mapOf(lite.id to lite)) }
            store.update("升级 Standard") { it.copy(payments = it.payments + (standard.id to standard)) }
            val operation = store.history.first().first().id
            store.update("升级 Pro") { it.copy(payments = it.payments + (pro.id to pro)) }
            val original = store.state.first()
            val keep = store.previewRevert(operation)
            assertNull(keep.blockedReason)
            assertEquals(pro, keep.dependencies.single().payment)
            assertEquals(listOf(lite.id), keep.dependencies.single().sources.map { it.paymentId })
            assertTrue(keep.planEffects.any { it.paymentId == pro.id })
            val remove = store.previewRevert(operation, mapOf(pro.id to UpgradeRevertChoice.RemovePayment))
            assertEquals(setOf(standard.id, pro.id), remove.changes.filter { it.kind == ChangeKind.DELETED }.map { it.record.id }.toSet())
            val relink = store.previewRevert(operation, mapOf(pro.id to UpgradeRevertChoice.UseSource(lite.id)))
            assertNull(relink.blockedReason)
            store.revert(relink)
            val corrected = pro.copy(upgrade = PlanUpgrade(lite.id, "Lite", pro.upgrade?.merchantCredit))
            assertEquals(mapOf(lite.id to lite, pro.id to corrected), store.state.first().payments)
            store.revert(store.previewRevert(store.history.first().first().id))
            assertEquals(original, store.state.first())
            val invalid = store.previewRevert(operation, mapOf(pro.id to UpgradeRevertChoice.UseSource("不存在")))
            // 原操作已在此后撤销又重新应用。这两次变更是已确认的独立记录。
            assertFalse(invalid.canApply)
            assertEquals(original, store.parseBackup(store.exportBackup()).records.toState())
        }
    }

    @Test
    fun keepPaymentAndRemovePaymentProduceTheirPreviewedResults() = runBlocking {
        for (remove in listOf(false, true)) {
            store().use { store ->
                val sub = Subscription("s", "服务", startDay = 0)
                val standard = Payment("s1", sub.id, 10, 10, 300, Money("150", "CNY"), planName = "Standard")
                val pro = Payment("s2", sub.id, 20, 20, 330, Money("80", "CNY"), planName = "Pro",
                    upgrade = PlanUpgrade(standard.id, "Standard", Money("20", "CNY")))
                store.update("创建订阅") { it.copy(subscriptions = mapOf(sub.id to sub)) }
                store.update("开通 Standard") { it.copy(payments = mapOf(standard.id to standard)) }
                val target = store.history.first().first().id
                store.update("升级 Pro") { it.copy(payments = it.payments + (pro.id to pro)) }
                val options = if (remove) mapOf(pro.id to UpgradeRevertChoice.RemovePayment) else emptyMap()
                val preview = store.previewRevert(target, options)
                assertTrue(preview.canApply)
                assertEquals(pro, preview.dependencies.single().payment)
                store.revert(preview)
                val expected = if (remove) emptyMap() else mapOf(pro.id to pro.copy(upgrade = null))
                assertEquals(expected, store.state.first().payments)
                assertEquals(expected, store.parseBackup(store.exportBackup()).records.toState().payments)
            }
        }
    }

    @Test
    fun versionFourMergeCanBeRevertedWithoutClaimingANewerCategoryOfTheSameName() = runBlocking {
        val first = Subscription("a", "订阅 A", "学习", startDay = 10)
        val other = Subscription("b", "订阅 B", "工作", startDay = 10)
        val writer = newId()
        fun changed(sub: Subscription) = RecordedChange(RecordRef(RecordKind.SUBSCRIPTION, sub.id),
            ledgerJson.encodeToJsonElement(sub).jsonObject)
        val start = RecordedRevision(4, newId(), writer, 1, emptyList(), 1, "新建订阅", null,
            listOf(changed(first), changed(other)), RevisionAction.UPDATE)
        val merged = RecordedRevision(4, newId(), writer, 2, listOf(start.id), 2, "合并学习到工作", null,
            listOf(changed(first.copy(category = other.category))), RevisionAction.UPDATE)
        val archive = BackupArchive(4, newId(), 3, merged.id, listOf(start, merged))
        store().use { store ->
            store.applyImport(store.previewImport(store.parseBackup(ledgerJson.encodeToString(archive))))
            val initial = store.previewRevert(merged.id)
            assertTrue(initial.canApply)
            assertEquals("1 项将移回学习", initial.categorySummary)
            val oldId = store.snapshotAt(start.id).subscriptions.getValue(first.id).categoryId
            val newStudy = SubscriptionCategory("new-study", "学习")
            store.update("重新创建同名分类") { it.createCategory(newStudy) }
            val collision = store.previewRevert(merged.id)
            assertFalse(collision.canApply)
            assertNull(collision.blockedReason)
            assertTrue(collision.preserved.any { it.contains("另一分类") })
            assertFalse(oldId in store.state.first().categories)
            assertEquals(newStudy, store.state.first().categories[newStudy.id])
            store.revert(store.previewRevert(store.history.first().first().id))
            val retry = store.previewRevert(merged.id)
            store.revert(retry)
            assertEquals(oldId, store.state.first().subscriptions.getValue(first.id).categoryId)
            val exported = store.parseBackup(store.exportBackup())
            assertEquals(listOf(start, merged), exported.archive.revisions.take(2))
            assertEquals(store.state.first(), exported.records.toState())
        }
    }

    @Test
    fun quickUndoOfFirstEntryAppendsAnInverseOperation() = runBlocking {
        store().use { store ->
            val sub = Subscription("only", "首项", startDay = 20)
            val receipt = requireNotNull(store.updateWithReceipt("新建订阅") { it.copy(subscriptions = mapOf(sub.id to sub)) })
            assertTrue(store.undoRevision(receipt))
            assertTrue(store.state.first().subscriptions.isEmpty())
            val inverse = store.history.first().first()
            assertEquals(RevisionAction.REVERT, inverse.action)
            assertEquals(receipt.appliedHead, inverse.restoredFrom)
            store.revert(store.previewRevert(inverse.id))
            assertEquals(sub, store.state.first().subscriptions[sub.id])
        }
    }
}
