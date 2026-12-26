package icu.gxb.subtrace.ui

import android.app.Dialog
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ShortcutManager
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.R
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.BusinessSettings
import icu.gxb.subtrace.domain.LedgerTheme
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.platform.AgendaWidgetProvider
import icu.gxb.subtrace.platform.AgendaWidgets
import icu.gxb.subtrace.platform.businessToday
import icu.gxb.subtrace.platform.newId
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HomeEntryFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun homeShortcutChoosesASubscriptionAndPreservesTheOpenDraft() {
        LedgerStore.open(context).use { store ->
            val day = runBlocking { store.awaitState() }.businessToday()
            val members = listOf("音乐", "视频").map { Subscription(newId(), "快捷$it ${newId().take(5)}", startDay = day) }
                .associateBy(Subscription::id)
            val owner = members.values.first()
            runBlocking { store.update("登记快捷方式验收") { it.copy(subscriptions = it.subscriptions + members) } }
            try {
                compose.openLibrary()
                val create = hasContentDescription("新建订阅") and hasClickAction()
                compose.waitUntil(20_000) { compose.onAllNodes(create).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(create).performClick()
                val name = hasText("订阅名称") and hasSetTextAction()
                compose.waitUntil(20_000) { compose.onAllNodes(name and isFocused()).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(name).performTextReplacement("保留编辑中的名称")
                val shortcut = requireNotNull(context.getSystemService(ShortcutManager::class.java))
                    .manifestShortcuts.single { it.id == "record_payment" }
                assertEquals("记一笔", shortcut.shortLabel)
                compose.runOnIdle {
                    compose.activity.startActivity(Intent(requireNotNull(shortcut.intent))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                }
                val search = hasText("搜索名称或分类") and hasSetTextAction()
                compose.waitUntil(20_000) { compose.onAllNodes(search).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(search).performTextReplacement(owner.name)
                compose.onNode(hasText(owner.name) and hasClickAction() and !hasSetTextAction()).performClick()
                val amount = hasText("本次实付（可留空）") and hasSetTextAction()
                compose.waitUntil(20_000) { compose.onAllNodes(amount and isFocused()).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(amount).assertIsDisplayed()
                compose.reviewCapture("shortcut")
                compose.onNodeWithContentDescription("返回").performClick()
                compose.waitUntil(20_000) { compose.onAllNodes(name and hasText("保留编辑中的名称")).fetchSemanticsNodes().isNotEmpty() }
                assertTrue(runBlocking { store.awaitState() }.payments.values.none { it.subscriptionId in members })
            } finally {
                runBlocking { store.update("清理快捷方式验收") { it.copy(subscriptions = it.subscriptions - members.keys) } }
            }
        }
    }

    @Test fun launchAppearanceTracksSavedThemeAndSystemModeAcrossRecreation() {
        val store = LedgerStore.open(context)
        val original = runBlocking { store.awaitState() }.presentation.theme
        fun select(theme: LedgerTheme) {
            runBlocking { store.update("检查启动主题") { it.copy(presentation = it.presentation.copy(theme = theme)) } }
        }
        fun night(configuration: Configuration) = configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val system = night(android.content.res.Resources.getSystem().configuration)
        val target = if (system == Configuration.UI_MODE_NIGHT_YES) Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
        try {
            select(if (target == Configuration.UI_MODE_NIGHT_YES) LedgerTheme.DARK else LedgerTheme.LIGHT)
            compose.waitUntil(25_000) { night(compose.activity.resources.configuration) == target }
            compose.activityRule.scenario.recreate()
            assertEquals(target, night(compose.activity.resources.configuration))
            compose.reviewCapture("theme")
            select(LedgerTheme.SYSTEM)
            compose.waitUntil(25_000) { night(compose.activity.resources.configuration) == system }
        } finally {
            select(original)
            store.close()
        }
    }

    @Test fun widgetUpdatesWithLedgerAndBusinessDayAndOpensTheRightDetail() {
        val device = UiDevice.getInstance(instrumentation)
        val manager = AppWidgetManager.getInstance(context)
        val component = ComponentName(context, AgendaWidgetProvider::class.java)
        val store = LedgerStore.open(context)
        val before = runBlocking { store.awaitState() }
        val ledgerId = runBlocking { store.awaitCompiled() }.facts.ledgerId.value
        val showNames = AgendaWidgets.namesVisible(context, ledgerId)
        val west = BusinessSettings("Pacific/Pago_Pago")
        val east = BusinessSettings("Pacific/Kiritimati")
        val day = LocalDate.now(west.zone).toEpochDay()
        val member = Subscription(newId(), "桌面验收 ${newId().take(5)}", startDay = day - 10, remindDays = emptyList())
        val purchase = Payment(newId(), member.id, day - 10, day - 10, day, Money("10", "CNY"))
        val host = AppWidgetHost(context, 3815)
        val id = host.allocateAppWidgetId()
        lateinit var view: AppWidgetHostView
        val dialog = compose.runOnUiThread { Dialog(compose.activity) }
        fun textOf(target: Int): String? = compose.runOnUiThread { view.findViewById<TextView>(target)?.text?.toString() }
        device.executeShellCommand("appwidget grantbind --package ${context.packageName}")
        try {
            runBlocking {
                AgendaWidgets.setNamesVisible(context, ledgerId, false)
                store.update("登记小组件事项") { it.copy(businessSettings = west, subscriptions = it.subscriptions + (member.id to member),
                    payments = it.payments + (purchase.id to purchase)) }
            }
            val options = Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 320)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 320)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 120)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 120)
            }
            assertTrue(manager.bindAppWidgetIdIfAllowed(id, component, options))
            compose.runOnUiThread {
                host.startListening()
                view = host.createView(compose.activity, id, manager.getAppWidgetInfo(id))
                dialog.apply {
                    setContentView(view)
                    show()
                    window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, (148 * context.resources.displayMetrics.density).toInt())
                    window?.setBackgroundDrawableResource(android.R.color.transparent)
                }
            }
            compose.waitUntil(35_000) { textOf(R.id.widget_date) == "今天" }
            assertEquals("到期", textOf(R.id.widget_title))
            compose.reviewCapture("widget-hidden")
            compose.runOnUiThread { dialog.dismiss() }
            compose.onNodeWithContentDescription("设置").performClick()
            val toggle = hasText("显示订阅名称") and hasClickAction()
            compose.waitUntil(20_000) { compose.onAllNodes(toggle).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(toggle).performScrollTo().performClick()
            compose.waitUntil(20_000) { textOf(R.id.widget_title) == member.name }
            assertFalse(AgendaWidgets.namesVisible(context, newId()))
            runBlocking { store.update("切换业务日期") { it.copy(businessSettings = east) } }
            compose.waitUntil(35_000) { textOf(R.id.widget_title) != member.name }
            val tomorrow = LocalDate.now(east.zone).toEpochDay() + 1
            runBlocking { store.update("更正到期日") { it.copy(payments = it.payments + (purchase.id to purchase.copy(endDay = tomorrow))) } }
            compose.waitUntil(35_000) { textOf(R.id.widget_title) == member.name && textOf(R.id.widget_date) == "明天" }
            compose.runOnUiThread { dialog.show() }
            compose.reviewCapture("widget-visible")
            val nextYear = LocalDate.of(LocalDate.now(east.zone).year + 1, 12, 31)
            compose.runOnUiThread {
                val density = context.resources.displayMetrics.density
                dialog.window?.setLayout((176 * density).toInt(), (126 * density).toInt())
                manager.updateAppWidgetOptions(id, Bundle(options).apply {
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 160)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 160)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 110)
                })
            }
            runBlocking { store.update("登记跨年续费") {
                it.copy(payments = it.payments + (purchase.id to purchase.copy(endDay = nextYear.toEpochDay())))
            } }
            compose.waitUntil(35_000) { textOf(R.id.widget_date) == "${nextYear.year}\n12/31" }
            compose.reviewCapture("widget-narrow")
            compose.runOnUiThread {
                val item = view.findViewById<View>(R.id.widget_item)
                val kind = view.findViewById<TextView>(R.id.widget_kind)
                assertTrue(kind.width > 0 && kind.layout.getEllipsisCount(0) == 0)
                assertTrue(item.bottom <= (item.parent as View).height)
                assertEquals(View.GONE, view.findViewById<View>(R.id.widget_more).visibility)
            }
            compose.runOnUiThread {
                assertTrue(view.findViewById<View>(R.id.widget_item).performClick())
                dialog.dismiss()
            }
            compose.waitUntil(20_000) { compose.onAllNodes(hasText("记一笔") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(member.name)).assertIsDisplayed()
        } finally {
            compose.runOnUiThread { dialog.dismiss() }
            host.stopListening()
            host.deleteHost()
            device.executeShellCommand("appwidget revokebind --package ${context.packageName}")
            runBlocking {
                AgendaWidgets.setNamesVisible(context, ledgerId, showNames)
                store.update("清理小组件验收") { it.copy(businessSettings = before.businessSettings,
                    subscriptions = it.subscriptions - member.id, payments = it.payments - purchase.id) }
            }
            store.close()
        }
    }
}
