package icu.gxb.subtrace.ui

import android.content.pm.PackageManager
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.platform.LinkedAppDirectory
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class AppAssociationFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @org.junit.Before fun openSubscriptions() = compose.openLibrary()

    @Test
    fun optionalPickerChangesOnlyAssociationAndKeepsPaymentHistory() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val apps = runBlocking { LinkedAppDirectory(context).available().take(2) }
        assertEquals(2, apps.size)
        val title = "个人会员 ${newId().takeLast(8)}"
        LedgerStore.open(context).use { store ->
            compose.waitUntil(35_000) { compose.onAllNodes(hasContentDescription("新建订阅")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("新建订阅").performClick()
            compose.onNodeWithText("订阅名称").performTextReplacement(title)
            compose.onNodeWithText("一个月").performScrollTo().performClick()
            save()
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("subscription-directory").performScrollToNode(hasText(title))
            compose.onNode(hasText(title) and hasClickAction()).performClick()
            val sub = runBlocking { store.state.first().subscriptions.values.single { it.name == title } }
            assertEquals(null, sub.linkedPackage)
            val day = BeijingCalendar.today()
            val existing = runBlocking { store.state.first().payments.values.single { it.subscriptionId == sub.id } }
            val payment = existing.copy(paidDay = day, amount = Money("18", "CNY"), onlyExpiry = false)
            runBlocking { store.update("登记会员付款") { it.copy(payments = it.payments + (payment.id to payment)) } }

            fun edit() {
                compose.onNodeWithContentDescription("编辑").performScrollTo().performClick()
                compose.onNodeWithText("更多信息").performScrollTo().performClick()
            }
            fun verify(expected: String?) {
                compose.waitUntil(10_000) { compose.onAllNodesWithText("已记录实付").fetchSemanticsNodes().isNotEmpty() }
                val snapshot = runBlocking { store.snapshot.first() }
                val record = snapshot.state.subscriptions.getValue(sub.id)
                assertEquals(title, record.name)
                assertEquals(expected, record.linkedPackage)
                assertEquals(payment, snapshot.state.payments.getValue(payment.id))
            }
            for ((index, app) in apps.withIndex()) {
                edit()
                compose.onNodeWithText(if (index == 0) "关联应用" else "更换关联应用").performScrollTo().performClick()
                compose.onNodeWithText("搜索应用名或软件包名").performTextReplacement(app.packageName)
                val result = hasText(app.packageName) and hasClickAction() and !hasSetTextAction()
                compose.waitUntil(10_000) { compose.onAllNodes(result).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(result).performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithText("选择应用").fetchSemanticsNodes().isEmpty() }
                save()
                verify(app.packageName)
            }
            edit()
            compose.onNodeWithText("解除关联").performScrollTo().performClick()
            save()
            verify(null)
            assertTrue(runBlocking { store.history.first() }.count { it.description == "编辑订阅 $title" } == 3)
        }
    }

    private fun save() = compose.onNodeWithText("保存").performClick()

    @Test
    fun visiblePickerAndDetailsFollowPackageChanges() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("linkedFixtureLive") == "true")
        val fixture = requireNotNull(args.getString("linkedFixture"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val directory = LinkedAppDirectory(context)
        val installed = runBlocking { directory.available().single { it.packageName == fixture } }
        val originalState = context.packageManager.getApplicationEnabledSetting(fixture)
        val restoreCommand = when (originalState) {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> "default-state"
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "enable"
            else -> error("测试应用应当可启动")
        }
        val device = UiDevice.getInstance(instrumentation)
        fun packageCommand(command: String) {
            val output = device.executeShellCommand("pm $command --user current $fixture")
            assertTrue(output, output.contains("new state:"))
        }
        fun waitForText(label: String, present: Boolean) = compose.waitUntil(15_000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() == present
        }
        val sub = Subscription(newId(), "应用可见性 ${newId().take(6)}", startDay = BeijingCalendar.today(), linkedPackage = fixture)
        LedgerStore.open(context).use { store ->
            runBlocking { store.update("关联测试应用") { it.copy(subscriptions = it.subscriptions + (sub.id to sub)) } }
            try {
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
                val list = compose.onNodeWithTag("subscription-directory")
                list.performScrollToNode(hasText("搜索订阅"))
                compose.onNodeWithText("搜索订阅").performTextReplacement(sub.name)
                val row = hasText(sub.name) and hasClickAction() and !hasSetTextAction()
                list.performScrollToNode(row)
                compose.onNode(row).performClick()
                compose.onNodeWithText("资料").performScrollTo().performClick()
                waitForText("打开应用", true)
                packageCommand("disable-user")
                waitForText("打开应用", false)
                val cached = directory.cached(fixture)
                assertEquals(installed.label, cached.label)
                assertTrue(requireNotNull(installed.icon).sameAs(requireNotNull(cached.icon)))
                packageCommand(restoreCommand)
                waitForText("打开应用", true)
                compose.onNodeWithContentDescription("编辑").performScrollTo().performClick()
                compose.onNodeWithText("更多信息").performScrollTo().performClick()
                compose.onNodeWithText("更换关联应用").performScrollTo().performClick()
                compose.onNodeWithText("搜索应用名或软件包名").performTextReplacement(fixture)
                val item = hasText(fixture) and hasClickAction() and !hasSetTextAction()
                fun waitForResult(present: Boolean) = compose.waitUntil(15_000) {
                    compose.onAllNodes(item).fetchSemanticsNodes().isNotEmpty() == present
                }
                waitForResult(true)
                packageCommand("disable-user")
                waitForResult(false)
                waitForText("没有符合条件的应用", true)
                packageCommand(restoreCommand)
                waitForResult(true)
                assertEquals(sub, runBlocking { store.state.first().subscriptions[sub.id] })
            } finally {
                packageCommand(restoreCommand)
                runBlocking { store.update("移除测试订阅") { it.copy(subscriptions = it.subscriptions - sub.id) } }
            }
        }
    }
}
