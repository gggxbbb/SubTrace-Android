package icu.gxb.subtrace.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.data.eventlog.EntitlementSource
import icu.gxb.subtrace.data.eventlog.CoverageKind
import icu.gxb.subtrace.data.eventlog.LedgerEventPayload
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.LedgerNoticeKind
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.platform.RenewalReminders
import icu.gxb.subtrace.platform.businessToday
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ServiceLifecycleFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun splitsOneServiceAndMergesTheNewSubscriptionWithItsOriginalCash() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            val today = runBlocking { store.awaitState().businessToday() }
            val source = Subscription(newId(), "拆分来源 ${newId().takeLast(6)}", startDay = today)
            val target = Subscription(newId(), "合并目标 ${newId().takeLast(6)}", startDay = today)
            val first = Payment(newId(), source.id, today, today, today + 30, Money("30", "CNY"), planName = "首项服务")
            val next = Payment(newId(), source.id, today, today + 30, today + 60, Money("60", "CNY"), planName = "预购服务")
            val splitName = "拆分验收 ${newId().takeLast(6)}"
            runBlocking { store.update("登记移交验收订阅") { it.copy(subscriptions = it.subscriptions + listOf(source, target).associateBy(Subscription::id),
                payments = it.payments + listOf(first, next).associateBy(Payment::id)) } }
            fun compiled() = runBlocking { store.awaitCompiled() }
            val cash = compiled().allocations.single { it.destination.reference == LedgerId(first.id) }.cash
            try {
                val intent = Intent(context, MainActivity::class.java).putExtra(RenewalReminders.EXTRA_SUBSCRIPTION_ID, source.id)
                ActivityScenario.launch<MainActivity>(intent).use {
                    await("资料")
                    compose.onNodeWithText("资料").performScrollTo().performClick()
                    await("合并或拆分订阅")
                    compose.onNodeWithText("合并或拆分订阅").performScrollTo().performClick()
                    compose.onNode(hasText("操作") and hasClickAction()).performClick()
                    compose.onNode(hasText("拆分为新订阅") and hasAnyAncestor(isPopup())).performClick()
                    compose.onNode(hasText("新订阅名称") and hasSetTextAction()).performTextReplacement(splitName)
                    compose.onNodeWithText("首项服务 · ${servicePeriodText(first.startDay, first.endDay)}").performScrollTo().performClick()
                    compose.onNodeWithText("预览移交").performScrollTo().performClick()
                    await("确认保存")
                    compose.onNodeWithText("确认保存").performClick()
                    compose.waitUntil(15_000) { compiled().subscriptions.values.any { it.profile.name == splitName } }
                    val split = compiled().subscriptions.values.single { it.profile.name == splitName }.id
                    assertEquals(split, compiled().cash.getValue(cash).subscription)
                    await("资料")
                    compose.onNodeWithText("资料").performScrollTo().performClick()
                    await("合并或拆分订阅")
                    compose.onNodeWithText("合并或拆分订阅").performScrollTo().performClick()
                    compose.onNode(hasText("目标订阅") and hasClickAction()).performClick()
                    compose.onNode(hasText(target.name) and hasAnyAncestor(isPopup())).performScrollTo().performClick()
                    compose.onNodeWithText("预览移交").performScrollTo().performClick()
                    await("确认保存")
                    compose.onNodeWithText("确认保存").performClick()
                    compose.waitUntil(15_000) { compiled().subscriptions[split]?.removed == true }
                    assertEquals(LedgerId(target.id), compiled().cash.getValue(cash).subscription)
                    assertEquals(LedgerId(source.id), compiled().entitlements.getValue(LedgerId(next.id)).subscription)
                    assertTrue(compiled().subscriptions.getValue(LedgerId(target.id)).aliases.contains(splitName))
                }
            } finally {
                runBlocking { store.update("清理移交验收订阅") { state ->
                    val ids = state.subscriptions.values.filter { it.id in setOf(source.id, target.id) || it.name == splitName }.mapTo(mutableSetOf(), Subscription::id)
                    state.copy(subscriptions = state.subscriptions - ids, payments = state.payments.filterValues { it.subscriptionId !in ids })
                } }
            }
        }
    }

    @Test fun ordinaryPendingPaymentAndTwoRefundsUseOneOriginalCashFact() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        LedgerStore.open(context).use { store ->
            val today = runBlocking { store.awaitState().businessToday() }
            val id = newId()
            val owner = LedgerId(id)
            val name = "资金验收 ${id.takeLast(8)}"
            val subscription = Subscription(id, name, startDay = today)
            runBlocking { store.update("登记资金验收订阅") { it.copy(subscriptions = it.subscriptions + (id to subscription)) } }
            fun compiled() = runBlocking { store.awaitCompiled() }
            try {
                val intent = Intent(context, MainActivity::class.java).putExtra(RenewalReminders.EXTRA_SUBSCRIPTION_ID, id)
                ActivityScenario.launch<MainActivity>(intent).use {
                    await("记一笔")
                    compose.onNodeWithText("记一笔").performScrollTo().performClick()
                    await("实付金额待确认")
                    compose.onNodeWithText("实付金额待确认").performScrollTo().performClick()
                    compose.onNodeWithText("补录提醒日期（可留空）").performScrollTo().performClick()
                    compose.onNodeWithText("确定").performClick()
                    compose.onNodeWithText("一个月").performScrollTo().performClick()
                    compose.onNodeWithText("保存").performClick()
                    compose.waitUntil(15_000) { compiled().cash.values.any { it.subscription == owner } }
                    val cash = compiled().cash.values.single { it.subscription == owner }
                    assertEquals(RecordedAmount.Pending, cash.original)
                    await("资金明细")
                    compose.onNodeWithText("资金明细").performScrollTo().performClick()
                    await("补录金额")
                    compose.onNodeWithText("补录金额").performScrollTo().performClick()
                    compose.onNode(hasText("金额状态") and hasClickAction()).performScrollTo().performClick()
                    compose.onNode(hasText("金额已知") and hasAnyAncestor(isPopup())).performClick()
                    compose.onNode(hasText("实付金额") and hasSetTextAction()).performScrollTo().performTextReplacement("60")
                    previewAndSave()
                    compose.waitUntil(15_000) { compiled().cash[cash.id]?.value?.complete == true }
                    assertEquals(0, compiled().cash.getValue(cash.id).value.known.compareTo("60".toBigDecimal()))
                    repeat(2) { index ->
                        await("登记退款")
                        compose.onNodeWithText("登记退款").performScrollTo().performClick()
                        compose.onNode(hasText("退款金额") and hasSetTextAction()).performScrollTo().performTextReplacement(if (index == 0) "10" else "5")
                        previewAndSave()
                        compose.waitUntil(15_000) { compiled().refunds.values.count { it.payment == cash.id } == index + 1 }
                    }
                    assertEquals(2, compiled().refunds.values.count { it.payment == cash.id })
                    assertEquals(1, compiled().cash.values.count { it.subscription == owner })
                    val identities = compiled().refunds.values.filter { it.payment == cash.id }.mapTo(mutableSetOf()) { it.id }
                    compose.onAllNodes(hasText("更正退款") and hasClickAction())[0].performScrollTo().performClick()
                    compose.onNode(hasText("退款金额") and hasSetTextAction()).performScrollTo().performTextReplacement("12")
                    previewAndSave()
                    compose.waitUntil(15_000) { compiled().refunds.values.any { it.id in identities && (it.original as? RecordedAmount.Known)?.value?.value == "12" } }
                    assertEquals(identities, compiled().refunds.values.filter { it.payment == cash.id }.mapTo(mutableSetOf()) { it.id })
                }
            } finally {
                runBlocking { store.update("移除资金验收订阅") { it.copy(subscriptions = it.subscriptions - id, payments = it.payments.filterValues { payment -> payment.subscriptionId != id }) } }
            }
        }
    }

    @Test fun createsTrialPendingAddonAndFuturePlanThenCancelsRenewal() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        LedgerStore.open(context).use { store ->
            val today = runBlocking { store.awaitState().businessToday() }
            val id = newId()
            val subscription = Subscription(id, "权益验收 ${id.takeLast(8)}", startDay = today)
            runBlocking { store.update("登记权益验收订阅") { it.copy(subscriptions = it.subscriptions + (id to subscription)) } }
            val owner = LedgerId(id)
            fun own() = runBlocking { store.awaitCompiled() }.entitlements.values.filter { it.subscription == owner }
            try {
                val intent = Intent(context, MainActivity::class.java).putExtra(RenewalReminders.EXTRA_SUBSCRIPTION_ID, id)
                ActivityScenario.launch<MainActivity>(intent).use {
                    await("权益管理")
                    compose.onNodeWithText("权益管理").performScrollTo().performClick()
                    await("登记权益")
                    compose.onNodeWithText("登记权益").performClick()
                    compose.onNode(hasText("套餐名称") and hasSetTextAction()).performTextReplacement("7 天试用")
                    compose.onNodeWithText("预计首次扣款日（可留空）").performScrollTo().performClick()
                    compose.onNodeWithText("确定").performClick()
                    compose.onNode(hasText("预计首次扣款金额（可留空）") and hasSetTextAction()).performScrollTo().performTextReplacement("20")
                    previewAndSave()
                    compose.waitUntil(15_000) { own().any { it.definition.source == EntitlementSource.TRIAL } }
                    val trial = own().single()
                    val trialLedger = runBlocking { store.awaitCompiled() }
                    assertEquals(0, LedgerQueries(trialLedger).entitlementCost(trial.id).known.signum())
                    assertTrue(trialLedger.cash.values.none { it.subscription == owner })
                    await("7 天试用")
                    await("登记权益")
                    compose.onNodeWithText("登记权益").performClick()
                    compose.onNode(hasText("权益类型") and hasClickAction()).performClick()
                    compose.onNode(hasText("附加权益") and hasAnyAncestor(isPopup())).performClick()
                    compose.onNode(hasText("套餐名称") and hasSetTextAction()).performTextReplacement("附加服务")
                    compose.onNode(hasText("付款情况") and hasClickAction()).performScrollTo().performClick()
                    compose.onNode(hasText("实付金额待确认") and hasAnyAncestor(isPopup())).performClick()
                    compose.onNodeWithText("补录提醒日期（可留空）").performScrollTo().performClick()
                    compose.onNodeWithText("确定").performClick()
                    previewAndSave()
                    compose.waitUntil(15_000) { own().any { it.definition.coverage == CoverageKind.ADDON } }
                    val afterAddon = runBlocking { store.awaitCompiled() }
                    val cash = afterAddon.cash.values.single { it.subscription == owner }
                    assertEquals(RecordedAmount.Pending, cash.original)
                    assertTrue(LedgerQueries(afterAddon).notices(today).any { it.fact == cash.id && it.kind == LedgerNoticeKind.CASH_PENDING })
                    await("计划套餐变更")
                    compose.onNodeWithText("计划套餐变更").performClick()
                    compose.onNode(hasText("新套餐名称") and hasSetTextAction()).performTextReplacement("基础套餐")
                    previewAndSave()
                    compose.waitUntil(15_000) { LedgerQueries(runBlocking { store.awaitCompiled() }).notices(today).any { it.subscription == owner && it.kind == LedgerNoticeKind.PLAN_CHANGE } }
                    compose.onNodeWithText("调整自动续费").performClick()
                    previewAndSave()
                    compose.waitUntil(15_000) { !LedgerQueries(runBlocking { store.awaitCompiled() }).renewalEnabled(owner, today) }
                    val final = runBlocking { store.awaitCompiled() }
                    assertTrue(final.facts.activeFacts.any { (it.payload as? LedgerEventPayload.RenewalCancel)?.subscription == owner })
                }
            } finally {
                runBlocking { store.update("移除权益验收订阅") { it.copy(subscriptions = it.subscriptions - id, payments = it.payments.filterValues { payment -> payment.subscriptionId != id }) } }
            }
        }
    }

    private fun await(text: String) {
        try { compose.waitUntil(15_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() } }
        catch (timeout: ComposeTimeoutException) {
            val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true)
            throw AssertionError(roots.fetchSemanticsNodes().indices.joinToString("\n") { roots[it].printToString(maxDepth = 12) }, timeout)
        }
    }

    private fun previewAndSave() {
        compose.onNodeWithText("预览").performClick()
        await("确认保存")
        compose.onNodeWithText("确认保存").performClick()
    }
}
