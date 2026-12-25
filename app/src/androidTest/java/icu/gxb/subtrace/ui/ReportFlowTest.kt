package icu.gxb.subtrace.ui

import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Billing
import icu.gxb.subtrace.domain.Bundle
import icu.gxb.subtrace.domain.BundlePart
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.ReportPreferences
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.data.eventlog.compiledOverview
import icu.gxb.subtrace.data.eventlog.ScreenLedgerProjection
import icu.gxb.subtrace.domain.currencyFractionDigits
import icu.gxb.subtrace.platform.newId
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.util.regex.Pattern
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.apache.commons.csv.CSVFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.After
import org.junit.Rule
import org.junit.Test

class ReportFlowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var previousReports = ReportPreferences()

    @Before fun resetReportPreferences() = runBlocking {
        LedgerStore.open(InstrumentationRegistry.getInstrumentation().targetContext).use { store ->
            previousReports = store.awaitState().presentation.reports
            store.update("初始化报表验收偏好") { it.copy(presentation = it.presentation.copy(reports = ReportPreferences())) }
        }
    }

    @After fun restoreReportPreferences() = runBlocking {
        LedgerStore.open(InstrumentationRegistry.getInstrumentation().targetContext).use { store ->
            store.update("恢复报表验收偏好") { it.copy(presentation = it.presentation.copy(reports = previousReports)) }
        }
    }

    @Test
    fun opensDatedRefundsFromAReportContainingTheirOriginalPurchases() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val today = BeijingCalendar.today()
        val token = newId().take(8)
        val license = Subscription(newId(), "终身权益 $token", startDay = today)
        val first = Subscription(newId(), "终身分摊甲 $token", startDay = today)
        val second = Subscription(newId(), "终身分摊乙 $token", startDay = today)
        val bundle = Bundle(newId(), "终身联合会员 $token", Money("60", "CNY"), today, today, null)
        val charge = Payment(newId(), license.id, today, today, null, Money("19", "CNY"), Money("4", "CNY"),
            lifetime = true, refundDay = today)
        LedgerStore.open(context).use { store ->
            runBlocking {
                store.update("登记当天购买与退款") { state ->
                    val withCharge = state.copy(subscriptions = state.subscriptions + (license.id to license),
                        payments = state.payments + (charge.id to charge))
                    val split = Billing.saveBundle(withCharge, bundle, listOf(first, second).map {
                        BundlePart(it, today, null, fixed = Money("30", "CNY"), lifetime = true)
                    })
                    val members = split.payments.values.filter { it.bundleId == bundle.id }
                    val refunds = members.zip(listOf("5", "7")).associate { (member, amount) ->
                        member.id to member.copy(refund = Money(amount, "CNY"), refundDay = today)
                    }
                    split.copy(payments = split.payments + refunds)
                }
            }
            try {
                val fx = runBlocking { store.state.first().fx }
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.waitUntil(20_000) { compose.onAllNodesWithTag("recent-agenda").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("报表").performClick()
                    val report = compose.onNode(hasScrollAction())
                    report.performScrollToNode(hasText("本区间没有摊销记录"))
                    compose.onNodeWithText("本区间没有摊销记录").assertIsDisplayed()
                    compose.reviewCapture("lifetime-cost")
                    selectReportView("实付")
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("已记录实付").fetchSemanticsNodes().isNotEmpty() }
                    val paid = hasText("已记录实付") and hasText(displayAmount(fx.display(63.toBigDecimal()), fx.baseCurrency))
                    report.performScrollToNode(paid)
                    compose.onNode(paid).assertIsDisplayed()
                    compose.reviewCapture("lifetime-paid")
                    fun cashRow(name: String, amount: Int) = hasText(name) and
                        hasText(displayAmount(fx.display(amount.toBigDecimal()), fx.baseCurrency)) and hasClickAction()
                    val rows = listOf(cashRow(license.name, 19), cashRow(license.name, -4), cashRow(bundle.name, 60),
                        cashRow(bundle.name, -5), cashRow(bundle.name, -7))
                    for (row in rows) {
                        compose.onNode(hasScrollAction()).performScrollToNode(row)
                        compose.onNode(row).assertIsDisplayed()
                    }
                    compose.onNode(rows.last()).performClick()
                    compose.onNodeWithText("联合会员详情").assertIsDisplayed()
                }
            } finally {
                runBlocking { store.update("移除当天购买与退款验收记录") { state ->
                    val ids = setOf(license.id, first.id, second.id)
                    state.copy(subscriptions = state.subscriptions - ids,
                        payments = state.payments.filterValues { it.subscriptionId !in ids }, bundles = state.bundles - bundle.id)
                } }
            }
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun switchesCalendarRangesAndRestoresTrendSelection() = withReportData { activity, today, subscription ->
        val date = LocalDate.ofEpochDay(today)
        val trendLabel = "摊销成本和实付净额趋势"
        verifyOverviewTrend(today, trendLabel)
        compose.onNodeWithText("报表").performClick()
        compose.onNodeWithText("${date.year} 年 ${date.monthValue} 月").assertIsDisplayed()
        compose.onNodeWithContentDescription("上一月").performClick()
        val previous = date.minusMonths(1)
        compose.onNodeWithText("${previous.year} 年 ${previous.monthValue} 月").assertIsDisplayed()
        compose.onNodeWithText("回到本月").performClick()
        compose.onNodeWithText("${date.year} 年 ${date.monthValue} 月").assertIsDisplayed()
        compose.onNodeWithContentDescription("下一月").assertIsDisplayed()
        compose.onNodeWithText("按年").performClick()
        compose.onNodeWithText("${date.year} 年").assertIsDisplayed()
        compose.onNodeWithContentDescription("上一年").performClick()
        compose.onNodeWithText("回到今年").performClick()
        compose.onNodeWithText("${date.year} 年").assertIsDisplayed()
        if (date.dayOfYear < date.lengthOfYear()) {
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("完整期间"))
            compose.onNodeWithText("完整期间").performClick()
        }
        val annualCostLabel = if (date.dayOfYear < date.lengthOfYear()) "完整期间已记录摊销" else "已记录摊销"
        selectReportView("趋势")
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasContentDescription(trendLabel)).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText(annualCostLabel).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag("trend-paid"))
        val trend = compose.onNodeWithContentDescription(trendLabel)
        assertEquals((date.monthValue - 1).toFloat(), trend.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
        compose.onNodeWithTag("trend-paid").performTouchInput { swipeRight(startX = width * 0.1f, endX = width * 0.96f) }
        assertEquals(11f, trend.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
        val chosenIndex = if (date.monthValue == 2) 2f else 1f
        trend.performSemanticsAction(SemanticsActions.SetProgress) { it(chosenIndex - 1f) }
        trend.performSemanticsAction(SemanticsActions.RequestFocus)
        trend.performKeyInput { pressKey(Key.DirectionRight) }
        assertEquals(chosenIndex, trend.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
        activity.recreate()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(annualCostLabel).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodes(hasContentDescription(trendLabel)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription(trendLabel))
        assertEquals(chosenIndex, trend.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("自定义"))
        compose.onNodeWithText("自定义").performClick()
        compose.onNodeWithText("结束日期（含当天）").assertIsDisplayed()
        selectReportView("摊销")
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText(annualCostLabel).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(subscription.category))
        compose.onAllNodesWithText(subscription.category).onFirst().assertIsDisplayed()
    }

    @Test
    fun amortizedRowExposesNameAmountAndActionTogether() = withReportData { _, _, subscription ->
        compose.onNodeWithText("报表").performClick()
        val result = hasText(subscription.name) and hasText("¥77.00") and
            hasText("${subscription.category} · 日均", substring = true) and hasClickAction()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("已记录摊销").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasScrollAction()).performScrollToNode(result)
        compose.onNode(result).assertIsDisplayed().performClick()
        compose.onNodeWithText("记一笔").assertIsDisplayed()
    }

    @Test
    fun opensPaymentActiveBundleAndDeletedBundleHistoryFromCashRows() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val today = BeijingCalendar.today()
        val independent = Subscription(newId(), "独立付费 ${newId().take(8)}", startDay = today)
        val member = Subscription(newId(), "联合子订阅 ${newId().take(8)}", startDay = today)
        val removedMember = Subscription(newId(), "已删除联合子订阅 ${newId().take(8)}", startDay = today)
        val cost = Money("19.00", "CNY")
        val payment = Payment(newId(), independent.id, today, today, today + 7, cost)
        val active = Bundle(newId(), "有效联合会员 ${newId().take(8)}", cost, today, today, today + 7)
        val removed = active.copy(id = newId(), name = "已删除联合会员 ${newId().take(8)}")
        val part = BundlePart(member, today, today + 7, cost)
        LedgerStore.open(context).use { store ->
            runBlocking {
                store.update("登记付费与联合会员验收记录") { state ->
                    val withPayment = state.copy(subscriptions = state.subscriptions + (independent.id to independent),
                        payments = state.payments + (payment.id to payment))
                    Billing.saveBundle(Billing.saveBundle(withPayment, active, listOf(part)), removed, listOf(part.copy(subscription = removedMember)))
                }
                store.update("删除联合会员 ${removed.name}") { Billing.removeBundle(it, removed.id) }
            }
            try {
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.waitUntil(20_000) { compose.onAllNodesWithTag("recent-agenda").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("报表").performClick()
                    selectReportView("实付")
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("已记录摊销").fetchSemanticsNodes().isNotEmpty() }
                    fun openCashRow(name: String) {
                        val list = compose.onNode(hasScrollAction())
                        list.performScrollToNode(hasText("现金流水"))
                        val row = hasText(name) and hasText(dateText(today)) and hasClickAction()
                        list.performScrollToNode(row)
                        compose.onNode(row).performClick()
                    }
                    openCashRow(independent.name)
                    compose.onNodeWithText("付费详情").assertIsDisplayed()
                    if (context.resources.configuration.screenWidthDp >= 600) {
                        compose.onNode(hasText("近期") and hasClickAction()).performClick()
                        compose.waitUntil(15_000) { compose.onAllNodesWithText("查看本月报表").fetchSemanticsNodes().isNotEmpty() }
                        compose.onNodeWithText("查看本月报表").performScrollTo().performClick()
                        val first = LocalDate.ofEpochDay(today).withDayOfMonth(1).toEpochDay()
                        val period = "${dateText(first)} 至 ${dateText(today)}"
                        compose.waitUntil(15_000) { compose.onAllNodesWithText(period).fetchSemanticsNodes().isNotEmpty() }
                        compose.onNodeWithText(period).assertIsDisplayed()
                        compose.reviewCapture("month-from-detail")
                        compose.onNodeWithContentDescription("返回").performClick()
                        compose.waitUntil(15_000) { compose.onAllNodesWithText("查看本月报表").fetchSemanticsNodes().isNotEmpty() }
                        compose.onNode(hasText("报表") and hasClickAction()).performClick()
                        compose.onNodeWithText("付费详情").assertIsDisplayed()
                        compose.reviewCapture("restored-detail")
                    }
                    compose.onNodeWithContentDescription("返回").performClick()
                    openCashRow(active.name)
                    compose.onNodeWithText("联合会员详情").assertIsDisplayed()
                    compose.onNodeWithContentDescription("返回").performClick()
                    openCashRow(removed.name)
                    compose.onNodeWithText("修改历史").assertIsDisplayed()
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithText("删除联合会员 ${removed.name}").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithText("删除联合会员 ${removed.name}").assertIsDisplayed()
                }
            } finally {
                runBlocking {
                    store.update("移除实付流水验收记录") {
                        val ids = setOf(independent.id, member.id, removedMember.id)
                        it.copy(subscriptions = it.subscriptions - ids,
                            payments = it.payments.filterValues { row -> row.subscriptionId !in ids },
                            bundles = it.bundles - active.id, bundleReceipts = it.bundleReceipts - removed.id)
                    }
                }
            }
        }
    }

    @Test
    fun exportsStoredReportData() = withReportData { _, today, subscription ->
        val purchase = Bundle(newId(), "联合购买 ${subscription.id.take(8)}", Money("300", "CNY"), today, today, today + 30)
        val finite = Subscription(newId(), "月度成员", startDay = today)
        val lifetime = Subscription(newId(), "终身成员 ${subscription.id.take(8)}", startDay = today)
        val ids = setOf(finite.id, lifetime.id)
        LedgerStore.open(InstrumentationRegistry.getInstrumentation().targetContext).use { store ->
            runBlocking {
                store.update("登记终身成员与月度成员的联合购买") {
                    Billing.saveBundle(it, purchase, listOf(
                        BundlePart(finite, today, today + 30, fixed = Money("120", "CNY")),
                        BundlePart(lifetime, today, null, fixed = Money("180", "CNY"), lifetime = true),
                    ))
                }
            }
            try {
                verifyReportExports(subscription, purchase, lifetime)
            } finally {
                runBlocking {
                    store.update("清理导出验收的联合购买") {
                        it.copy(subscriptions = it.subscriptions - ids, bundles = it.bundles - purchase.id,
                            payments = it.payments.filterValues { row -> row.subscriptionId !in ids })
                    }
                }
            }
        }
    }

    private fun verifyReportExports(subscription: Subscription, purchase: Bundle, lifetime: Subscription) {
        compose.onNodeWithText("报表").performClick()
        compose.onNodeWithText("自定义").performClick()
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText("已记录摊销").fetchSemanticsNodes().isNotEmpty()
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        selectReportView("实付")
        for ((kind, file) in listOf("现金流水" to "cash", "费用明细" to "cost")) {
            val export = "导出${kind} CSV"
            compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription(export))
            compose.reviewCapture("export-$file")
            compose.onNodeWithContentDescription(export).assertIsEnabled().assertIsDisplayed().performClick()
            val fileName = requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), 20_000)) {
                val hierarchy = ByteArrayOutputStream().also(device::dumpWindowHierarchy)
                "${kind}导出的系统文件选择器缺少文件名输入框：${hierarchy.toString("UTF-8")}"
            }
            val pickerPackage = requireNotNull(fileName.applicationPackage)
            device.openLocalDownloadFolder(pickerPackage)
            val outputName = "SubTrace-report-test-$file-${subscription.id.take(8)}.csv"
            requireNotNull(device.findObject(By.clazz("android.widget.EditText"))).setText(outputName)
            val save = By.text(Pattern.compile("(?iu)^(save|保存)$")).enabled(true).clickable(true)
            requireNotNull(device.wait(Until.findObject(save), 10_000)) { "系统文件选择器没有显示保存按钮" }.click()
            check(device.wait(Until.hasObject(By.pkg(instrumentation.targetContext.packageName)), 20_000)) { "系统文件选择器尚未返回报表" }
            val output = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), outputName)
            val path = output.absolutePath
            compose.waitUntil(timeoutMillis = 15_000) {
                device.executeShellCommand("stat -c %s $path").trim().toLongOrNull()?.let { it > 0 } == true
            }
            val descriptor = instrumentation.uiAutomation.executeShellCommand("cat $path")
            val csv = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader(Charsets.UTF_8)
                .use { it.readText().removePrefix("\uFEFF") }
            val format = CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).build()
            format.parse(csv.reader()).use { parser ->
                val records = parser.records
                val record = records.single { it["名称"] == subscription.name && (file == "cash" || it["类型"] == "订阅") }
                if (file == "cash") {
                    assertEquals("CNY", record["币种"])
                    assertEquals("77.00", record["原币金额"])
                    assertEquals("77.00", record["折算主币金额（CNY）"])
                    assertEquals("300.00", records.single { it["名称"] == purchase.name }["原币金额"])
                    assertTrue(records.none { it["名称"] == lifetime.name })
                } else {
                    assertEquals(subscription.category, record["分类"])
                    assertEquals("77.00", record["摊销成本（CNY）"])
                    val share = records.single { it["名称"] == lifetime.name && it["类型"] == "终身权益" }
                    assertEquals("180.00", share["终身费用（CNY）"])
                    assertEquals("", share["摊销成本（CNY）"])
                }
            }
            device.executeShellCommand("rm -- $path")
            compose.waitUntil(timeoutMillis = 20_000) {
                compose.onAllNodesWithText("已导出$kind").fetchSemanticsNodes().isEmpty()
            }
        }
    }

    private fun withReportData(test: (ActivityScenario<MainActivity>, Long, Subscription) -> Unit) {
        val today = BeijingCalendar.today()
        val id = newId()
        val suffix = id.take(8)
        val category = "报表分类 $suffix"
        val subscription = Subscription(id, "报表验证 $suffix", category = category, startDay = today, mode = TrackingMode.MANUAL)
        val payment = Payment(newId(), id, today, today, today + 1, Money("77.00", "CNY"))
        val monthly = Subscription(newId(), "月度订阅 $suffix", startDay = today - 29, mode = TrackingMode.MANUAL)
        val monthlyPayment = Payment(newId(), monthly.id, monthly.startDay, monthly.startDay, today + 1, Money("900.00", "CNY"))
        val subscriptions = listOf(subscription, monthly).associateBy(Subscription::id)
        val payments = listOf(payment, monthlyPayment).associateBy(Payment::id)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        LedgerStore.open(context).use { store ->
            runBlocking {
                store.update("添加报表验证记录") {
                    it.copy(subscriptions = it.subscriptions + subscriptions, payments = it.payments + payments)
                }
            }
            try {
                ActivityScenario.launch(MainActivity::class.java).use { activity ->
                    compose.waitUntil(timeoutMillis = 30_000) {
                        compose.onAllNodesWithTag("recent-agenda").fetchSemanticsNodes().isNotEmpty()
                    }
                    test(activity, today, subscription)
                }
            } finally {
                runBlocking {
                    store.update("删除报表验证记录") {
                        it.copy(subscriptions = it.subscriptions - subscriptions.keys, payments = it.payments - payments.keys)
                    }
                }
            }
        }
    }

    private fun selectReportView(label: String) {
        val choice = hasText(label) and hasClickAction()
        compose.onNode(hasScrollAction()).performScrollToNode(choice)
        compose.onNode(choice).performClick()
    }

    private fun verifyOverviewTrend(today: Long, trendLabel: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val overview = runBlocking { LedgerStore.open(context).use { store ->
            val compiled = store.awaitCompiled()
            compiledOverview(compiled, ScreenLedgerProjection(compiled, today).state(), today)
        } }
        val expected = overview.recent.trend
        fun expectedDescription(index: Int): String {
            val bucket = expected[index]
            val cost = if (bucket.hasCostRecords) reportAmountText(bucket.amortized, overview.currency, bucket.unknownCost) else "无记录"
            val cash = if (bucket.hasCashRecords) reportAmountText(bucket.paid, overview.currency, bucket.unknownCash) else "无记录"
            return "${bucket.label}，摊销 $cost，实付 $cash"
        }
        val directory = compose.onNodeWithTag("recent-agenda")
        val viewport = directory.fetchSemanticsNode().boundsInRoot
        val button = compose.onNodeWithText("查看概览").assertIsDisplayed()
        assertTrue(viewport.contains(button.fetchSemanticsNode().boundsInRoot.center))
        button.performClick()
        val average = compose.onNodeWithTag("overview-average").assertIsDisplayed()
        assertTrue(viewport.contains(average.fetchSemanticsNode().boundsInRoot.center))
        val trend = compose.onNodeWithContentDescription(trendLabel)
        directory.performScrollToNode(hasTestTag("trend-paid"))
        val paid = compose.onNodeWithTag("trend-paid").assertIsDisplayed()
        val paidBounds = paid.fetchSemanticsNode().boundsInRoot
        paid.performTouchInput { click(Offset(width * 0.52f, centerY)) }
        assertEquals(expectedDescription(15),
            trend.fetchSemanticsNode().config[SemanticsProperties.StateDescription])

        directory.performScrollToNode(hasTestTag("trend-amortized"))
        val amortized = compose.onNodeWithTag("trend-amortized").assertIsDisplayed()
        val amortizedBounds = amortized.fetchSemanticsNode().boundsInRoot
        assertEquals(paidBounds.left, amortizedBounds.left, 0.5f)
        assertEquals(paidBounds.right, amortizedBounds.right, 0.5f)
        val inTrend = hasAnyAncestor(hasContentDescription(trendLabel))
        fun peakLabel(value: BigDecimal) =
            displayAmount(value.max(BigDecimal.ZERO).setScale(currencyFractionDigits(overview.currency), RoundingMode.CEILING), overview.currency)
        val peakPaid = peakLabel(expected.maxOf { it.paid })
        val peakAmortized = peakLabel(expected.maxOf { it.amortized })
        compose.onNode(inTrend and hasText(peakPaid)).performScrollTo().assertIsDisplayed()
        compose.onNode(inTrend and hasText(peakAmortized)).performScrollTo().assertIsDisplayed()

        directory.performScrollToNode(hasTestTag("trend-amortized"))
        amortized.performTouchInput { click(Offset(width * 0.01f, centerY)) }
        assertEquals(expectedDescription(0),
            trend.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    }
}

internal fun UiDevice.openDownloadsInPicker(pickerPackage: String) {
    val downloads = Pattern.compile("(?iu)^(downloads|下载|下载内容|下載|下載內容)$")
    openPickerRoot(pickerPackage, downloads)
}

private fun UiDevice.openLocalDownloadFolder(pickerPackage: String) {
    val internalStorage = Pattern.compile("(?iu)^(?:${Pattern.quote(Build.MODEL)}|Internal storage|内部存储空间|內部儲存空間)$")
    openPickerRoot(pickerPackage, internalStorage)
    val folder = Pattern.compile("(?iu)^Download$")
    check(wait(Until.hasObject(By.res("android", "title").text(folder)), 5_000)) {
        "本机存储缺少 Download 文件夹"
    }
    clickPickerTitle(folder)
}

internal fun UiDevice.openPickerRoot(pickerPackage: String, label: Pattern) {
    val toolbarSelector = By.res(pickerPackage, "toolbar")
    val toolbar = requireNotNull(findObject(toolbarSelector))
    if (toolbar.hasObject(By.text(label))) return
    requireNotNull(toolbar.findObject(By.clazz("android.widget.ImageButton").clickable(true))).click()
    check(wait(Until.hasObject(By.res("android", "title").text(label)), 5_000)) {
        "系统文件选择器缺少目录入口"
    }
    clickPickerTitle(label)
    check(wait(Until.hasObject(toolbarSelector.hasDescendant(By.text(label))), 5_000)) {
        "系统文件选择器未打开所选位置"
    }
}

internal fun clickPickerTitle(label: Pattern) {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    val root = requireNotNull(automation.rootInActiveWindow)
    val title = root.findAccessibilityNodeInfosByViewId("android:id/title").first {
        it.text?.let { text -> label.matcher(text).matches() } == true
    }
    val row = generateSequence(title) { it.parent }.first(AccessibilityNodeInfo::isClickable)
    check(row.performAction(AccessibilityNodeInfo.ACTION_CLICK))
}
