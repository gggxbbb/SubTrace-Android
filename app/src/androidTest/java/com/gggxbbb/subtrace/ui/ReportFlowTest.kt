package com.gggxbbb.subtrace.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.gggxbbb.subtrace.MainActivity
import com.gggxbbb.subtrace.data.LedgerStore
import com.gggxbbb.subtrace.domain.Billing
import com.gggxbbb.subtrace.domain.Money
import com.gggxbbb.subtrace.domain.Payment
import com.gggxbbb.subtrace.domain.Subscription
import com.gggxbbb.subtrace.domain.TrackingMode
import com.gggxbbb.subtrace.domain.newId
import java.time.LocalDate
import java.util.regex.Pattern
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

class ReportFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun switchesCalendarRangesAndShowsStoredReportData() {
        val today = Billing.today()
        val date = LocalDate.ofEpochDay(today)
        val id = newId()
        val suffix = id.take(8)
        val category = "报表分类 $suffix"
        val subscription = Subscription(id, "报表验证 $suffix", category = category, startDay = today, mode = TrackingMode.MANUAL)
        val payment = Payment(newId(), id, today, today, today + 1, Money("77.00", "CNY", "77.00"))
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
                    compose.onAllNodesWithText(subscription.name).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("报表").performClick()
                compose.onNodeWithText("${date.year} 年 ${date.monthValue} 月").assertIsDisplayed()
                compose.onNodeWithContentDescription("上一月").performClick()
                val previous = date.minusMonths(1)
                compose.onNodeWithText("${previous.year} 年 ${previous.monthValue} 月").assertIsDisplayed()
                compose.onNodeWithContentDescription("下一月").performClick()
                compose.onNodeWithText("按年").performClick()
                compose.onNodeWithText("${date.year} 年").assertIsDisplayed()
                compose.onNodeWithText("自定义").performClick()
                compose.onNodeWithText("结束日期（含当天）").assertIsDisplayed()
                compose.waitUntil(timeoutMillis = 10_000) {
                    compose.onAllNodesWithText("摊销成本").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNode(hasScrollAction()).performScrollToNode(hasText(category))
                compose.onAllNodesWithText(category).onFirst().assertIsDisplayed()
                val export = "导出实付流水 CSV"
                compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription(export))
                compose.onNodeWithContentDescription(export).assertIsDisplayed().performClick()

                val device = UiDevice.getInstance(instrumentation)
                val fileName = requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), 10_000)) {
                    "系统文件选择器没有显示文件名输入框"
                }
                fileName.setText("SubTrace-report-test-$suffix.csv")
                val save = By.text(Pattern.compile("(?iu)^(save|保存)$")).enabled(true).clickable(true)
                requireNotNull(device.wait(Until.findObject(save), 10_000)) { "系统文件选择器没有显示保存按钮" }.click()
                compose.waitUntil(timeoutMillis = 10_000) {
                    compose.onAllNodesWithText("已导出实付流水").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("已导出实付流水").assertIsDisplayed()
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
