package icu.gxb.subtrace.platform

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.ActivityOptions
import android.app.PendingIntent
import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Data
import androidx.work.workDataOf
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.PlanUpgrade
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.TrackingMode
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlatformIntegrationTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun launcherAppsHaveRealLabelsAndPersistentIcons() = runBlocking {
        val directory = LinkedAppDirectory(context)
        val apps = directory.available()
        assertTrue(apps.isNotEmpty())
        assertFalse(apps.any { it.packageName == context.packageName })
        assertEquals(apps.size, apps.distinctBy { it.packageName }.size)
        val installed = directory.info(apps.first().packageName)
        val cached = LinkedAppDirectory(context).cached(installed.packageName)
        assertNotNull(installed.launcher)
        assertTrue(installed.label.isNotBlank())
        assertEquals(installed.label, cached.label)
        assertTrue(requireNotNull(installed.icon).sameAs(requireNotNull(cached.icon)))
    }

    @Test
    fun associationReflectsExternalInstallAndUninstall() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val fixture = args.getString("linkedFixture")
        val expected = args.getString("linkedFixtureState")
        assumeTrue(fixture != null && expected in setOf("installed", "uninstalled"))
        val fixturePackage = requireNotNull(fixture)
        val directory = LinkedAppDirectory(context)
        val info = directory.info(fixturePackage)
        assertNotEquals(fixturePackage, info.label)
        args.getString("linkedFixtureLabel")?.let { assertEquals(it, info.label) }
        assertNotNull(info.icon)
        assertEquals(expected == "installed", directory.available().any { it.packageName == fixturePackage })

        if (expected == "installed") {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { assertTrue(directory.launch(it, requireNotNull(info.launcher))) }
                val device = UiDevice.getInstance(instrumentation)
                try {
                    withTimeout(10_000) {
                        while (device.currentPackageName != fixturePackage) delay(150)
                    }
                } finally {
                    device.pressBack()
                }
            }
        } else {
            assertNull(info.launcher)
        }
    }

    @Test
    fun workManagerPostsOneRenewalAndClearsItAfterPaymentChanges() = runBlocking {
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val today = BeijingCalendar.today()
        val id = newId()
        val subscription = Subscription(id = id, name = "通知验证", startDay = today - 20, mode = TrackingMode.MANUAL)
        val payment = Payment(newId(), id, today - 20, today - 20, today + 2, null)
        val tag = "subtrace://renewal/$id/${today + 2}/3"
        val overdueTag = "subtrace://renewal/$id/${today - 2}/-1"
        val originalTiming = RenewalReminders.timing(context)
        LedgerStore.open(context).use { store ->
            store.update("添加通知验证记录") {
                it.copy(subscriptions = it.subscriptions + (id to subscription), payments = it.payments + (payment.id to payment))
            }
            try {
                val morning = ReminderTiming(LocalTime.MIDNIGHT, false)
                RenewalReminders.setTiming(context, morning)
                runWorker()
                val sent = manager.activeNotifications.single { it.tag == tag }.notification
                assertEquals("通知验证 将在 2 天后到期", sent.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
                assertNotNull(sent.contentIntent)
                assertEquals("记一笔", sent.actions.single().title)
                runWorker()
                assertEquals(sent.`when`, manager.activeNotifications.single { it.tag == tag }.notification.`when`)
                store.update("更新通知验证记录") {
                    it.copy(payments = it.payments + (payment.id to payment.copy(endDay = today - 2)))
                }
                runWorker()
                assertFalse(manager.activeNotifications.any { it.tag == tag })
                assertFalse(manager.activeNotifications.any { it.tag == overdueTag })
                RenewalReminders.setTiming(context, morning.copy(afterExpiry = true))
                runWorker()
                val overdue = manager.activeNotifications.single { it.tag == overdueTag }.notification
                assertEquals("通知验证 已到期 2 天", overdue.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
                runWorker()
                assertEquals(overdue.`when`, manager.activeNotifications.single { it.tag == overdueTag }.notification.`when`)
                verifyEstimatedRenewalAction(store, manager, today)
            } finally {
                store.update("删除通知验证记录") {
                    it.copy(subscriptions = it.subscriptions - id, payments = it.payments - payment.id)
                }
                manager.cancel(tag, 0)
                manager.cancel(overdueTag, 0)
                RenewalReminders.setTiming(context, originalTiming)
            }
        }
    }

    private suspend fun verifyEstimatedRenewalAction(store: LedgerStore, manager: NotificationManager, today: Long) {
        val id = newId()
        val due = today + 2
        val subscription = Subscription(id, "预计提醒验证", startDay = due - 10, cycleUnit = CycleUnit.DAY,
            cycleCount = 10, standardPrice = Money("12", "CNY"), estimateFirstRenewal = true)
        val tag = "subtrace://renewal/$id/$due/3"
        store.update("添加预计提醒验证记录") { it.copy(subscriptions = it.subscriptions + (id to subscription)) }
        try {
            runWorker()
            val sent = manager.activeNotifications.single { it.tag == tag }.notification
            assertEquals("预计提醒验证 预计 2 天后续费", sent.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            val launch = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val activity = instrumentation.startActivitySync(launch)
            try {
                val action = sent.actions.single().actionIntent
                val device = UiDevice.getInstance(instrumentation)
                sendFromForeground(activity, action)
                awaitText("本次实付（可留空）")
                assertFalse(store.state.first().payments.values.any { it.subscriptionId == id })
                compose.onNodeWithText("保存").performClick()
                val updated = withTimeout(15_000) { store.state.first { state -> state.payments.values.any { it.subscriptionId == id } } }
                val row = updated.payments.values.single { it.subscriptionId == id }
                assertEquals(due, row.startDay)
                assertEquals(due + 10, row.endDay)
                assertNull(row.amount)
                awaitText("编辑")
                device.pressBack()
                sendFromForeground(activity, action)
                awaitText("编辑")
                assertTrue(compose.onAllNodesWithText("保存").fetchSemanticsNodes().isEmpty())
            } finally {
                instrumentation.runOnMainSync { activity.finish() }
                instrumentation.waitForIdleSync()
            }
        } finally {
            store.update("移除预计提醒验证记录") {
                it.copy(subscriptions = it.subscriptions - id, payments = it.payments.filterValues { row -> row.subscriptionId != id })
            }
            manager.cancel(tag, 0)
        }
    }

    private fun sendFromForeground(activity: Activity, action: PendingIntent) {
        instrumentation.runOnMainSync {
            val options = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= 34) {
                options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            }
            action.send(activity, 0, null, null, null, null, options.toBundle())
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun prepaidUpgradeInvalidatesAnOpenRenewalEvenWhenExpiryIsUnchanged() = runBlocking {
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val today = BeijingCalendar.today()
        val due = today + 2
        val sub = Subscription(newId(), "升级通知验证", startDay = today - 10, mode = TrackingMode.MANUAL)
        val lite = Payment(newId(), sub.id, today - 10, today - 10, due, Money("12", "CNY"), planName = "Lite")
        val standard = Payment(newId(), sub.id, today, today + 1, due, planName = "Standard",
            upgrade = PlanUpgrade(lite.id, "Lite"))
        val tag = "subtrace://renewal/" + sub.id + "/" + due + "/3"
        val original = RenewalReminders.timing(context)
        LedgerStore.open(context).use { store ->
            store.update("登记通知核对所用的权益") {
                it.copy(subscriptions = it.subscriptions + (sub.id to sub), payments = it.payments + (lite.id to lite))
            }
            try {
                RenewalReminders.setTiming(context, ReminderTiming(LocalTime.MIDNIGHT, false))
                runWorker()
                val first = manager.activeNotifications.single { it.tag == tag }.notification
                val staleAction = first.actions.single().actionIntent
                val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                try {
                    sendFromForeground(activity, staleAction)
                    awaitText("本次实付（可留空）")
                    store.update("提前登记次日生效的同日到期升级") { it.copy(payments = it.payments + (standard.id to standard)) }
                    runWorker()
                    val refreshed = manager.activeNotifications.single { it.tag == tag }.notification
                    assertEquals("升级通知验证 · Standard 将在 2 天后到期", refreshed.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
                    assertEquals(first.`when`, refreshed.`when`)
                    assertNotEquals(staleAction, refreshed.actions.single().actionIntent)
                    compose.onNodeWithText("保存").performClick()
                    awaitText("这期提醒已更新，请从订阅详情重新登记")
                    assertEquals(2, store.state.first().payments.values.count { it.subscriptionId == sub.id })
                    sendFromForeground(activity, staleAction)
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithText("编辑").fetchSemanticsNodes().isNotEmpty() &&
                            compose.onAllNodesWithText("保存").fetchSemanticsNodes().isEmpty()
                    }
                    assertFalse(store.state.first().matchesReminder(sub.id, due))
                    assertTrue(store.state.first().matchesReminder(sub.id, due, standard.id))
                    sendFromForeground(activity, refreshed.actions.single().actionIntent)
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithText("本次实付（可留空）").fetchSemanticsNodes().isNotEmpty()
                    }
                    store.update("更改新套餐到期日") { it.copy(payments = it.payments + (standard.id to standard.copy(endDay = due + 30))) }
                    runWorker()
                    assertFalse(manager.activeNotifications.any { it.tag == tag })
                } finally {
                    instrumentation.runOnMainSync { activity.finish() }
                    instrumentation.waitForIdleSync()
                }
            } finally {
                store.update("删除升级通知核对记录") {
                    it.copy(subscriptions = it.subscriptions - sub.id, payments = it.payments - lite.id - standard.id)
                }
                manager.cancel(tag, 0)
                RenewalReminders.setTiming(context, original)
            }
        }
    }

    @Test
    fun lateDailyWorkRefreshesVisibleEstimateAndHonorsDismissal() = runBlocking {
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val device = UiDevice.getInstance(instrumentation)
        val original = RenewalReminders.timing(context)
        val timing = ReminderTiming(LocalTime.of(23, 59, 59), false)
        val now = ZonedDateTime.now()
        val target = now.toLocalDate().minusDays(1).atTime(timing.time).atZone(now.zone)
        val due = target.withZoneSameInstant(BeijingCalendar.zone).toLocalDate().toEpochDay() + 3
        val remaining = due - BeijingCalendar.today()
        val id = newId()
        val sub = Subscription(id, "延时提醒验证", startDay = due - 10, cycleUnit = CycleUnit.DAY, cycleCount = 10,
            estimateFirstRenewal = true)
        val payment = Payment(newId(), id, sub.startDay, sub.startDay, due, Money("15", "CNY"))
        val tag = "subtrace://renewal/$id/$due/3"
        val work = workDataOf(RenewalReminders.DAILY to true, RenewalReminders.SCHEDULED_AT to target.toInstant().toEpochMilli())
        fun displayed(): Notification? = manager.activeNotifications.singleOrNull { it.tag == tag }?.notification
        LedgerStore.open(context).use { store ->
            try {
                RenewalReminders.setTiming(context, timing)
                store.update("添加延时提醒验证订阅") { it.copy(subscriptions = it.subscriptions + (id to sub)) }
                runWorker(work)
                val estimate = requireNotNull(displayed())
                assertEquals("延时提醒验证 预计 ${remaining} 天后续费", estimate.extras.getCharSequence(Notification.EXTRA_TITLE))
                store.update("确认本期权益") { it.copy(payments = it.payments + (payment.id to payment)) }
                runWorker()
                val confirmed = requireNotNull(displayed())
                val title = "延时提醒验证 将在 ${remaining} 天后到期"
                assertEquals(title, confirmed.extras.getCharSequence(Notification.EXTRA_TITLE))
                assertEquals(estimate.`when`, confirmed.`when`)
                assertTrue(confirmed.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
                assertTrue(device.openNotification())
                val text = requireNotNull(device.wait(Until.findObject(By.text(title)), 10_000))
                val row = generateSequence(text) { it.parent }.first { it.visibleBounds.width() >= device.displayWidth / 3 }
                val bounds = row.visibleBounds
                device.swipe(bounds.centerX(), bounds.centerY(), minOf(device.displayWidth - 1, bounds.right + bounds.width() / 2), bounds.centerY(), 12)
                withTimeout(6_000) { while (displayed() != null) delay(100) }
                device.pressBack()
                store.update("更改提醒验证订阅名称") {
                    it.copy(subscriptions = it.subscriptions + (id to sub.copy(name = "修改后的提醒验证")))
                }
                runWorker(work)
                assertNull(displayed())
            } finally {
                manager.cancel(tag, 0)
                store.update("移除延时提醒验证记录") {
                    it.copy(subscriptions = it.subscriptions - id, payments = it.payments - payment.id)
                }
                RenewalReminders.setTiming(context, original)
            }
        }
    }

    private suspend fun runWorker(data: Data = Data.EMPTY) {
        val workManager = WorkManager.getInstance(context)
        val request = OneTimeWorkRequestBuilder<RenewalReminderWorker>().setInputData(data).build()
        workManager.enqueue(request)
        val completed = withTimeout(30_000) {
            workManager.getWorkInfoByIdFlow(request.id).first { it?.state?.isFinished == true }
        }
        assertEquals(WorkInfo.State.SUCCEEDED, completed?.state)
    }
}
