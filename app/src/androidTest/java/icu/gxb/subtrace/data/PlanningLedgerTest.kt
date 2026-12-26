package icu.gxb.subtrace.data

import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.domain.Budget
import icu.gxb.subtrace.domain.BudgetBasis
import icu.gxb.subtrace.domain.BudgetCategory
import icu.gxb.subtrace.domain.BudgetPeriod
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.ServiceTemplate
import icu.gxb.subtrace.domain.ServiceTerm
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionCategory
import icu.gxb.subtrace.domain.changeBudget
import icu.gxb.subtrace.domain.changeServiceTemplate
import icu.gxb.subtrace.domain.createCategory
import icu.gxb.subtrace.domain.removeCategory
import icu.gxb.subtrace.domain.renameCategory
import icu.gxb.subtrace.platform.businessToday
import icu.gxb.subtrace.platform.newId
import icu.gxb.subtrace.ui.fields
import icu.gxb.subtrace.ui.recordName
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanningLedgerTest {
    private fun directory() = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "ledger-tests/${newId()}")

    @Test fun reopeningRestoringAndImportingRetainsIndependentTemplatesAndBudgets() = runBlocking {
        val path = directory()
        val writer = newId()
        val category = SubscriptionCategory(newId(), "音频")
        val names = mapOf(RecordRef(RecordKind.CATEGORY, category.id) to category.name)
        val monthly = Budget(newId(), BudgetPeriod.MONTH, BudgetBasis.PAID, Money("100", "CNY"), BudgetCategory(category.id))
        val yearly = Budget(newId(), BudgetPeriod.YEAR, BudgetBasis.AMORTIZED, Money("1000", "CNY"))
        val template = ServiceTemplate(newId(), "家庭音乐", "高级", ServiceTerm(CycleUnit.MONTH, 3), amount = "18", currency = "USD")
        val original = LedgerStore.openJournal(path, writer).use { ledger ->
            ledger.update("登记分类") { it.createCategory(category) }
            ledger.update("保存预算和模板") { it.changeBudget(null, monthly).changeBudget(null, yearly).changeServiceTemplate(null, template) }
            val revision = ledger.history.first().first()
            assertEquals(3, revision.changes.size)
            val budgetRow = revision.changes.single { it.record.id == monthly.id }
            assertEquals("月度 · 音频 · 实付", recordName(budgetRow, names))
            val templateRow = revision.changes.single { it.record.id == template.id }
            assertEquals("家庭音乐", recordName(templateRow, names))
            val values = fields(templateRow.record.kind, requireNotNull(templateRow.after), names, emptyMap()).associate { it.label to it.value }
            assertEquals("高级", values["套餐"])
            assertEquals("每 3 个月", values["计费周期"])
            val edited = template.copy(name = "音乐年卡", term = ServiceTerm(CycleUnit.YEAR), amount = "70")
            val revised = monthly.copy(limit = Money("90", "CNY"))
            ledger.update("更改周期和金额") { it.changeServiceTemplate(template, edited).changeBudget(monthly, revised) }
            val preview = ledger.previewRestore(revision.id, templateRow.record)
            assertEquals(listOf(templateRow.record), preview.changes.map { it.record })
            ledger.restore(preview)
            assertEquals(template, ledger.awaitState().serviceTemplates.getValue(template.id))
            assertEquals(revised, ledger.awaitState().budgets.getValue(monthly.id))
            val remove = requireNotNull(ledger.updateWithReceipt("移除模板") { it.changeServiceTemplate(template, null) })
            assertTrue(ledger.awaitState().serviceTemplates.isEmpty())
            assertTrue(ledger.undoRevision(remove))
            val renamed = category.copy(name = "音乐")
            ledger.update("重命名分类") { it.renameCategory(category, renamed.name) }
            assertEquals(revised, ledger.awaitState().budgets.getValue(monthly.id))
            val drop = requireNotNull(ledger.updateWithReceipt("移除分类和关联预算") { it.removeCategory(renamed, null, emptySet()) })
            assertEquals(mapOf(yearly.id to yearly), ledger.awaitState().budgets)
            assertTrue(ledger.undoRevision(drop))
            val day = ledger.awaitState().businessToday()
            val sub = Subscription(newId(), "独立订阅", startDay = day)
            ledger.update("新建独立订阅") { it.copy(subscriptions = mapOf(sub.id to sub)) }
            assertTrue(ledger.history.first().first().changes.none { it.record.kind in setOf(RecordKind.SERVICE_TEMPLATE, RecordKind.BUDGET) })
            ledger.snapshot.first()
        }
        val backup = LedgerStore.openJournal(path, writer).use { ledger ->
            assertEquals(original, ledger.snapshot.first())
            assertEquals(template, ledger.awaitState().serviceTemplates.getValue(template.id))
            assertEquals(2, ledger.awaitState().budgets.size)
            ledger.exportBackup()
        }
        val second = directory()
        val secondWriter = newId()
        LedgerStore.openJournal(second, secondWriter).use { ledger ->
            ledger.applyImport(ledger.previewImport(ledger.parseBackup(backup)))
            assertEquals(original.state, ledger.awaitState())
            assertEquals(original.history, ledger.history.first())
        }
        LedgerStore.openJournal(second, secondWriter).use { ledger ->
            assertEquals(original, ledger.snapshot.first())
            val previous = original.history.single { it.description == "保存预算和模板" }
            val ref = RecordRef(RecordKind.BUDGET, monthly.id)
            ledger.update("删除预算分类") { it.removeCategory(it.categories.getValue(category.id), null, emptySet()) }
            val restore = ledger.previewRestore(previous.id, ref)
            assertEquals(setOf(ref, RecordRef(RecordKind.CATEGORY, category.id)), restore.changes.map { it.record }.toSet())
            ledger.restore(restore)
            assertEquals(category, ledger.awaitState().categories.getValue(category.id))
            assertEquals(monthly, ledger.awaitState().budgets.getValue(monthly.id))
        }
    }
}
