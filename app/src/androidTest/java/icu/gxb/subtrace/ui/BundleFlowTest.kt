package icu.gxb.subtrace.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.data.RecordKind
import icu.gxb.subtrace.data.RecordRef
import icu.gxb.subtrace.data.StalePreviewException
import icu.gxb.subtrace.data.previewBundleChange
import icu.gxb.subtrace.data.eventlog.ScreenLedgerProjection
import icu.gxb.subtrace.data.eventlog.BillingPeriod
import icu.gxb.subtrace.data.eventlog.CurrencyCode
import icu.gxb.subtrace.data.eventlog.DecimalValue
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.PeriodUnit
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.domain.AllocationRule
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundlePart
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PlanUpgrade
import icu.gxb.subtrace.domain.Reports
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.platform.BeijingCalendar
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class BundleFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @org.junit.Before fun openSubscriptions() = compose.openLibrary()

    @Test
    fun changingAndRemovingUpgradeSourcePreviewsCostsAndRestoresActualCash() {
        val key = UUID.randomUUID().toString()
        val label = key.takeLast(8)
        val start = BeijingCalendar.today() - 50
        val lite = Subscription(UUID.randomUUID().toString(), "Lite $label", startDay = start)
        val other = Subscription(UUID.randomUUID().toString(), "独立权益 $label", startDay = start)
        val purchase = Bundle(key, "升级抵扣 $label", Money("200", "CNY"), start, start, start + 100, allocationRule = AllocationRule.EQUAL)
        val partIds = setOf(lite.id, other.id)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            val original = runBlocking {
                store.update("登记原始购买") { state ->
                    Billing.saveBundle(state, purchase, listOf(lite, other).map { BundlePart(it, start, start + 100) })
                }
                store.snapshot.first()
            }
            val source = original.state.payments.values.single { it.bundleId == key && it.subscriptionId == lite.id }
            val target = Payment(UUID.randomUUID().toString(), lite.id, start + 50, start + 50, start + 416, Money("150", "CNY"),
                planName = "Standard", upgrade = PlanUpgrade(source.id, lite.name, Money("100", "CNY")))
            try {
                runBlocking { store.update("登记个人升级") { it.copy(payments = it.payments + (target.id to target)) } }
                val initialUpgrade = runBlocking { store.snapshot.first() }
                click("联合会员")
                enter("搜索联合会员或子订阅", label)
                find(hasText(purchase.name) and hasClickAction() and !hasSetTextAction()).performClick()
                click("编辑")
                enter("实付总额", "240")
                click("保存")
                find(hasText("Standard", substring = true)).assertIsDisplayed()
                assertEquals("200", runBlocking { store.state.first().bundles.getValue(key).total.amount })
                click("确认分摊")
                find(hasText("修改历史") and hasClickAction()).assertIsDisplayed()
                val adjusted = runBlocking { store.state.first() }
                assertEquals(0, Billing.upgradeBreakdown(lite, adjusted.payments.values, target.id)!!.cost!!.compareTo(210.toBigDecimal()))
                val stale = adjusted.previewBundleChange(key) { Billing.removeBundle(it, key) }
                click("编辑")
                click(lite.name)
                click("移除")
                click("保存")
                find(hasText("保留为独立服务记录", substring = true)).assertIsDisplayed()
                assertEquals(target, runBlocking { store.state.first().payments.getValue(target.id) })
                click("确认分摊")
                find(hasText("修改历史") and hasClickAction()).assertIsDisplayed()
                runBlocking {
                    val detached = store.state.first()
                    assertEquals(target.copy(upgrade = null), detached.payments.getValue(target.id))
                    assertTrue(runCatching { store.update("提交旧预览", stale::applyTo) }.exceptionOrNull() is StalePreviewException)
                    val restore = store.previewRestore(initialUpgrade.newestRevision!!.id, RecordRef(RecordKind.BUNDLE, key))
                    assertTrue(restore.changes.any { it.record == RecordRef(RecordKind.PAYMENT, target.id) })
                    store.restore(restore)
                    val restored = store.state.first()
                    assertEquals(target, restored.payments.getValue(target.id))
                    assertEquals(0, Billing.upgradeBreakdown(lite, restored.payments.values, target.id)!!.cost!!.compareTo(200.toBigDecimal()))
                    val forget = restored.previewBundleChange(key) { Billing.removeBundle(it, key) }
                    store.update("移除联合会员并保留凭证", forget::applyTo)
                    val parsed = store.parseBackup(store.exportBackup())
                    val receipt = ScreenLedgerProjection(parsed.eventBackup.compiled, BeijingCalendar.today()).state()
                    assertEquals(target, receipt.payments.getValue(target.id))
                    assertEquals(0, Billing.upgradeBreakdown(lite, receipt.payments.values, target.id)!!.cost!!.compareTo(200.toBigDecimal()))
                }
            } finally {
                runBlocking { store.update("移除升级抵扣验收记录") { state ->
                    state.copy(bundles = state.bundles - key, bundleReceipts = state.bundleReceipts - key,
                        payments = state.payments.filterValues { it.subscriptionId !in partIds }, subscriptions = state.subscriptions - partIds)
                } }
            }
        }
    }

    @Test
    fun bundleSearchRestoresScrollAfterNoMatchesAndLimitsLongTitles() {
        val today = BeijingCalendar.today()
        val prefix = "联合会员滚动 ${UUID.randomUUID().toString().take(8)}"
        val entries = (0 until 14).map { index ->
            val id = UUID.randomUUID().toString()
            val title = if (index == 13) "$prefix ${"长标题".repeat(32)}" else "$prefix $index"
            val bundle = Bundle(id, title, Money("18.00", "CNY"), today - index, today, today + 14)
            val member = Subscription(UUID.randomUUID().toString(), "影音子订阅 $index", startDay = today)
            bundle to BundlePart(member, today, today + 14)
        }
        val lastTitle = entries.last().first.name
        val bundleIds = entries.map { it.first.id }.toSet()
        val memberIds = entries.map { it.second.subscription.id }.toSet()
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(target).use { store ->
            runBlocking {
                store.update("登记联合会员滚动验收记录") { state ->
                    entries.fold(state) { ledger, (bundle, member) -> Billing.saveBundle(ledger, bundle, listOf(member)) }
                }
            }
            try {
                click("联合会员")
                val search = find(hasText("搜索联合会员或子订阅") and hasSetTextAction())
                search.performTextReplacement(prefix)
                val grid = compose.onNode(hasScrollAction())
                val last = hasText(lastTitle) and hasClickAction()
                grid.performScrollToNode(last)
                compose.onNode(last).assertIsDisplayed()
                val title = compose.onNode(hasText(lastTitle), useUnmergedTree = true)
                title.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read ->
                    val layouts = mutableListOf<TextLayoutResult>()
                    assertTrue(read(layouts))
                    val layout = layouts.single()
                    assertEquals(2, layout.lineCount)
                    assertTrue(layout.isLineEllipsized(1))
                }
                val axis = SemanticsProperties.VerticalScrollAxisRange
                val scroll = grid.fetchSemanticsNode().config[axis].value()
                assertTrue(scroll > 0f)

                search.performTextReplacement("$prefix 无此项目")
                find(hasText("没有符合条件的联合会员")).assertIsDisplayed()
                search.performTextReplacement(prefix)
                compose.waitUntil(5_000) { compose.onNode(last).isDisplayed() }
                assertEquals(scroll, grid.fetchSemanticsNode().config[axis].value(), 0.01f)
            } finally {
                runBlocking {
                    store.update("移除联合会员滚动验收记录") {
                        it.copy(bundles = it.bundles - bundleIds, bundleReceipts = it.bundleReceipts - bundleIds,
                            subscriptions = it.subscriptions - memberIds,
                            payments = it.payments.filterValues { payment -> payment.bundleId !in bundleIds })
                    }
                }
            }
        }
    }

    @Test
    fun searchesArchivedBundleByMemberAndClearsFilters() {
        val suffix = UUID.randomUUID().toString().take(8)
        val today = BeijingCalendar.today()
        val member = Subscription(UUID.randomUUID().toString(), "影音子订阅 $suffix", startDay = today)
        val bundle = Bundle(UUID.randomUUID().toString(), "联合会员 $suffix", Money("18.00", "CNY"), today, today, today + 14, archived = true)
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(target).use { store ->
            runBlocking {
                store.update("登记已归档联合会员") {
                    Billing.saveBundle(it, bundle, listOf(BundlePart(member, today, today + 14)))
                }
            }
            try {
                click("联合会员")
                enter("搜索联合会员或子订阅", member.name)
                find(hasText(bundle.name) and hasClickAction()).assertIsDisplayed()
                click("包含已归档")
                find(hasText("没有符合条件的联合会员")).assertIsDisplayed()
                compose.onNode(hasText(bundle.name) and hasClickAction()).assertDoesNotExist()
                click("清除筛选")
                find(hasText("搜索联合会员或子订阅") and hasSetTextAction()).assertIsDisplayed()
            } finally {
                runBlocking {
                    store.update("移除已归档联合会员验收记录") {
                        it.copy(bundles = it.bundles - bundle.id, subscriptions = it.subscriptions - member.id,
                            payments = it.payments.filterValues { payment -> payment.bundleId != bundle.id })
                    }
                }
            }
        }
    }

    @Test
    fun emptyBundleSubmissionShowsInlineErrorsAndKeepsJournalUnchanged() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(target).use { store ->
            val before = runBlocking { store.history.first() }.firstOrNull()?.id
            click("联合会员")
            find(createBundleAction).performClick()
            click("保存")
            find(hasText("请输入联合会员名称")).assertIsDisplayed()
            find(hasText("请输入实付总额")).assertIsDisplayed()
            enter("联合会员名称", "未通过校验的联合会员")
            enter("实付总额", "25")
            click("新建子订阅")
            val expandedMember = hasText("新建子订阅") and
                SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已展开")
            find(expandedMember).performClick()
            click("保存")
            val memberError = compose.onNode(hasText("请输入子订阅名称"))
            compose.waitUntil(5_000) { memberError.isDisplayed() }
            assertEquals(before, runBlocking { store.history.first() }.firstOrNull()?.id)
            compose.onNode(hasContentDescription("返回")).performClick()
            click("放弃")
        }
    }

    @Test
    fun searchesExistingMembersByCategoryAndRetainsSelectionOnRecreation() {
        val id = UUID.randomUUID().toString()
        val category = "影音验收 ${id.take(8)}"
        val name = "音乐会员 ${id.take(8)}"
        val subscription = Subscription(id, name, category, BeijingCalendar.today(), TrackingMode.MANUAL)
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(target).use { store ->
            runBlocking {
                store.update("添加音乐会员") { it.copy(subscriptions = it.subscriptions + (id to subscription)) }
            }
            try {
                click("联合会员")
                find(createBundleAction).performClick()
                click("关联已有订阅")
                enter("搜索名称或分类", "无此订阅 $id")
                find(hasText("没有匹配的订阅")).assertIsDisplayed()
                enter("搜索名称或分类", category)
                click(name)
                compose.activityRule.scenario.recreate()
                find(hasText(name) and hasClickAction()).assertIsDisplayed()
            } finally {
                runBlocking {
                    store.update("移除音乐会员验收记录") { it.copy(subscriptions = it.subscriptions - id) }
                }
            }
        }
    }

    @Test
    fun linkedMemberContinuesAfterPrepaidServiceAndKeepsEditedDuration() {
        val day = BeijingCalendar.today()
        val id = UUID.randomUUID().toString()
        val name = "续接验收 ${id.take(8)}"
        val member = Subscription(id, "影音 ${id.take(8)}", startDay = day - 10, mode = TrackingMode.MANUAL)
        val payments = listOf(
            Payment(UUID.randomUUID().toString(), id, day - 10, day - 10, day + 7, Money("10", "CNY")),
            Payment(UUID.randomUUID().toString(), id, day, day + 7, day + 46, Money("25", "CNY")),
        ).associateBy(Payment::id)
        LedgerStore.open(compose.activity).use { store ->
            runBlocking { store.update("登记连续预付权益") {
                it.copy(subscriptions = it.subscriptions + (id to member), payments = it.payments + payments)
            } }
            val recorded = runBlocking { store.awaitState() }.payments.filterKeys { it in payments }
            assertEquals(payments.keys, recorded.keys)
            try {
                click("联合会员")
                find(createBundleAction).performClick()
                enter("联合会员名称", name)
                enter("实付总额", "30")
                val link = find(hasText("关联已有订阅") and hasClickAction())
                link.performScrollTo().assertIsDisplayed().performClick()
                enter("搜索名称或分类", member.name)
                find(hasText(member.name) and hasClickAction() and !hasSetTextAction()).performClick()
                val start = day + 46
                val follow = "接续已有权益 · ${dateText(start)}"
                find(hasText(follow)).assertIsDisplayed()
                find(hasText("服务起始日") and hasText(dateText(start))).assertIsDisplayed()
                find(hasText("到期日") and hasText(dateText(java.time.LocalDate.ofEpochDay(start).plusMonths(1).toEpochDay()))).assertIsDisplayed()
                compose.reviewCapture("bundle-continue")
                click(follow)
                compose.waitForIdle()
                assertTrue(compose.onAllNodes(hasText("服务起始日") and hasText(dateText(day))).fetchSemanticsNodes().size == 2)
                click(follow)
                click("按天数")
                enter("权益天数", "45")
                compose.activityRule.scenario.recreate()
                find(hasText("权益天数") and hasText("45")).assertIsDisplayed()
                click("保存")
                compose.waitUntil(15_000) { runBlocking { store.awaitState().bundles.values.any { it.name == name } } }
                val state = runBlocking { store.awaitState() }
                val purchase = state.bundles.values.single { it.name == name }
                val saved = state.payments.values.single { it.bundleId == purchase.id }
                assertEquals(start, saved.startDay)
                assertEquals(start + 45, saved.endDay)
                assertEquals(day, purchase.paidDay)
                assertEquals(recorded, state.payments.filterKeys { it in payments })
            } finally {
                runBlocking { store.update("清理续接验收") { state ->
                    val bundle = state.bundles.values.firstOrNull { it.name == name }
                    state.copy(bundles = state.bundles.filterKeys { it != bundle?.id },
                        payments = state.payments.filterValues { it.subscriptionId != id }, subscriptions = state.subscriptions - id)
                } }
            }
        }
    }

    @Test
    fun createsUnallocatedBundleAndPreviewsAllocationBeforeSaving() {
        val suffix = UUID.randomUUID().toString().take(8)
        val name = "分摊验收 $suffix"
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val currency = runBlocking { LedgerStore.open(target).use { it.state.first().fx.baseCurrency } }
        val total = displayAmount(100.toBigDecimal(), currency)
        val zero = displayAmount(0.toBigDecimal(), currency)

        click("联合会员")
        find(createBundleAction).performClick()
        enter("联合会员名称", name)
        enter("实付总额", "100")
        click("新建子订阅")
        enter("子订阅名称", "音乐 $suffix")
        click("按天数")
        enter("权益天数", "12")
        find(hasText("待确定")).assertIsDisplayed()
        find(hasText(total)).assertIsDisplayed()
        click("保存")
        click(name)
        find(hasText("待分摊")).assertIsDisplayed()
        checkLedger(name, "100", "0")

        click("编辑")
        enter("本次服务标准价（$currency）", "40")
        find(hasText("分摊金额")).assertIsDisplayed()
        find(hasText(total)).assertIsDisplayed()
        find(hasText(zero)).assertIsDisplayed()
        checkLedger(name, "100", "0")
        click("保存")
        compose.activityRule.scenario.recreate()
        click("确认分摊")
        find(hasText("修改历史") and hasClickAction()).assertIsDisplayed()
        checkLedger(name, "0", "100")
    }

    @Test
    fun switchesIncompletePriceAllocationToEqualAndMarksAGift() {
        val today = BeijingCalendar.today()
        val key = UUID.randomUUID().toString()
        val label = key.takeLast(8)
        val member = Subscription(UUID.randomUUID().toString(), "音乐 $label", startDay = today, standardPrice = Money("15", "CNY"))
        val gift = Subscription(UUID.randomUUID().toString(), "赠品 $label", startDay = today)
        val bundle = Bundle(key, "均摊验收 $label", Money("148", "CNY"), today, today, today + 30)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            runBlocking {
                store.update("登记打包购买") { state ->
                    Billing.saveBundle(state, bundle, listOf(member, gift).map { BundlePart(it, today, today + 30) })
                }
            }
            try {
                click("联合会员")
                enter("搜索联合会员或子订阅", label)
                find(hasText(bundle.name) and hasClickAction() and !hasSetTextAction()).performClick()
                find(hasText("待分摊")).assertIsDisplayed()
                click("编辑")
                click("按完整标准价比例")
                click("平均分摊")
                click(gift.name)
                click("赠送（零分摊）")
                click("保存")
                click("确认分摊")
                find(hasText("修改历史") and hasClickAction()).assertIsDisplayed()
                val state = runBlocking { store.state.first() }
                assertEquals(AllocationRule.EQUAL, state.bundles.getValue(key).allocationRule)
                val amounts = state.payments.values.filter { it.bundleId == key }.associate { it.subscriptionId to it.amount?.amount }
                assertEquals(mapOf(member.id to "148", gift.id to "0"), amounts)
            } finally {
                runBlocking {
                    store.update("移除联合会员验收记录") { state ->
                        state.copy(bundles = state.bundles - key, subscriptions = state.subscriptions - setOf(member.id, gift.id),
                            payments = state.payments.filterValues { it.bundleId != key })
                    }
                }
            }
        }
    }

    @Test
    fun renewalCreatesAnIndependentPurchaseAndKeepsItsPriorReceiptVisible() {
        val today = BeijingCalendar.today()
        val owner = Subscription(UUID.randomUUID().toString(), "续购成员", startDay = today - 30)
        val bundle = Bundle(UUID.randomUUID().toString(), "续购验收 ${UUID.randomUUID().toString().take(8)}", Money("30", "CNY"),
            today - 30, today - 30, today, allocationRule = AllocationRule.EQUAL)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            runBlocking { store.update("登记原联合购买") { Billing.saveBundle(it, bundle, listOf(BundlePart(owner, today - 30, today))) } }
            try {
                click("联合会员")
                enter("搜索联合会员或子订阅", bundle.name)
                find(hasText(bundle.name) and hasClickAction() and !hasSetTextAction()).performClick()
                click("登记续购")
                enter("实付总额", "45")
                click("保存")
                find(hasText("其他购买")).assertIsDisplayed()
                val state = runBlocking { store.awaitState() }
                val renewal = state.bundles.values.single { it.relationshipId == bundle.id }
                assertEquals("45", renewal.total.amount)
                assertEquals("30", state.bundles.getValue(bundle.id).total.amount)
                assertEquals(2, state.payments.values.count { it.subscriptionId == owner.id })
            } finally {
                runBlocking { store.update("清理联合续购记录") { state ->
                    val ids = state.bundles.values.filter { it.id == bundle.id || it.relationshipId == bundle.id }.mapTo(mutableSetOf(), Bundle::id)
                    state.copy(bundles = state.bundles - ids, subscriptions = state.subscriptions - owner.id,
                        payments = state.payments.filterValues { it.subscriptionId != owner.id })
                } }
            }
        }
    }

    @Test
    fun subscriptionPriceEditPreservesPendingPurchaseShares() {
        val today = BeijingCalendar.today()
        val key = UUID.randomUUID().toString().take(8)
        val video = Subscription(UUID.randomUUID().toString(), "标准价验收 $key", startDay = today)
        val musicId = UUID.randomUUID().toString()
        val bundleId = UUID.randomUUID().toString()
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(target).use { store ->
            runBlocking {
                store.update("登记待分摊权益") { state ->
                    val currency = state.fx.baseCurrency
                    val music = video.copy(id = musicId, name = "音乐 $key", standardPrice = state.money("15", currency, null))
                    val bundle = Bundle(bundleId, "组合 $key", state.money("148", currency, null), today, today, today + 30)
                    Billing.saveBundle(state, bundle, listOf(music, video).map { BundlePart(it, today, today + 30) })
                }
            }
            try {
                enter("搜索订阅", video.name)
                val row = hasText(video.name) and hasClickAction() and !hasSetTextAction()
                compose.onNodeWithTag("subscription-directory").performScrollToNode(row)
                compose.onNode(row).performClick()
                find(hasContentDescription("编辑") and hasClickAction()).performClick()
                click("更多信息")
                enter("标准价（可留空）", "15")
                click("保存")
                find(hasContentDescription("修改历史") and hasClickAction()).assertIsDisplayed()
                val state = runBlocking { store.state.first() }
                assertEquals("15", state.subscriptions.getValue(video.id).standardPrice?.amount)
                assertEquals(listOf(null, null), state.payments.values.filter { it.bundleId == bundleId }.map { it.amount?.amount })
            } finally {
                runBlocking {
                    store.update("清除标准价验收记录") { state ->
                        state.copy(bundles = state.bundles - bundleId, subscriptions = state.subscriptions - setOf(video.id, musicId),
                            payments = state.payments.filterValues { it.bundleId != bundleId })
                    }
                }
            }
        }
    }

    @Test
    fun standardPriceEditorAndHistoryShowAConfirmedFutureIncrease() {
        val today = BeijingCalendar.today()
        val key = UUID.randomUUID().toString().take(8)
        val subscriptionId = UUID.randomUUID().toString()
        val name = "价格历史 $key"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            val plan = runBlocking {
                store.update("登记价格历史验收订阅") { state ->
                    val subscription = Subscription(subscriptionId, name, startDay = today, mode = TrackingMode.CYCLE,
                        standardPrice = state.money("10", state.fx.baseCurrency, null))
                    state.copy(subscriptions = state.subscriptions + (subscriptionId to subscription))
                }
                val compiled = store.awaitCompiled()
                val plan = compiled.plans.values.single { it.subscription == LedgerId(subscriptionId) }.id
                val state = store.awaitState()
                val price = state.money("20", state.fx.baseCurrency, null)
                val prepared = requireNotNull(store.preparePlanPrice(plan, BillingPeriod(PeriodUnit.MONTH, 1), today + 7,
                    RecordedAmount.Known(DecimalValue(price.amount), CurrencyCode(price.currency)), price))
                store.commitPrepared(prepared, null)
                plan
            }
            try {
                enter("搜索订阅", key)
                val row = hasText(name) and hasClickAction() and !hasSetTextAction()
                compose.onNodeWithTag("subscription-directory").performScrollToNode(row)
                compose.onNode(row).performClick()
                find(hasText("涨价生效日")).assertIsDisplayed()
                click("登记标准价")
                enter("标准价（可留空）", "15")
                click("保存")
                compose.waitUntil(timeoutMillis = 20_000) {
                    runBlocking { store.awaitState().subscriptions.getValue(subscriptionId).standardPrice?.amount == "15" }
                }
                val compiled = runBlocking { store.awaitCompiled() }
                val increase = LedgerQueries(compiled).priceIncreases().single { it.plan == plan }
                assertEquals(today + 7, increase.day)
                assertEquals("15", increase.previous.value.value)
                assertEquals("20", increase.current.value.value)
                click("标准价历史")
                find(hasText("${dateText(today + 7)}")).assertIsDisplayed()
                find(hasText("${dateText(today)}")).assertIsDisplayed()
                click("关闭")
            } finally {
                runBlocking { store.update("清除价格历史验收记录") { it.copy(subscriptions = it.subscriptions - subscriptionId) } }
            }
        }
    }

    private fun checkLedger(name: String, pending: String, assigned: String) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            val ledger = store.state.first()
            val bundle = ledger.bundles.values.single { it.name == name }
            val members = ledger.payments.values.filter { it.bundleId == bundle.id }
            val member = members.single()
            assertEquals(12L, requireNotNull(member.endDay) - member.startDay)
            assertEquals(0, ledger.fx.display(Billing.unallocated(bundle, members)).compareTo(pending.toBigDecimal()))
            val cost = member.amount?.base?.toBigDecimal() ?: 0.toBigDecimal()
            assertEquals(0, ledger.fx.display(cost).compareTo(assigned.toBigDecimal()))
            val report = Reports.calculate(ledger, bundle.paidDay, bundle.paidDay + 1)
            val cash = report.payments.filter { it.name == name || it.name == ledger.subscriptions.getValue(member.subscriptionId).name }
            assertEquals(name, cash.single().name)
            assertEquals(0, cash.single().amountBase.compareTo(100.toBigDecimal()))
        }
    }

    private fun enter(label: String, value: String) =
        find(hasText(label) and hasSetTextAction()).performTextReplacement(value)

    private fun click(label: String) = find(hasText(label) and hasClickAction()).performClick()

    private fun find(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        var found: SemanticsNodeInteraction? = null
        compose.waitUntil(timeoutMillis = 35_000) {
            val matches = compose.onAllNodes(matcher)
            found = matches.fetchSemanticsNodes().indices.map { matches[it] }.firstOrNull { it.isDisplayed() }
            if (found == null) {
                val scrollable = compose.onAllNodes(matcher and hasAnyAncestor(hasScrollAction()))
                if (scrollable.fetchSemanticsNodes().isNotEmpty()) found = scrollable[0].performScrollTo()
            }
            found != null
        }
        return requireNotNull(found)
    }
}
