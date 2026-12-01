package icu.gxb.subtrace.ui

import android.os.Environment
import android.os.ParcelFileDescriptor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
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
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.TrackingMode
import icu.gxb.subtrace.platform.newId
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.util.regex.Pattern
import kotlinx.coroutines.runBlocking
import org.apache.commons.csv.CSVFormat
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ReportFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun switchesCalendarRangesAndShowsStoredReportData() {
        val today = BeijingCalendar.today()
        val date = LocalDate.ofEpochDay(today)
        val id = newId()
        val suffix = id.take(8)
        val category = "报表分类 $suffix"
        val subscription = Subscription(id, "报表验证 $suffix", category = category, startDay = today, mode = TrackingMode.MANUAL)
        val payment = Payment(newId(), id, today, today, today + 1, Money("77.00", "CNY"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        LedgerStore.open(context).use { store ->
            runBlocking {
                store.update("添加报表验证记录") {
                    it.copy(subscriptions = it.subscriptions + (id to subscription), payments = it.payments + (payment.id to payment))
                }
            }
            var activity: ActivityScenario<MainActivity>? = null
            try {
                activity = ActivityScenario.launch(MainActivity::class.java)
                compose.waitUntil(timeoutMillis = 30_000) {
                    compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("报表").performClick()
                compose.onNodeWithText("${date.year} 年 ${date.monthValue} 月").assertIsDisplayed()
                compose.onNodeWithContentDescription("上一月").performClick()
                val previous = date.minusMonths(1)
                compose.onNodeWithText("${previous.year} 年 ${previous.monthValue} 月").assertIsDisplayed()
                compose.onNodeWithContentDescription("下一月").performClick()
                compose.onNodeWithText("按年").performClick()
                compose.onNodeWithText("${date.year} 年").assertIsDisplayed()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText("摊销成本").fetchSemanticsNodes().isNotEmpty()
                }
                val trendLabel = "摊销成本和实付净额趋势"
                compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription(trendLabel))
                val trend = compose.onNodeWithContentDescription(trendLabel)
                assertEquals((date.monthValue - 1).toFloat(), trend.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
                trend.performTouchInput { swipeRight(startX = width * 0.1f, endX = width * 0.96f) }
                assertEquals(11f, trend.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
                val chosenIndex = if (date.monthValue == 2) 2f else 1f
                trend.performSemanticsAction(SemanticsActions.SetProgress) { it(chosenIndex - 1f) }
                trend.performSemanticsAction(SemanticsActions.RequestFocus)
                trend.performKeyInput { pressKey(Key.DirectionRight) }
                assertEquals(chosenIndex, trend.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
                activity.recreate()
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithText("摊销成本").fetchSemanticsNodes().isNotEmpty() ||
                        compose.onAllNodes(hasContentDescription(trendLabel)).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription(trendLabel))
                assertEquals(chosenIndex, trend.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
                compose.onNode(hasScrollAction()).performScrollToNode(hasText("自定义"))
                compose.onNodeWithText("自定义").performClick()
                compose.onNodeWithText("结束日期（含当天）").assertIsDisplayed()
                compose.waitUntil(timeoutMillis = 10_000) {
                    compose.onAllNodesWithText("摊销成本").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNode(hasScrollAction()).performScrollToNode(hasText(category))
                compose.onAllNodesWithText(category).onFirst().assertIsDisplayed()
                val device = UiDevice.getInstance(instrumentation)
                for ((kind, file) in listOf("实付流水" to "cash", "摊销明细" to "cost")) {
                    val export = "导出${kind} CSV"
                    compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription(export))
                    compose.onNodeWithContentDescription(export).assertIsEnabled().assertIsDisplayed().performClick()
                    val fileName = requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), 20_000)) {
                        val hierarchy = ByteArrayOutputStream().also(device::dumpWindowHierarchy)
                        "${kind}导出的系统文件选择器缺少文件名输入框：${hierarchy.toString("UTF-8")}"
                    }
                    val pickerPackage = requireNotNull(fileName.applicationPackage)
                    val downloads = Pattern.compile("(?iu)^(downloads|下载|下载内容)$")
                    val toolbar = requireNotNull(device.findObject(By.res(pickerPackage, "toolbar")))
                    if (!toolbar.hasObject(By.text(downloads))) {
                        requireNotNull(toolbar.findObject(By.clazz("android.widget.ImageButton").clickable(true))).click()
                        requireNotNull(device.wait(Until.findObject(By.text(downloads)), 5_000)).click()
                        check(device.wait(Until.hasObject(By.res(pickerPackage, "toolbar").hasDescendant(By.text(downloads))), 5_000))
                    }
                    val outputName = "SubTrace-report-test-$file-$suffix.csv"
                    requireNotNull(device.findObject(By.clazz("android.widget.EditText"))).setText(outputName)
                    val save = By.text(Pattern.compile("(?iu)^(save|保存)$")).enabled(true).clickable(true)
                    requireNotNull(device.wait(Until.findObject(save), 10_000)) { "系统文件选择器没有显示保存按钮" }.click()
                    check(device.wait(Until.hasObject(By.pkg(context.packageName)), 20_000)) { "系统文件选择器尚未返回报表" }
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
                        val record = parser.single { it["名称"] == subscription.name }
                        if (file == "cash") {
                            assertEquals("CNY", record["币种"])
                            assertEquals("77.00", record["原币金额"])
                            assertEquals("77.00", record["折算主币金额（CNY）"])
                        } else {
                            assertEquals(category, record["分类"])
                            assertEquals("77.00", record["摊销成本（CNY）"])
                        }
                    }
                    device.executeShellCommand("rm -- $path")
                    compose.waitUntil(timeoutMillis = 20_000) {
                        compose.onAllNodesWithText("已导出$kind").fetchSemanticsNodes().isEmpty()
                    }
                }
            } finally {
                activity?.close()
                runBlocking {
                    store.update("删除报表验证记录") {
                        it.copy(subscriptions = it.subscriptions - id, payments = it.payments - payment.id)
                    }
                }
            }
        }
    }
}
