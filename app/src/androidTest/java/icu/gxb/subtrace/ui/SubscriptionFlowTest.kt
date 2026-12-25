package icu.gxb.subtrace.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.printToString
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.DirectoryPreferences
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PaymentSource
import icu.gxb.subtrace.domain.PlanUpgrade
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.domain.UpgradeCompensationMethod
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class SubscriptionFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private var previousDirectory = DirectoryPreferences()

    @Before fun resetDirectoryPreferences() = runBlocking {
        LedgerStore.open(InstrumentationRegistry.getInstrumentation().targetContext).use { store ->
            previousDirectory = store.awaitState().presentation.directory
            store.update("初始化订阅列表验收偏好") { it.copy(presentation = it.presentation.copy(directory = DirectoryPreferences())) }
        }
        compose.openLibrary()
    }

    @After fun restoreDirectoryPreferences() = runBlocking {
        LedgerStore.open(InstrumentationRegistry.getInstrumentation().targetContext).use { store ->
            store.update("恢复订阅列表验收偏好") { it.copy(presentation = it.presentation.copy(directory = previousDirectory)) }
        }
    }

    @Test
    fun createsAnEditableFieldTemplateFromSettings() {
        val name = "测试模板 ${newId().take(8)}"
        waitForDirectory()
        compose.onNodeWithContentDescription("设置").performClick()
        clickText("字段模板")
        clickText("新建字段模板")
        enterText("模板名称", name)
        clickText("添加字段")
        enterText("字段名称", "用量")
        clickText("字段类型")
        clickText("数字")
        clickText("必填")
        clickText("保存")
        clickText(name)
        waitFor("用量")
        waitFor("数字")
        compose.onNode(hasText("必填") and hasClickAction()).assertIsSelected()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            val template = runBlocking { store.state.first().fieldTemplates.values.single { it.name == name } }
            runBlocking { store.update("移除字段模板验证记录") { it.copy(fieldTemplates = it.fieldTemplates - template.id) } }
        }
    }

    @Test
    fun directoryShowsLifetimeAndSuspectedFieldValueRequiresConfirmedSaving() {
        val name = "lifetime-${newId().take(8)}.example.com"
        val sampleLink = "https://example.com/control?access_token=sample-test-value"
        val publicLink = "https://example.com/control"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.waitUntil(35_000) { compose.onAllNodesWithContentDescription("新建订阅").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("新建订阅").performClick()
        enterText("订阅名称", name)
        clickText("终身订阅")
        clickText("字段模板")
        clickText("域名")
        enterText("注册商", "示例注册商")
        enterText("管理链接", sampleLink)
        waitFor("疑似含有敏感信息")
        clickText("保存")
        waitFor("发现疑似敏感信息")
        compose.onNode(hasText(sampleLink) and hasAnyAncestor(isDialog())).assertDoesNotExist()
        clickText("返回修改")
        LedgerStore.open(context).use { store ->
            assertTrue(runBlocking { store.state.first().subscriptions.values.none { it.name == name } })
            visibleNode("管理链接", hasText("管理链接") and hasSetTextAction()).performTextReplacement(publicLink)
            clickText("保存")
            waitForDirectory()
            val ledger = runBlocking { store.state.first() }
            val subscription = ledger.subscriptions.values.single { it.name == name }
            val payment = ledger.payments.values.single { it.subscriptionId == subscription.id }
            try {
                assertEquals("builtin:domain", subscription.templateId)
                assertEquals("域名", ledger.fieldTemplates.getValue("builtin:domain").name)
                assertEquals(publicLink, subscription.fieldValues.getValue("builtin:domain").getValue("management-url"))
                assertTrue(payment.lifetime)
                assertEquals(null, payment.paidDay)
                assertEquals(null, payment.endDay)
                val row = hasText(name) and hasClickAction() and !hasSetTextAction()
                compose.onNodeWithTag("subscription-directory").performScrollToNode(row)
                visibleNode(name, row).performClick()
                waitFor("编辑终身权益")
                compose.onNodeWithTag("subscription-date-progress").assertDoesNotExist()
                clickText("资料")
                waitFor("示例注册商")
                clickDescription("编辑")
                visibleNode("管理链接", hasText("管理链接") and hasSetTextAction()).performTextReplacement("https://")
                clickText("字段模板")
                clickText("无")
                clickText("保存")
                waitFor("编辑终身权益")
                val switched = runBlocking { store.state.first() }.subscriptions.getValue(subscription.id)
                assertEquals(null, switched.templateId)
                assertEquals(subscription.fieldValues, switched.fieldValues)
            } finally {
                runBlocking { store.update("移除终身权益验证记录") {
                    it.copy(subscriptions = it.subscriptions - subscription.id, payments = it.payments - payment.id)
                } }
            }
        }
    }

    @Test
    fun credentialConfirmationAndSaveContinueAfterActivityRecreation() {
        val name = "保存验证 ${newId().take(8)}"
        val sampleLink = "https://example.com/control?access_token=sample-test-value"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            try {
                waitForDirectory()
                compose.onNodeWithContentDescription("新建订阅").performClick()
                enterText("订阅名称", name)
                clickText("终身订阅")
                clickText("字段模板")
                clickText("域名")
                enterText("管理链接", sampleLink)
                clickText("保存")
                waitFor("发现疑似敏感信息")
                compose.activityRule.scenario.recreate()
                waitFor("发现疑似敏感信息")
                clickText("仍然保存")
                waitForDirectory()
                val saved = runBlocking { store.state.first() }.subscriptions.values.single { it.name == name }
                assertEquals(sampleLink, saved.fieldValues.getValue("builtin:domain").getValue("management-url"))
                assertEquals(1, runBlocking { store.state.first() }.payments.values.count { it.subscriptionId == saved.id })
            } finally {
                runBlocking { store.update("移除保存验证记录") { state ->
                    val ids = state.subscriptions.values.filter { it.name == name }.mapTo(mutableSetOf()) { it.id }
                    state.copy(subscriptions = state.subscriptions - ids, payments = state.payments.filterValues { it.subscriptionId !in ids })
                } }
            }
        }
    }

    @Test
    fun archivedDateEntryStaysOffCashTasksInBothCostSorts() {
        val today = BeijingCalendar.today()
        val id = newId()
        val subscription = Subscription(id, "归档摊销 ${id.take(8)}", startDay = today,
            mode = TrackingMode.MANUAL, status = SubscriptionStatus.ARCHIVED)
        val payment = Payment(newId(), id, today, today, today + 7)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            runBlocking {
                store.update("登记仅日期的归档订阅") {
                    it.copy(subscriptions = it.subscriptions + (id to subscription), payments = it.payments + (payment.id to payment))
                }
            }
            try {
                waitForDirectory()
                val directory = compose.onNodeWithTag("subscription-directory")
                directory.performScrollToNode(hasContentDescription("筛选与排序"))
                compose.onNodeWithContentDescription("切换为卡片").assertIsDisplayed()
                compose.onNodeWithContentDescription("筛选与排序").performClick()
                clickText("状态")
                clickText("已归档")
                clickText("本月摊销")
                clickText("完成")

                val archivedRow = hasText(subscription.name) and hasClickAction()
                directory.performScrollToNode(archivedRow)
                val row = compose.onNode(archivedRow)
                row.assertIsDisplayed().assert(hasText("已归档", substring = true))
                    .assert(!hasText("待补金额", substring = true))
                    .assert(!hasText("金额未知"))
                    .assert(!hasText("本月摊销"))

                directory.performScrollToNode(hasContentDescription("筛选与排序"))
                compose.onNodeWithContentDescription("筛选与排序").performClick()
                clickText("今日摊销")
                clickText("完成")
                directory.performScrollToNode(archivedRow)
                row.assert(hasText("已归档", substring = true))
                    .assert(!hasText("金额未知"))
                    .assert(!hasText("本月未计入报表"))
            } finally {
                runBlocking {
                    store.update("移除归档摊销验收记录") {
                        it.copy(subscriptions = it.subscriptions - id, payments = it.payments - payment.id)
                    }
                }
            }
        }
    }

    @Test
    fun reminderPresetsAndCustomDaysStayInSync() {
        waitForDirectory()
        compose.onNodeWithContentDescription("新建订阅").assertIsDisplayed().performClick()
        clickText("到期提醒")
        val seven = hasText("提前 7 天") and hasClickAction()
        val three = hasText("提前 3 天") and hasClickAction()
        val sameDay = hasText("当天") and hasClickAction()
        compose.onNode(seven).performScrollTo().assertIsSelected()
        compose.onNode(three).performScrollTo().assertIsSelected()
        compose.onNode(sameDay).performScrollTo().assertIsSelected()
        compose.onNode(seven).performScrollTo().performClick().assertIsNotSelected()
        val custom = compose.onNode(hasText("自定义提醒天数") and hasSetTextAction())
        custom.performScrollTo()
        compose.onNode(hasText("3,0") and hasSetTextAction()).assertIsDisplayed()
        custom.performTextReplacement("14，5")
        compose.onNode(hasText("提前 14 天") and hasClickAction()).performScrollTo().assertIsSelected()
        compose.onNode(sameDay).performScrollTo().assertIsNotSelected()
    }

    @Test
    fun hiddenReminderDraftReturnsWithValidationAndLifetimeSavesWithoutIt() {
        val name = "终身订阅 ${newId().take(8)}"
        waitForDirectory()
        clickDescription("新建订阅")
        enterText("订阅名称", name)
        clickText("一个月")
        clickText("到期提醒")
        val days = hasText("自定义提醒天数") and hasSetTextAction()
        compose.onNode(days).performScrollTo().performTextReplacement("7,3,0,")
        clickText("终身订阅")
        compose.onNode(days).assertDoesNotExist()
        clickText("终身订阅")
        compose.onNode(days and hasText("7,3,0,")).assertExists()
        clickText("保存")
        waitFor("提醒天数须为大于或等于 0 的整数")
        compose.reviewCapture("reminder-error")
        clickText("终身订阅")
        compose.onNode(days).assertDoesNotExist()
        clickText("保存")
        waitForDirectory()
        LedgerStore.open(compose.activity).use { store ->
            val state = runBlocking { store.awaitState() }
            val owner = state.subscriptions.values.single { it.name == name }
            try {
                assertTrue(owner.remindDays.isEmpty())
                assertTrue(state.payments.values.single { it.subscriptionId == owner.id }.lifetime)
                compose.reviewCapture("lifetime")
            } finally {
                runBlocking {
                    store.update("清理终身提醒验收记录") { ledger ->
                        ledger.copy(subscriptions = ledger.subscriptions - owner.id,
                            payments = ledger.payments.filterValues { it.subscriptionId != owner.id })
                    }
                }
            }
        }
    }

    @Test
    fun dirtySubscriptionGuardsToolbarAndSystemBackAcrossRecreation() {
        waitForDirectory()
        compose.onNodeWithContentDescription("新建订阅").performClick()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("放弃未保存的更改？").assertDoesNotExist()
        waitForDirectory()

        compose.onNodeWithContentDescription("新建订阅").performClick()
        compose.onNodeWithText("保存").assertIsDisplayed().performClick()
        val nameError = compose.onNodeWithText("请输入订阅名称")
        compose.waitUntil(5_000) { nameError.isDisplayed() }
        enterText("订阅名称", "未保存的订阅")
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("继续编辑").assertIsDisplayed().performClick()
        compose.activityRule.scenario.recreate()
        compose.onNode(hasText("未保存的订阅") and hasSetTextAction()).assertIsDisplayed()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("放弃").assertIsDisplayed().performClick()
        waitForDirectory()
    }

    private fun waitForDirectory() {
        compose.waitUntil(35_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun quickExpiryRespectsPlanSearchCategoryAndOriginalStatus() {
        val day = BeijingCalendar.today()
        val target = Subscription(newId(), "年度视频会员", startDay = day, remindDays = emptyList())
        val distant = target.copy(id = newId(), name = "音乐会员")
        val grouped = target.copy(id = newId(), name = "听书会员", category = "音频")
        val other = target.copy(id = newId(), name = "云盘会员")
        val owners = listOf(target, distant, grouped, other).associateBy { it.id }
        val records = owners.values.map { owner ->
            Payment(newId(), owner.id, day, day, day + if (owner == distant) 45 else 7, Money("35", "CNY"),
                planName = if (owner == other) "Personal" else "Release Lite")
        }.associateBy { it.id }
        LedgerStore.open(compose.activity).use { store ->
            runBlocking { store.update("登记订阅清单检索验收数据") {
                it.copy(subscriptions = it.subscriptions + owners, payments = it.payments + records)
            } }
            try {
                val directory = compose.onNodeWithTag("subscription-directory")
                val search = hasText("搜索订阅") and hasSetTextAction()
                visibleNode("搜索订阅", search).performTextReplacement("release")
                waitFor("14 天内到期 2")
                clickDescription("筛选与排序")
                clickText("状态")
                clickText("今日有效")
                clickText("分类")
                clickText("未分类")
                clickText("名称")
                clickText("完成")
                val due = "14 天内到期 1"
                val active = DirectoryPreferences(filter = "ACTIVE", categoryId = UNCATEGORIZED, sort = "NAME")
                fun checkFilter(expected: DirectoryPreferences) {
                    compose.waitUntil(15_000) { runBlocking { store.awaitState() }.presentation.directory == expected }
                    compose.onNode(search).assert(hasText("release"))
                }
                checkFilter(active)
                compose.reviewCapture("before-quick-filter")
                clickText(due)
                checkFilter(active.copy(filter = "DUE"))
                val entry = hasText(target.name) and hasClickAction()
                directory.performScrollToNode(entry)
                compose.onNode(entry).assertIsDisplayed().assert(hasText("Release Lite", substring = true))
                    .assert(hasText(dateText(day + 7), substring = true))
                for (excluded in listOf(distant, grouped, other)) compose.onNodeWithText(excluded.name).assertDoesNotExist()
                compose.reviewCapture("filtered-list")
                directory.performScrollToNode(search)
                clickText(due)
                checkFilter(active)
                directory.performScrollToNode(hasText(distant.name))
                compose.onNodeWithText(distant.name).assertIsDisplayed()
                directory.performScrollToNode(search)
                compose.onNode(search).performTextReplacement("NoSuchPlan")
                compose.onNode(search).performImeAction()
                waitFor("14 天内到期 0")
                waitFor("没有符合条件的订阅")
                compose.reviewCapture("no-match")
                clickText("清除筛选")
                directory.performScrollToNode(hasText(other.name))
                compose.onNodeWithText(other.name).assertIsDisplayed()
            } finally {
                runBlocking { store.update("移除订阅清单检索验收数据") {
                    it.copy(subscriptions = it.subscriptions - owners.keys, payments = it.payments - records.keys)
                } }
            }
        }
    }

    @Test
    fun cancellationIsLocalAndArchivedOnlyDirectoryLinksToRecords() {
        val owner = Subscription(newId(), "影院会员", startDay = BeijingCalendar.today(), remindDays = emptyList())
        LedgerStore.open(compose.activity).use { store ->
            org.junit.Assume.assumeTrue(runBlocking { store.awaitState() }.subscriptions.isEmpty())
            runBlocking { store.update("登记归档验收会员") { it.copy(subscriptions = mapOf(owner.id to owner)) } }
            try {
                clickText(owner.name)
                clickText("资料")
                waitFor("仅更改本机记录，需另行向商户退订")
                compose.reviewCapture("cancel-hint")
                clickText("标记已取消")
                waitFor("已在本机标记取消")
                assertEquals(SubscriptionStatus.CANCELLED, runBlocking { store.awaitState() }.subscriptions.getValue(owner.id).status)
                compose.reviewCapture("cancelled")
                clickText("归档")
                waitFor("已归档订阅")
                goBack()
                waitFor("全部订阅均已归档")
                compose.onNodeWithText("清除筛选").assertDoesNotExist()
                compose.reviewCapture("archived-only")
                clickText("查看已归档")
                waitFor(owner.name)
                compose.onNodeWithText(owner.name).assert(hasText("已归档", substring = true))
                compose.reviewCapture("archived-record")
            } finally {
                runBlocking { store.update("移除归档验收会员") { it.copy(subscriptions = it.subscriptions - owner.id) } }
            }
        }
    }

    @Test
    fun unknownFreeAndPartlyPricedPeriodsHaveDistinctDailyLabels() {
        val day = BeijingCalendar.today()
        val owner = Subscription(newId(), "日期会员", startDay = day, remindDays = emptyList())
        val expiry = Payment(newId(), owner.id, null, day, day + 45, onlyExpiry = true)
        val prepaid = Payment(newId(), owner.id, day, day + 45, day + 50, Money("50", "CNY"))
        LedgerStore.open(compose.activity).use { store ->
            org.junit.Assume.assumeTrue(runBlocking { store.awaitState() }.subscriptions.isEmpty())
            runBlocking { store.update("记录到期日并保留未知费用") {
                it.copy(subscriptions = it.subscriptions + (owner.id to owner), payments = it.payments + (expiry.id to expiry))
            } }
            try {
                waitFor(owner.name)
                clickText("近期")
                clickText("查看概览")
                waitFor("日均未知")
                compose.onNodeWithText("近 1 天支出趋势").assertDoesNotExist()
                compose.onNodeWithText("实付").assert(hasText("无记录"))
                compose.onNodeWithText("摊销").assert(hasText("金额未知"))
                compose.reviewCapture("unknown")
                clickText("报表")
                clickText("实付")
                waitFor("本区间没有实付记录")
                compose.reviewCapture("no-payment")
                clickText("订阅")
                clickText(owner.name)
                waitFor("日均未知")
                waitFor("45 天")
                compose.reviewCapture("daily-unknown")
                runBlocking { store.update("登记下期预购") {
                    it.copy(payments = it.payments + (prepaid.id to prepaid))
                } }
                waitFor("已知 ¥1.00 / 天 · 1 项金额未知")
                compose.reviewCapture("daily-mixed")
                val free = expiry.copy(onlyExpiry = false, paidDay = day, amount = Money("0", "CNY"))
                runBlocking { store.update("确认免费服务并移除预购") {
                    it.copy(payments = it.payments - prepaid.id + (free.id to free))
                } }
                waitFor("¥0.00 / 天")
                compose.reviewCapture("daily-free")
            } finally {
                runBlocking { store.update("清理日均验收数据") { state ->
                    state.copy(subscriptions = state.subscriptions - owner.id,
                        payments = state.payments.filterValues { it.subscriptionId != owner.id })
                } }
            }
        }
    }

    @Test
    fun servicePeriodRepairPreviewSurvivesRecreatingActivity() {
        val today = BeijingCalendar.today()
        val id = newId()
        val name = "服务区间验收 ${id.take(8)}"
        val subscription = Subscription(id, name, startDay = today - 10)
        val first = Payment(newId(), id, today - 10, today - 10, today - 7, Money("10.00", "CNY"))
        val second = Payment(newId(), id, today - 5, today - 5, today - 2, Money("10.00", "CNY"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            runBlocking {
                store.update("登记服务区间验收订阅") {
                    it.copy(subscriptions = it.subscriptions + (id to subscription),
                        payments = it.payments + (first.id to first) + (second.id to second))
                }
            }
            try {
                waitForDirectory()
                val row = hasText(name) and hasClickAction()
                compose.onNodeWithTag("subscription-directory").performScrollToNode(row)
                compose.onNode(row).performClick()
                clickText("记录")
                clickText("核对服务区间（1）")
                clickText("调整后续服务区间")
                waitFor("调整 1 笔服务区间")
                compose.activityRule.scenario.recreate()
                waitFor("调整 1 笔服务区间")
                clickText("调整")
                compose.waitUntil(15_000) { compose.onAllNodes(hasText("核对服务区间（1）")).fetchSemanticsNodes().isEmpty() }
                assertEquals(first.endDay, runBlocking { store.state.first().payments.getValue(second.id).startDay })
            } finally {
                runBlocking {
                    store.update("移除服务区间验收订阅") {
                        it.copy(subscriptions = it.subscriptions - id, payments = it.payments - setOf(first.id, second.id))
                    }
                }
            }
        }
    }

    @Test
    fun firstPaymentAndExplicitRenewalAmountPreserveTheChosenLayout() {
        val name = "首笔验收 ${UUID.randomUUID().toString().take(8)}"
        compose.waitUntil(timeoutMillis = 35_000) {
            compose.onAllNodesWithContentDescription("新建订阅").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("新建订阅").performClick()
        enterText("订阅名称", name)
        clickText("一个月")
        enterText("本次实付（可留空）", "29.00")
        clickText("更多信息")
        clickText("付款来源")
        clickText("活动价")
        compose.onNodeWithText("保存").assertIsDisplayed().performClick()
        val directory = compose.onNodeWithTag("subscription-directory")
        compose.waitUntil(timeoutMillis = 35_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
        directory.performScrollToNode(hasText("搜索订阅"))
        compose.onNodeWithText("搜索订阅").performTextInput(name)
        val toCards = compose.onAllNodesWithContentDescription("切换为卡片").fetchSemanticsNodes().isNotEmpty()
        compose.onNodeWithContentDescription(if (toCards) "切换为卡片" else "切换为清单").performClick()
        compose.activityRule.scenario.recreate()
        val reverse = if (toCards) "切换为清单" else "切换为卡片"
        directory.performScrollToNode(hasContentDescription(reverse))
        compose.onNodeWithContentDescription(reverse).assertIsDisplayed()
        compose.onNodeWithContentDescription("筛选与排序").performClick()
        clickText("名称")
        clickText("完成")
        val subscriptionResult = hasText(name) and hasClickAction() and !hasSetTextAction()
        directory.performScrollToNode(subscriptionResult)
        visibleNode(name, subscriptionResult).performClick()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val (subscription, first) = runBlocking {
            LedgerStore.open(context).use { store ->
                val ledger = store.state.first()
                val subscription = ledger.subscriptions.values.single { it.name == name }
                val first = ledger.payments.values.single { it.subscriptionId == subscription.id }
                assertEquals("29", first.amount?.amount)
                assertEquals(PaymentSource.PROMO, first.source)
                subscription to first
            }
        }
        clickText("记录")
        clickText("筛选服务记录")
        enterText("搜索备注", "无此备注")
        waitFor("没有符合条件的服务记录")
        clickText("清除付费筛选")
        waitFor("¥29.00")
        clickText("记一笔")
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("本次实付（可留空）") and hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodes(hasText("采用 ¥29.00")).fetchSemanticsNodes().isEmpty())
        enterText("本次实付（可留空）", "29.00")
        val firstEnd = requireNotNull(first.endDay)
        val nextEnd = requireNotNull(Billing.renewalEnd(subscription, listOf(first), firstEnd))
        compose.onNode(hasText("服务开始日期") and hasText(dateText(firstEnd))).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("到期日") and hasText(dateText(nextEnd))).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("保存").assertIsDisplayed().performClick()
        clickText("概况")
        waitFor("¥58.00")
        runBlocking {
            LedgerStore.open(context).use { store ->
                val payments = store.state.first().payments.values.filter { it.subscriptionId == subscription.id }
                assertEquals(2, payments.size)
                val next = payments.single { it.id != first.id }
                assertEquals(first.amount?.amount, next.amount?.amount)
                assertEquals(PaymentSource.MANUAL, next.source)
                assertEquals(first.endDay, next.startDay)
                assertEquals(nextEnd, next.endDay)
            }
        }
    }

    @Test
    fun emptyAmountKeepsOneDateRecordWithoutCash() {
        val name = "到期日 ${UUID.randomUUID().toString().take(8)}"
        val day = BeijingCalendar.today()
        val initial = runBlocking { LedgerStore.open(compose.activity).use { store ->
            val compiled = store.awaitCompiled()
            compiled.cash.size to recentAgenda(compiled, day).overview.activeCount
        } }
        compose.waitUntil(35_000) { compose.onAllNodesWithContentDescription("新建订阅").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("新建订阅").performClick()
        enterText("订阅名称", name)
        compose.onNodeWithText("跟踪方式").assertDoesNotExist()
        compose.onNodeWithText("付款日期").assertDoesNotExist()
        clickText("到期日")
        clickText("确定")
        compose.onNodeWithText("保存").assertIsDisplayed().performClick()
        compose.waitUntil(35_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            val ledger = runBlocking { store.state.first() }
            val stored = ledger.subscriptions.values.single { it.name == name }
            try {
                val entry = ledger.payments.values.single { it.subscriptionId == stored.id }
                assertEquals(day, entry.endDay)
                assertTrue(entry.onlyExpiry)
                assertEquals(null, entry.amount)
                assertEquals(listOf(7, 3, 0), stored.remindDays)
                val compiled = runBlocking { store.awaitCompiled() }
                val current = recentAgenda(compiled, day)
                assertEquals(initial, compiled.cash.size to current.overview.activeCount)
                assertTrue(current.days.getValue(day).any { it.subscription.id == stored.id })
                clickDescription("筛选与排序")
                clickText("状态")
                clickText("已到期")
                clickText("到期日")
                clickText("完成")
                val row = hasText(name) and hasClickAction() and !hasSetTextAction()
                compose.onNodeWithTag("subscription-directory").performScrollToNode(row)
                compose.onNode(row and hasText("今天已到期", substring = true)).assertIsDisplayed()
                compose.reviewCapture("expired")
                visibleNode(name, row).performClick()
                waitFor("${dateText(day)} 到期")
                waitFor("记一笔")
                compose.onNodeWithTag("subscription-date-progress").assertDoesNotExist()
                compose.onNodeWithText("已记录实付").assertDoesNotExist()
                compose.onNodeWithText("待补金额").assertDoesNotExist()
                compose.reviewCapture("expiry-detail")
                goBack()
                clickText("近期")
                clickText("今天")
                val agenda = compose.onNodeWithTag("recent-agenda")
                agenda.performScrollToNode(hasText(name))
                compose.onNodeWithText("当日日程").assertIsDisplayed()
                compose.reviewCapture("expiry-agenda")
            } finally {
                runBlocking { store.update("移除日期订阅") { it.copy(subscriptions = it.subscriptions - stored.id,
                    payments = it.payments.filterValues { entry -> entry.subscriptionId != stored.id }) } }
            }
        }
    }

    @Test
    fun serviceNotesSurviveReopeningAndCorrectionWithoutCash() {
        val day = BeijingCalendar.today()
        val owner = Subscription(newId(), "赠送时长验收", startDay = day - 10, remindDays = emptyList())
        val first = Payment(newId(), owner.id, day - 10, day - 10, day + 3, Money("13", "CNY"), note = "原始付款")
        LedgerStore.open(compose.activity).use { store ->
            runBlocking { store.update("登记赠送时长验收会员") { state ->
                state.copy(subscriptions = state.subscriptions + (owner.id to owner), payments = state.payments + (first.id to first))
            } }
            try {
                val initial = runBlocking { store.awaitCompiled() }.cash
                val row = hasText(owner.name) and hasClickAction()
                compose.onNodeWithTag("subscription-directory").performScrollToNode(row)
                compose.onNode(row).performClick()
                clickText("记一笔")
                compose.onNodeWithText("付款日期").assertDoesNotExist()
                clickText("一个月")
                clickText("更多信息")
                enterText("备注", "BonusMonth")
                compose.reviewCapture("service-input")
                clickText("保存")
                waitFor("记一笔")
                dismissServiceSaveFeedback()
                val entry = runBlocking { store.awaitState() }.payments.values.single { it.subscriptionId == owner.id && it.id != first.id }
                assertEquals("BonusMonth", entry.note)
                assertEquals(null, entry.paidDay)
                assertEquals(initial, runBlocking { store.awaitCompiled() }.cash)
                compose.activityRule.scenario.recreate()
                clickText("记录")
                clickText(servicePeriodText(entry.startDay, entry.endDay))
                waitFor(entry.note)
                compose.reviewCapture("service-detail")
                clickText("编辑记录")
                compose.onNodeWithText("付款日期").assertDoesNotExist()
                clickText("更多信息")
                val note = hasText("备注") and hasSetTextAction()
                compose.onNode(note and hasText(entry.note)).performScrollTo().performTextReplacement("BonusMonth  赠送一个月")
                clickText("保存")
                compose.waitUntil(20_000) {
                    compose.onAllNodes(hasText("确认保存") or hasText("编辑记录")).fetchSemanticsNodes().isNotEmpty()
                }
                if (compose.onAllNodes(hasText("确认保存")).fetchSemanticsNodes().isNotEmpty()) clickText("确认保存")
                waitFor("BonusMonth  赠送一个月")
                compose.reviewCapture("service-edited")
                assertEquals("BonusMonth  赠送一个月", runBlocking { store.awaitState() }.payments.getValue(entry.id).note)
                assertEquals(initial, runBlocking { store.awaitCompiled() }.cash)
            } finally {
                runBlocking { store.update("清理赠送时长验收会员") { state ->
                    state.copy(subscriptions = state.subscriptions - owner.id,
                        payments = state.payments.filterValues { it.subscriptionId != owner.id })
                } }
            }
        }
    }

    @Test
    fun savesSubscriptionAndPaymentThenReadsHistoryAfterRecreation() {
        val name = "订阅验收 ${UUID.randomUUID().toString().take(8)}"

        compose.waitUntil(timeoutMillis = 35_000) {
            compose.onAllNodesWithContentDescription("新建订阅").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("新建订阅").performClick()
        enterText("订阅名称", name)
        clickText("一个月")
        compose.onNodeWithText("保存").assertIsDisplayed().performClick()
        compose.waitUntil(timeoutMillis = 35_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("subscription-directory").performScrollToNode(hasText(name) and hasClickAction())
        clickText(name)

        waitFor("记一笔")
        clickText("记一笔")
        clickText("更多信息")
        enterText("退款金额", "2.00")
        compose.onNodeWithText("保存").assertIsDisplayed().performClick()
        val refundError = compose.onNodeWithText("现金退款需要对应的实付金额")
        compose.waitUntil(5_000) { refundError.isDisplayed() }
        enterText("备注", "尚未保存的备注")
        goBack()
        clickText("放弃")
        clickText("记一笔")
        enterText("本次实付（可留空）", "18.00")
        clickText("更多信息")
        enterText("退款金额", "2.00")
        compose.onNodeWithText("保存").assertIsDisplayed().performClick()
        clickText("记录")
        waitFor("¥18.00")
        dismissServiceSaveFeedback()

        compose.activityRule.scenario.recreate()
        visibleNode("¥18.00", hasText("¥18.00") and hasClickAction()).performScrollTo().performClick()
        waitFor("¥2.00")
        clickText("修改历史")
        waitFor("登记服务 · $name")
        goBack()
        waitFor("¥18.00")
        goBack()

        clickDescription("编辑")
        val renamed = "改名 $name"
        compose.onNodeWithText("订阅名称").performTextReplacement(renamed)
        val window = compose.activity.window
        compose.runOnUiThread {
            WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
        }
        compose.waitUntil(10_000) {
            compose.runOnUiThread {
                ViewCompat.getRootWindowInsets(window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == false
            }
        }
        compose.onNode(hasText("保存") and hasClickAction()).assertIsDisplayed().assertIsEnabled().performClick()
        clickText("概况")
        waitFor("已记录实付")
        visibleNode(renamed, hasText(renamed) and !hasSetTextAction()).assertIsDisplayed()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        runBlocking {
            LedgerStore.open(context).use { store ->
                val snapshot = store.snapshot.first()
                assertEquals(1, snapshot.state.subscriptions.values.count { it.name == renamed })
                assertTrue(snapshot.history.any { it.description == "编辑订阅 $renamed" })
            }
        }
        clickDescription("修改历史")
        clickText("新建订阅 $name")
        clickText("恢复此版本")
        waitFor("恢复")
        compose.activityRule.scenario.recreate()
        clickText("恢复")
        waitFor("恢复历史版本")
        goBack()
        waitFor(name)
        clickText("记录")
        waitFor("¥18.00")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("已保存恢复版本")).fetchSemanticsNodes().isEmpty() }
        clickText("资料")
        clickText("归档")
        waitFor("已归档订阅")
        clickText("撤销")
        waitFor("已撤销")
        runBlocking {
            LedgerStore.open(context).use { store ->
                val restored = store.state.first().subscriptions.values.single { it.name == name }
                assertEquals(SubscriptionStatus.ACTIVE, restored.status)
            }
        }
    }

    @Test
    fun earlyRenewalPreviewsAllDailyAmountsWithoutChangingHistory() {
        val day = BeijingCalendar.today()
        val owner = Subscription(newId(), "年卡续费", startDay = day - 243, remindDays = emptyList())
        val first = Payment(newId(), owner.id, day - 243, day - 243, day + 122, Money("300", "CNY"))
        LedgerStore.open(compose.activity).use { store ->
            runBlocking { store.update("登记原年度会员") {
                it.copy(subscriptions = it.subscriptions + (owner.id to owner), payments = it.payments + (first.id to first))
            } }
            fun priorCost() = runBlocking {
                icu.gxb.subtrace.data.eventlog.LedgerQueries(store.awaitCompiled()).report(day - 243, day).amortized
            }
            try {
                val before = runBlocking { store.snapshot.first() }
                val history = priorCost()
                clickText(owner.name)
                clickText("记一笔")
                clickText("一年")
                waitFor("合并剩余日均")
                compose.onNodeWithText("下期日均").assert(hasText("日均未知"))
                compose.onNodeWithText("合并剩余日均").assert(hasText("1 项金额未知", substring = true))
                compose.reviewCapture("renewal-unknown")
                enterText("本次实付（可留空）", "150")
                val combined = hasText("合并剩余日均") and hasText("¥0.51 / 天")
                visibleNode("合并剩余日均", combined).performScrollTo()
                compose.onNodeWithText("本期日均").assert(hasText("¥0.82 / 天"))
                compose.onNodeWithText("下期日均").assert(hasText("¥0.41 / 天"))
                assertEquals(before, runBlocking { store.snapshot.first() })
                compose.reviewCapture("renewal-cost")
                clickText("保存")
                waitFor("记一笔")
                assertEquals(history, priorCost())
                waitFor("已购权益剩余日均")
                compose.onNodeWithText("已购权益剩余日均").assert(hasText("¥0.51 / 天"))
                compose.reviewCapture("renewal-saved")
            } finally {
                runBlocking { store.update("清理年度续费验收记录") { state ->
                    state.copy(subscriptions = state.subscriptions - owner.id,
                        payments = state.payments.filterValues { it.subscriptionId != owner.id })
                } }
            }
        }
    }

    @Test
    fun showsCombinedDailyCostOfCurrentAndPrepaidEntitlements() {
        val today = BeijingCalendar.today()
        val subscription = Subscription(newId(), "剩余费用 ${UUID.randomUUID().toString().take(8)}", startDay = today, mode = TrackingMode.MANUAL)
        val first = Payment(newId(), subscription.id, today, today, today + 10, Money("100", "CNY"))
        val prepaid = Payment(newId(), subscription.id, today, today + 10, today + 20, Money("50", "CNY"))
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val expected = runBlocking {
            LedgerStore.open(target).use { store ->
                store.update("登记当前及预购权益") { state ->
                    state.copy(subscriptions = state.subscriptions + (subscription.id to subscription),
                        payments = state.payments + mapOf(first.id to first, prepaid.id to prepaid))
                }
                val state = store.state.first()
                displayAmount(state.fx.display("7.5".toBigDecimal()), state.fx.baseCurrency) + " / 天"
            }
        }
        waitForDirectory()
        compose.onNodeWithTag("subscription-directory").performScrollToNode(hasText(subscription.name) and hasClickAction())
        clickText(subscription.name)
        compose.waitUntil(20_000) { compose.onAllNodes(hasText("已购权益剩余日均")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("已购权益剩余日均").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(expected).assertIsDisplayed()
    }

    @Test
    fun upgradeFromDetailsSplitsCashAndServiceCostAndKeepsTheDraftOnRotation() {
        val day = BeijingCalendar.today()
        val id = newId()
        val name = "升级验收 ${id.take(8)}"
        val subscription = Subscription(id, name, startDay = day - 100, mode = TrackingMode.MANUAL)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            val state = runBlocking { store.state.first() }
            val source = Payment(newId(), id, day - 100, day - 100, day + 100, state.money("100", state.fx.baseCurrency, null), planName = "Lite")
            runBlocking {
                store.update("登记 Lite 权益") { it.copy(subscriptions = it.subscriptions + (id to subscription), payments = it.payments + (source.id to source)) }
            }
            try {
                waitForDirectory()
                val row = hasText(name) and hasClickAction()
                compose.onNodeWithTag("subscription-directory").performScrollToNode(row)
                compose.onNode(row).performClick()
                clickText("记一笔")
                clickText("折算升级")
                enterText("新套餐名称", "Standard")
                clickText("一年")
                enterText("本次实付（可留空）", "150")
                clickText("折算补偿方式")
                clickText("金额抵扣")
                enterText("商户抵扣金额", "50")
                compose.activityRule.scenario.recreate()
                waitFor("新套餐成本")
                clickText("保存")
                waitFor("记一笔")
                val saved = runBlocking { store.snapshot.first() }
                val entries = saved.state.payments.values.filter { it.subscriptionId == id }
                val upgrade = entries.single { it.upgrade != null }
                assertEquals(2, entries.size)
                assertEquals("Standard", upgrade.planName)
                assertEquals(source.id, upgrade.upgrade?.sourcePaymentId)
                assertEquals("50", upgrade.upgrade?.merchantCredit?.amount)
                assertEquals("150", upgrade.amount?.amount)
                assertEquals(day, Billing.effectiveEnd(subscription, source, entries))
                assertEquals(0, requireNotNull(Billing.upgradeBreakdown(subscription, entries, upgrade.id)?.cost).compareTo(200.toBigDecimal()))
                assertEquals(1, saved.history.count { it.description == "折算升级 · $name" })
                clickText("撤销")
                waitFor("已撤销")
                assertEquals(listOf(source), runBlocking { store.state.first() }.payments.values.filter { it.subscriptionId == id })
            } finally {
                runBlocking { store.update("清理升级验收订阅") { it.copy(subscriptions = it.subscriptions - id,
                    payments = it.payments.filterValues { entry -> entry.subscriptionId != id }) } }
            }
        }
    }

    @Test
    fun specifiesTwoSourceTransfersAndRetainsThePreparedReview() {
        val day = BeijingCalendar.today()
        val id = newId()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            val state = runBlocking { store.awaitState() }
            val currency = state.fx.baseCurrency
            val subscription = Subscription(id, "双权益验收 ${id.takeLast(8)}", startDay = day - 10)
            val first = Payment(newId(), id, day - 10, day - 10, day + 10, state.money("100", currency, null), planName = "当前权益")
            val next = Payment(newId(), id, day - 1, day + 10, day + 30, state.money("100", currency, null), planName = "预购权益")
            runBlocking { store.update("登记双权益验收订阅") { it.copy(subscriptions = it.subscriptions + (id to subscription), payments = it.payments + listOf(first, next).associateBy(Payment::id)) } }
            try {
                waitForDirectory()
                val row = hasText(subscription.name) and hasClickAction()
                compose.onNodeWithTag("subscription-directory").performScrollToNode(row)
                compose.onNode(row).performClick()
                clickText("记一笔")
                clickText("折算升级")
                clickText("折算哪一笔权益")
                clickText("当前权益 · ${dateText(first.startDay)} 至 ${dateText(first.endDay!!)}")
                clickText("预购权益 · ${dateText(next.startDay)} 至 ${dateText(next.endDay!!)}")
                enterText("新套餐名称", "新套餐")
                clickText("一个月")
                enterText("本次实付（可留空）", "200")
                clickText("折算补偿方式")
                clickText("金额抵扣")
                enterText("商户抵扣金额", "130")
                clickText("旧权益转入分配")
                clickText("分别指定转入金额")
                enterText("当前权益 · ${dateText(first.startDay)} 转入金额（$currency）", "30")
                enterText("预购权益 · ${dateText(next.startDay)} 转入金额（$currency）", "100")
                clickText("保存")
                waitFor("核对服务变更")
                compose.activityRule.scenario.recreate()
                clickText("确认保存")
                compose.waitUntil(15_000) { runBlocking { store.awaitCompiled() }.upgrades.any { it.sources.any { part -> part.entitlement.value == first.id } } }
                val result = runBlocking { store.awaitCompiled() }.upgrades.single { it.sources.any { part -> part.entitlement == LedgerId(first.id) } }
                assertEquals(0, result.sources.single { it.entitlement.value == first.id }.transferred.known.compareTo(first.amount!!.base.toBigDecimal() * "0.3".toBigDecimal()))
                assertEquals(0, result.sources.single { it.entitlement.value == next.id }.loss.known.signum())
            } finally {
                runBlocking { store.update("清理双权益验收订阅") { it.copy(subscriptions = it.subscriptions - id, payments = it.payments.filterValues { record -> record.subscriptionId != id }) } }
            }
        }
    }

    @Test
    fun durationUpgradeSavesTheConfirmedDaysAndSeparatePeriodCosts() {
        val day = BeijingCalendar.today()
        val id = newId()
        val subscription = Subscription(id, "时长折算 ${id.take(8)}", startDay = day, mode = TrackingMode.MANUAL)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            val state = runBlocking { store.state.first() }
            val source = Payment(newId(), id, day, day, day + 60, state.money("100", state.fx.baseCurrency, null), planName = "Lite")
            runBlocking {
                store.update("登记原套餐") { it.copy(subscriptions = it.subscriptions + (id to subscription), payments = it.payments + (source.id to source)) }
            }
            try {
                waitForDirectory()
                val row = hasText(subscription.name) and hasClickAction()
                compose.onNodeWithTag("subscription-directory").performScrollToNode(row)
                compose.onNode(row).performClick()
                clickText("记一笔")
                clickText("折算升级")
                enterText("新套餐名称", "Standard")
                clickText("一年")
                enterText("本次实付（可留空）", "300")
                clickText("折算补偿方式")
                clickText("折算时长")
                enterText("折算天数", "60")
                enterText("新套餐标准周期价（可留空）", "300")
                waitFor("新套餐成本")
                clickText("保存")
                waitFor("记一笔")
                val entries = runBlocking { store.state.first() }.payments.values.filter { it.subscriptionId == id }
                val upgraded = entries.single { it.upgrade != null }
                val compensation = requireNotNull(upgraded.upgrade)
                assertEquals(UpgradeCompensationMethod.DAYS, compensation.compensationMethod)
                assertEquals(60, compensation.compensatedDays)
                assertEquals("300", compensation.referencePrice?.amount)
                val nominalEnd = java.time.LocalDate.ofEpochDay(day).plusYears(1).toEpochDay()
                assertEquals(nominalEnd + 60, upgraded.endDay)
                val result = requireNotNull(Billing.upgradeBreakdown(subscription, entries, upgraded.id))
                val expectedTransfer = "18000".toBigDecimal().divide((nominalEnd - day).toBigDecimal(), 2, java.math.RoundingMode.HALF_UP)
                assertEquals(0, expectedTransfer.compareTo(requireNotNull(result.transfer).setScale(2, java.math.RoundingMode.HALF_UP)))
                clickText("撤销")
                waitFor("已撤销")
                assertEquals(listOf(source), runBlocking { store.state.first() }.payments.values.filter { it.subscriptionId == id })
            } finally {
                runBlocking { store.update("清理时长折算验收订阅") { it.copy(subscriptions = it.subscriptions - id,
                    payments = it.payments.filterValues { entry -> entry.subscriptionId != id }) } }
            }
        }
    }

    @Test
    fun deletingSubscriptionPreviewsBothPlansAfterRotationAndUndoRestoresBoth() {
        val day = BeijingCalendar.today()
        val sub = Subscription(newId(), "删除预览 ${newId().take(8)}", startDay = day - 100)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            val source = Payment(newId(), sub.id, day - 100, day - 100, day + 100, Money("100", "CNY"), planName = "Lite")
            val upgrade = Payment(newId(), sub.id, day, day, day + 365, Money("150", "CNY"), planName = "Standard",
                upgrade = PlanUpgrade(source.id, "Lite", Money("50", "CNY")))
            fun records() = runBlocking { store.state.first().payments.filterValues { it.subscriptionId == sub.id } }
            val initial = listOf(source, upgrade).associateBy(Payment::id)
            runBlocking {
                store.update("登记折算升级") { it.copy(subscriptions = it.subscriptions + (sub.id to sub), payments = it.payments + initial) }
            }
            try {
                waitForDirectory()
                val row = hasText(sub.name) and hasClickAction()
                compose.onNodeWithTag("subscription-directory").performScrollToNode(row)
                compose.onNode(row).performClick()
                clickText("资料")
                clickText("删除")
                val plans = hasText("Lite", substring = true) and hasText("Standard", substring = true)
                visibleNode("两期套餐", plans).assertIsDisplayed()
                compose.activityRule.scenario.recreate()
                visibleNode("两期套餐", plans).assertIsDisplayed()
                compose.onNode(hasText("删除") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
                clickText("撤销")
                waitFor("已撤销")
                assertEquals(initial, records())
            } finally {
                runBlocking { store.update("清理删除预览验收记录") {
                    it.copy(subscriptions = it.subscriptions - sub.id, payments = it.payments - initial.keys)
                } }
            }
        }
    }

    @Test
    fun restartsLapsedServiceAtPaymentDateAndRecordsMerchantCharge() {
        val today = BeijingCalendar.today()
        val id = newId()
        val member = Subscription(id, "断档续费 ${id.take(8)}", startDay = today - 50,
            standardPrice = Money("68", "CNY"))
        val first = Payment(newId(), id, today - 50, today - 50, today - 20, member.standardPrice)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            runBlocking {
                store.update("登记上期服务") {
                    it.copy(subscriptions = it.subscriptions + (id to member), payments = it.payments + (first.id to first))
                }
            }
            try {
                waitForDirectory()
                val row = hasText(member.name) and hasClickAction()
                compose.onNodeWithTag("subscription-directory").performScrollToNode(row)
                compose.onNode(row).performClick()
                clickText("记一笔")
                compose.onNode(hasText("服务开始日期") and hasText(dateText(today))).performScrollTo().assertIsDisplayed()
                clickText("采用 ¥68.00")
                clickText("更多信息")
                clickText("付款来源")
                clickText("商户扣款")
                compose.onNodeWithText("保存").assertIsDisplayed().performClick()
                compose.waitUntil(15_000) {
                    runBlocking { store.state.first().payments.values.count { it.subscriptionId == id } == 2 }
                }
                val payment = runBlocking { store.state.first().payments.values.single { it.subscriptionId == id && it.id != first.id } }
                assertEquals(PaymentSource.AUTO, payment.source)
                assertEquals(today, payment.startDay)
                assertEquals(Billing.suggestedEnd(member, today), payment.endDay)
            } finally {
                runBlocking {
                    store.update("移除断档续费验收记录") {
                        it.copy(subscriptions = it.subscriptions - id, payments = it.payments.filterValues { row -> row.subscriptionId != id })
                    }
                }
            }
        }
    }

    @Test
    fun editPaymentRejectsExcessPrincipalAndRequiresConfirmationForCurrencyDifference() {
        val today = BeijingCalendar.today()
        val sub = Subscription(newId(), "退款核对 ${newId().take(8)}", startDay = today)
        val paymentId = newId()
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        fun replace(label: String, value: String) {
            visibleNode(label, hasText(label) and hasSetTextAction()).performTextReplacement(value)
        }
        fun openRefundEditor() {
            clickText("编辑记录")
            waitFor("本次实付（可留空）")
            if (compose.onAllNodes(hasText("退款金额") and hasSetTextAction()).fetchSemanticsNodes().isEmpty()) clickText("更多信息")
        }
        LedgerStore.open(target).use { store ->
            runBlocking {
                store.update("登记退款验收付款") { state ->
                    val paid = Payment(paymentId, sub.id, today, today, today + 30, state.money("68", "CNY", "68"))
                    state.copy(subscriptions = state.subscriptions + (sub.id to sub), payments = state.payments + (paid.id to paid))
                }
            }
            try {
                val original = runBlocking { store.state.first() }
                val main = original.fx.baseCurrency
                val foreign = if (main == "USD") "EUR" else "USD"
                waitForDirectory()
                val row = hasText(sub.name) and hasClickAction()
                compose.onNodeWithTag("subscription-directory").performScrollToNode(row)
                compose.onNode(row).performClick()
                clickText("记录")
                clickText(paymentAmountText(original.payments.getValue(paymentId)))
                openRefundEditor()
                replace("退款金额", "500")
                if (main != "CNY") replace("退款折算金额（$main）", "500")
                clickText("保存")
                waitFor("退款金额不能超过这笔付款的原币实付金额")
                assertEquals(null, runBlocking { store.state.first() }.payments.getValue(paymentId).refund)
                replace("退款金额", "5")
                if (main != "CNY") replace("退款折算金额（$main）", "5")
                clickText("保存")
                visibleNode("编辑记录", hasText("编辑记录") and hasClickAction()).assertIsDisplayed()
                assertEquals("5", runBlocking { store.state.first() }.payments.getValue(paymentId).refund?.amount)
                dismissServiceSaveFeedback()
                openRefundEditor()
                replace("退款金额", "10")
                replace("退款币种", foreign)
                visibleNode(foreign, hasText(foreign) and hasClickAction() and !hasSetTextAction()).performClick()
                replace("退款折算金额（$main）", "72")
                clickText("保存")
                waitFor("请核对跨币种退款的折算差额")
                assertEquals("5", runBlocking { store.state.first() }.payments.getValue(paymentId).refund?.amount)
                compose.onNode(hasText("备注") and hasSetTextAction()).performScrollTo()
                compose.onNode(hasText("确认退款折算后多出 ${displayAmount(4.toBigDecimal(), main)}") and hasClickAction())
                    .performScrollTo().performClick().assertIsSelected()
                clickText("保存")
                visibleNode("编辑记录", hasText("编辑记录") and hasClickAction()).assertIsDisplayed()
                val committed = runBlocking { store.state.first() }.payments.getValue(paymentId)
                assertEquals(foreign, committed.refund?.currency)
                assertEquals("10", committed.refund?.amount)
                assertEquals("72", committed.refund?.entryBase)
                assertEquals(Billing.refundExcess(committed.amount, committed.refund), committed.confirmedRefundExcess)
            } finally {
                runBlocking {
                    store.update("移除退款验收记录") { it.copy(subscriptions = it.subscriptions - sub.id, payments = it.payments - paymentId) }
                }
            }
        }
    }

    private fun enterText(label: String, value: String) {
        compose.onNodeWithText(label).performScrollTo().performTextInput(value)
    }

    private fun dismissServiceSaveFeedback() {
        val savedMessage = hasText("已保存服务记录")
        if (compose.onAllNodes(savedMessage).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss) and (savedMessage or hasAnyDescendant(savedMessage)))
                .performSemanticsAction(SemanticsActions.Dismiss)
        }
    }

    private fun clickText(text: String) {
        visibleNode(text, hasText(text) and hasClickAction()).performClick()
    }

    private fun clickDescription(description: String) {
        visibleNode(description, hasContentDescription(description) and hasClickAction()).performClick()
    }

    private fun goBack() = compose.onNodeWithContentDescription("返回").performClick()

    private fun waitFor(text: String) {
        visibleNode(text, hasText(text)).assertIsDisplayed()
    }

    private fun visibleNode(text: String, matcher: SemanticsMatcher): SemanticsNodeInteraction {
        var match: SemanticsNodeInteraction? = null
        try {
            compose.waitUntil(timeoutMillis = 35_000) {
                val nodes = compose.onAllNodes(matcher)
                val available = nodes.fetchSemanticsNodes().indices.map { nodes[it] }
                match = available.firstOrNull { it.isDisplayed() }
                if (match == null) {
                    val scrollable = compose.onAllNodes(matcher and hasAnyAncestor(hasScrollAction()))
                    if (scrollable.fetchSemanticsNodes().isNotEmpty()) {
                        val node = scrollable[0].performScrollTo()
                        if (node.isDisplayed()) match = node
                    }
                }
                match != null
            }
        } catch (error: ComposeTimeoutException) {
            val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true)
            val tree = roots.fetchSemanticsNodes().indices.joinToString("\n") { roots[it].printToString() }
            throw AssertionError("等待「$text」超时\n$tree", error)
        }
        return requireNotNull(match)
    }
}
