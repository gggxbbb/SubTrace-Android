package icu.gxb.subtrace.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PlanUpgrade
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.domain.createCategory
import icu.gxb.subtrace.domain.moveCategoryMembers
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class OperationRevertTest {
    private fun store() = LedgerStore.openJournal(File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
        "ledger-tests/${newId()}"), newId())
    private val day = 20_700L

    @Test
    fun revertsBatchAndKeepsLaterMembershipEvenWhenItReturnsToTheSameCategory() = runBlocking {
        store().use { ledger ->
            val study = SubscriptionCategory(newId(), "学习")
            val work = SubscriptionCategory(newId(), "工作")
            val personal = SubscriptionCategory(newId(), "个人")
            val members = List(4) { index -> Subscription(newId(), "订阅 $index", study.name, startDay = day,
                mode = TrackingMode.MANUAL, categoryId = study.id) }
            val (a, b, c, d) = members.map { it.id }
            ledger.update("登记订阅") { it.copy(subscriptions = members.associateBy(Subscription::id)).createCategory(study).createCategory(work).createCategory(personal) }
            ledger.update("批量移动") { it.moveCategoryMembers(study, work, members.map(Subscription::id).toSet()) }
            val operation = ledger.history.first().first().id
            ledger.update("另行归类") { it.moveCategoryMembers(work, personal, setOf(c, d)) }
            ledger.update("移回工作") { it.moveCategoryMembers(personal, work, setOf(d)) }
            val payment = Payment(newId(), a, day, day, day + 30, Money("150", "CNY"))
            ledger.update("续费") { it.copy(payments = mapOf(payment.id to payment)) }
            val before = ledger.state.first()
            val preview = ledger.previewRevert(operation)
            assertNull(preview.blockedReason)
            assertEquals(setOf(a, b), preview.changes.map { it.record.id }.toSet())
            assertTrue(preview.preserved.isNotEmpty())
            ledger.revert(preview)
            val result = ledger.state.first()
            assertEquals(listOf("学习", "学习", "个人", "工作"), listOf(a, b, c, d).map { result.subscriptions.getValue(it).category })
            assertEquals(payment, result.payments.getValue(payment.id))
            val reversal = ledger.history.first().first()
            assertEquals(operation, reversal.restoredFrom)
            assertFalse(ledger.previewRevert(operation).canApply)
            ledger.revert(ledger.previewRevert(reversal.id))
            assertEquals(before, ledger.state.first())
        }
    }

    @Test
    fun subsequentUpgradeCanKeepIndependentPaymentOrChooseAnotherSource() = runBlocking {
        store().use { ledger ->
            val subscription = Subscription(newId(), "视频", startDay = day, mode = TrackingMode.MANUAL)
            val lite = Payment(newId(), subscription.id, day, day, day + 365, Money("100", "CNY"), planName = "Lite")
            val standard = Payment(newId(), subscription.id, day + 183, day + 183, day + 548, Money("150", "CNY"),
                planName = "Standard", upgrade = PlanUpgrade(lite.id, "Lite", Money("50", "CNY")))
            val pro = Payment(newId(), subscription.id, day + 250, day + 250, day + 615, Money("80", "CNY"),
                planName = "Pro", upgrade = PlanUpgrade(standard.id, "Standard", Money("10", "CNY")))
            ledger.update("开通 Lite") { it.copy(subscriptions = mapOf(subscription.id to subscription), payments = mapOf(lite.id to lite)) }
            ledger.update("升级 Standard") { it.copy(payments = it.payments + (standard.id to standard)) }
            val operation = ledger.history.first().first().id
            ledger.update("升级 Pro") { it.copy(payments = it.payments + (pro.id to pro)) }
            val keep = ledger.previewRevert(operation)
            assertEquals(pro.id, keep.dependencies.single().payment.id)
            assertEquals(listOf(lite.id), keep.dependencies.single().sources.map { it.paymentId })
            val remove = ledger.previewRevert(operation, mapOf(pro.id to UpgradeRevertChoice.RemovePayment))
            assertEquals(setOf(standard.id, pro.id), remove.changes.filter { it.kind == ChangeKind.DELETED }.map { it.record.id }.toSet())
            val relink = ledger.previewRevert(operation, mapOf(pro.id to UpgradeRevertChoice.UseSource(lite.id)))
            assertNull(relink.blockedReason)
            ledger.revert(relink)
            assertEquals(setOf(lite.id, pro.id), ledger.state.first().payments.keys)
            assertEquals(lite.id, ledger.state.first().payments.getValue(pro.id).upgrade?.sourcePaymentId)
        }
    }
}
