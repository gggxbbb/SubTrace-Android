package icu.gxb.subtrace.ui

import android.Manifest
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.DirectoryPreferences
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Reports
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class SubscriptionCategoryFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun awaitNode(matcher: SemanticsMatcher) {
        compose.waitUntil(35_000) { compose.onAllNodes(matcher).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
    }

    @Test
    fun reusesRenamesMergesAndRemovesCategoriesInTheLedger() {
        val suffix = newId().take(8)
        val source = "影音 $suffix"
        val renamed = "流媒体 $suffix"
        val target = "娱乐 $suffix"
        val newName = "新订阅 $suffix"
        val today = BeijingCalendar.today()
        val existing = Subscription(newId(), "订阅 $suffix", source, today)
        val archived = Subscription(newId(), "归档订阅 $suffix", source, today, status = SubscriptionStatus.ARCHIVED)
        val destination = Subscription(newId(), "其他订阅 $suffix", target, today)
        val fixtures = listOf(existing, archived, destination).associateBy(Subscription::id)
        val payment = Payment(newId(), existing.id, today, today, today + 1, Money("12.00", "CNY"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        LedgerStore.open(context).use { store ->
            val previousDirectory = runBlocking { store.awaitState().presentation.directory }
            runBlocking {
                store.update("登记分类测试订阅") {
                    it.copy(subscriptions = it.subscriptions + fixtures, payments = it.payments + (payment.id to payment),
                        presentation = it.presentation.copy(directory = DirectoryPreferences()))
                }
            }
            try {
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.openLibrary()
                    compose.waitUntil(25_000) {
                        compose.onAllNodesWithContentDescription("新建订阅").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithContentDescription("新建订阅").performClick()
                    compose.onNode(hasText("订阅名称") and hasSetTextAction()).performScrollTo().performTextReplacement(newName)
                    compose.onNodeWithText("一个月").performScrollTo().performClick()
                    compose.onNodeWithText("更多信息").performScrollTo().performClick()
                    awaitNode(hasText("分类") and hasSetTextAction())
                    compose.onNode(hasText("分类") and hasSetTextAction()).performScrollTo().performTextReplacement("影音")
                    compose.onNode(hasText(source) and hasAnyAncestor(isPopup())).performClick()
                    compose.onNodeWithText("保存").performClick()
                    val newSubscription = runBlocking {
                        withTimeout(10_000) { store.state.first { state -> state.subscriptions.values.any { it.name == newName } } }
                            .subscriptions.values.single { it.name == newName }
                    }
                    assertEquals(source, newSubscription.category)

                    val directory = compose.onNodeWithTag("subscription-directory")
                    awaitNode(hasTestTag("subscription-directory"))
                    directory.performScrollToNode(hasText("搜索订阅"))
                    compose.onNodeWithContentDescription("筛选与排序").performClick()
                    compose.onNodeWithText("分类").performScrollTo().performClick()
                    compose.onNode(hasText(source) and hasAnyAncestor(isPopup())).performClick()
                    compose.onNodeWithText("完成").performScrollTo().performClick()

                    compose.onNodeWithContentDescription("设置").performClick()
                    compose.onNode(hasText("分类管理") and hasClickAction()).performScrollTo().performClick()
                    compose.onNode(hasText(source) and hasText("3 项") and hasClickAction()).performScrollTo().performClick()
                    compose.onNodeWithContentDescription("分类菜单").performClick()
                    compose.onNodeWithText("重命名分类").performClick()
                    val nameField = compose.onNode(hasText("分类名称") and hasSetTextAction())
                    nameField.performTextReplacement(target)
                    compose.onNodeWithText("已有同名分类，请使用合并").assertIsDisplayed()
                    compose.onNodeWithText("保存").assertIsNotEnabled()
                    nameField.performTextReplacement(" $renamed ")
                    compose.onNodeWithText("保存").performClick()
                    fun snapshot(description: String) = runBlocking {
                        withTimeout(10_000) { store.snapshot.first { ledger -> ledger.history.any { it.description == description } } }
                    }
                    val members = setOf(existing.id, archived.id, newSubscription.id)
                    val renameDescription = "重命名分类 $source → $renamed"
                    val afterRename = snapshot(renameDescription)
                    assertEquals(setOf(renamed), members.map { afterRename.state.subscriptions.getValue(it).category }.toSet())
                    assertEquals(members, afterRename.history.single { it.description == renameDescription }.changes
                        .filter { it.record.kind == RecordKind.SUBSCRIPTION }.map { it.record.id }.toSet())
                    assertEquals(renamed, Reports.calculate(afterRename.state, today, today + 1).items.single { it.id == existing.id }.category)

                    compose.onNodeWithContentDescription("分类菜单").performClick()
                    compose.onNodeWithText("合并分类").performClick()
                    compose.onNodeWithText("目标分类").performClick()
                    compose.onNode(hasText(target) and hasAnyAncestor(isPopup())).performClick()
                    compose.onNodeWithText("合并").performClick()
                    val afterMerge = snapshot("合并分类 $renamed → $target").state
                    val merged = members + destination.id
                    assertEquals(setOf(target), merged.map { afterMerge.subscriptions.getValue(it).category }.toSet())

                    val mergedCategory = hasText(target) and hasText("4 项") and hasClickAction()
                    awaitNode(mergedCategory)
                    compose.onNode(mergedCategory).performScrollTo().performClick()
                    compose.onNodeWithContentDescription("分类菜单").performClick()
                    compose.onNodeWithText("移除分类").performClick()
                    compose.onNodeWithText("「$target」下的 4 项订阅将变为未分类。").assertIsDisplayed()
                    compose.onNodeWithText("移除").performClick()
                    val afterRemove = snapshot("移除分类 $target").state
                    assertEquals(setOf(""), merged.map { afterRemove.subscriptions.getValue(it).category }.toSet())
                    assertEquals(payment, afterRemove.payments.getValue(payment.id))
                    assertEquals(SubscriptionStatus.ARCHIVED, afterRemove.subscriptions.getValue(archived.id).status)
                    assertFalse(afterRemove.subscriptions.values.any { it.category in setOf(source, renamed, target) })

                    val study = "学习 $suffix"
                    awaitNode(hasText("未分类") and hasClickAction())
                    compose.onNode(hasText("未分类") and hasClickAction()).performClick()
                    compose.onNodeWithText(existing.name).performScrollTo().performClick()
                    compose.onNodeWithText(archived.name).performScrollTo().performClick()
                    compose.onNodeWithText("移动订阅（2）").performClick()
                    compose.onNodeWithText("目标分类").performClick()
                    compose.onNode(hasText("新建分类") and hasAnyAncestor(isPopup())).performClick()
                    compose.onNode(hasText("分类名称") and hasSetTextAction()).performTextReplacement(study)
                    compose.onNodeWithText("移动").performClick()
                    val moved = snapshot("移动 2 项订阅：未分类 → $study").state
                    assertEquals(setOf(existing.id, archived.id), moved.subscriptions.filterValues { it.category == study }.keys)
                    compose.onNodeWithContentDescription("返回").performClick()
                    compose.onNode(hasText(study) and hasText("2 项")).performClick()
                    compose.onNodeWithText(existing.name).performClick()
                    compose.onNodeWithText(archived.name).performClick()
                    compose.onNodeWithText("移动订阅（2）").performClick()
                    compose.onNodeWithText("目标分类").performClick()
                    compose.onNode(hasText("未分类") and hasAnyAncestor(isPopup())).performClick()
                    compose.onNodeWithText("移动").performClick()
                    snapshot("移动 2 项订阅：$study → 未分类")
                    compose.onNodeWithContentDescription("返回").performClick()
                    compose.onNode(hasText(study) and hasText("0 项")).assertIsDisplayed()
                    compose.onNodeWithContentDescription("返回").performClick()
                    compose.onNodeWithContentDescription("返回").performClick()
                    val destinationRow = hasText(destination.name) and hasClickAction()
                    awaitNode(hasTestTag("subscription-directory"))
                    directory.performScrollToNode(destinationRow)
                    compose.onNode(destinationRow).assertIsDisplayed()
                }
            } finally {
                runBlocking {
                    store.update("清理分类测试订阅") { state ->
                        val subscriptions = state.subscriptions.filterValues { it.id !in fixtures && it.name != newName }
                        state.copy(subscriptions = subscriptions, payments = state.payments.filterValues { it.subscriptionId in subscriptions },
                            categories = state.categories.filterValues { !it.name.endsWith(suffix) },
                            presentation = state.presentation.copy(directory = previousDirectory))
                    }
                }
            }
        }
    }
}
