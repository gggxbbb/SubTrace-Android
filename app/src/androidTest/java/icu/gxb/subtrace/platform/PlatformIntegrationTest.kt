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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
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
import icu.gxb.subtrace.ui.createBundleAction
import icu.gxb.subtrace.ui.openLibrary
import icu.gxb.subtrace.ui.reminderMomentText
import icu.gxb.subtrace.ui.reviewCapture
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.data.eventlog.BillingPeriod
import icu.gxb.subtrace.data.eventlog.CashDraft
import icu.gxb.subtrace.data.eventlog.LedgerCommand
import icu.gxb.subtrace.data.eventlog.CurrencyCode
import icu.gxb.subtrace.data.eventlog.DecimalValue
import icu.gxb.subtrace.data.eventlog.LedgerId
import icu.gxb.subtrace.data.eventlog.LedgerNoticeKind
import icu.gxb.subtrace.data.eventlog.LedgerQueries
import icu.gxb.subtrace.data.eventlog.PeriodUnit
import icu.gxb.subtrace.data.eventlog.RecordedAmount
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.CashIssue
import icu.gxb.subtrace.domain.PlanUpgrade
import icu.gxb.subtrace.domain.CycleUnit
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.TrackingMode
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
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
        val originalTiming = RenewalReminders.timing(context)
        LedgerStore.open(context).use { store ->
            val ledgerId = store.awaitCompiled().facts.ledgerId.value
            val tag = renewalTag(ledgerId, id, today + 2, 3)
            val overdueTag = renewalTag(ledgerId, id, today - 2, -1)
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
                assertEquals(listOf("登记续费", "稍后提醒", "本期不再提醒"), sent.actions.map { it.title.toString() })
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
        val tag = renewalTag(store.awaitCompiled().facts.ledgerId.value, id, due, 3)
        store.update("添加预计提醒验证记录") { it.copy(subscriptions = it.subscriptions + (id to subscription)) }
        try {
            runWorker()
            val sent = manager.activeNotifications.single { it.tag == tag }.notification
            assertEquals("预计提醒验证 预计 2 天后续费", sent.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            val launch = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val activity = instrumentation.startActivitySync(launch)
            try {
                val action = sent.actions.first().actionIntent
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
                awaitDetailEditor()
                device.pressBack()
                sendFromForeground(activity, action)
                awaitDetailEditor()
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

    private fun awaitDetailEditor() {
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("编辑").fetchSemanticsNodes().isNotEmpty() }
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
        val original = RenewalReminders.timing(context)
        LedgerStore.open(context).use { store ->
            val tag = renewalTag(store.awaitCompiled().facts.ledgerId.value, sub.id, due, 3)
            store.update("登记通知核对所用的权益") {
                it.copy(subscriptions = it.subscriptions + (sub.id to sub), payments = it.payments + (lite.id to lite))
            }
            try {
                RenewalReminders.setTiming(context, ReminderTiming(LocalTime.MIDNIGHT, false))
                runWorker()
                val first = manager.activeNotifications.single { it.tag == tag }.notification
                val staleAction = first.actions.first().actionIntent
                val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                try {
                    sendFromForeground(activity, staleAction)
                    awaitText("本次实付（可留空）")
                    store.update("提前登记次日生效的同日到期升级") { it.copy(payments = it.payments + (standard.id to standard)) }
                    runWorker()
                    val refreshed = manager.activeNotifications.single { it.tag == tag }.notification
                    assertEquals("升级通知验证 · Standard 将在 2 天后到期", refreshed.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
                    assertEquals(first.`when`, refreshed.`when`)
                    assertNotEquals(staleAction, refreshed.actions.first().actionIntent)
                    compose.onNodeWithText("保存").performClick()
                    awaitText("这期提醒已更新，请从订阅详情重新登记")
                    assertEquals(2, store.state.first().payments.values.count { it.subscriptionId == sub.id })
                    sendFromForeground(activity, staleAction)
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithContentDescription("编辑").fetchSemanticsNodes().isNotEmpty() &&
                            compose.onAllNodesWithText("保存").fetchSemanticsNodes().isEmpty()
                    }
                    val compiled = store.awaitCompiled()
                    val oldProof = Json.decodeFromString<ReminderProof>(requireNotNull(first.extras.getString(RenewalReminders.EXTRA_RENEWAL_PROOF)))
                    val newProof = Json.decodeFromString<ReminderProof>(requireNotNull(refreshed.extras.getString(RenewalReminders.EXTRA_RENEWAL_PROOF)))
                    assertFalse(compiled.matchesReminder(sub.id, due, oldProof))
                    assertEquals(standard.id, newProof.fact)
                    assertTrue(compiled.matchesReminder(sub.id, due, newProof))
                    sendFromForeground(activity, refreshed.actions.first().actionIntent)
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
        val work = workDataOf(RenewalReminders.DAILY to true, RenewalReminders.SCHEDULED_AT to target.toInstant().toEpochMilli())
        LedgerStore.open(context).use { store ->
            val tag = renewalTag(store.awaitCompiled().facts.ledgerId.value, id, due, 3)
            fun displayed(): Notification? = manager.activeNotifications.singleOrNull { it.tag == tag }?.notification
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
                try {
                    assertTrue(device.wait(Until.hasObject(By.text(title)), 10_000))
                    device.waitForIdle()
                    val y = requireNotNull(device.findObject(By.text(title))).visibleBounds.centerY()
                    assertTrue(device.swipe(device.displayWidth / 4, y, device.displayWidth - 8, y, 24))
                    withTimeout(6_000) { while (displayed() != null) delay(100) }
                } finally {
                    device.pressBack()
                }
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

    @Test
    fun typedPriceAndPrepaidStartNoticesValidateTheirLedgerAndCancelWhenPriceIsCorrected() = runBlocking {
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val originalTiming = RenewalReminders.timing(context)
        val today = BeijingCalendar.today()
        val due = today + 2
        val subscription = Subscription(newId(), "权益提醒验证", startDay = today - 10, standardPrice = Money("10", "CNY"))
        val expired = Payment(newId(), subscription.id, today - 10, today - 10, today - 2, Money("10", "CNY"))
        val future = Payment(newId(), subscription.id, today - 4, due, due + 30, Money("10", "CNY"))
        LedgerStore.open(context).use { store ->
            val tags = mutableSetOf<String>()
            try {
                RenewalReminders.setTiming(context, ReminderTiming(LocalTime.MIDNIGHT, false))
                store.update("登记预购提醒验收权益") { state -> state.copy(subscriptions = state.subscriptions + (subscription.id to subscription),
                    payments = state.payments + (expired.id to expired) + (future.id to future)) }
                val plan = store.awaitCompiled().plans.values.single { it.subscription == LedgerId(subscription.id) }.id
                suspend fun price(value: String) {
                    val original = RecordedAmount.Known(DecimalValue(value), CurrencyCode("CNY"))
                    val prepared = requireNotNull(store.preparePlanPrice(plan, BillingPeriod(PeriodUnit.MONTH, 1), due, original, Money(value, "CNY")))
                    store.commitPrepared(prepared, null)
                }
                price("20")
                val compiled = store.awaitCompiled()
                val notices = LedgerQueries(compiled).notices(today).filter { it.subscription.value == subscription.id }
                val upcoming = notices.single { it.kind == LedgerNoticeKind.SERVICE_START }
                val increase = notices.single { it.kind == LedgerNoticeKind.PRICE_INCREASE }
                val startTag = reminderTag(compiled.facts.ledgerId.value, upcoming, 3)
                val priceTag = reminderTag(compiled.facts.ledgerId.value, increase, 3)
                tags.addAll(listOf(startTag, priceTag))
                runWorker()
                val delivered = manager.activeNotifications.flatMap { notificationCards(it.notification) }.filter { it.subscriptionId == subscription.id }
                assertEquals(setOf(upcoming.proof(compiled), increase.proof(compiled)), delivered.map { it.proof }.toSet())
                for (card in delivered) {
                    val proof = card.proof
                    assertTrue(compiled.matchesNotice(subscription.id, proof, today))
                    assertFalse(compiled.matchesNotice(subscription.id, proof.copy(ledgerId = newId()), today))
                }
                assertEquals(future.id, upcoming.fact.value)
                assertTrue(notices.none { it.kind == LedgerNoticeKind.RENEWAL })
                price("5")
                runWorker()
                assertFalse(manager.activeNotifications.any { it.tag == priceTag })
                assertTrue(manager.activeNotifications.any { it.tag == startTag })
            } finally {
                manager.activeNotifications.filter { entry ->
                    notificationCards(entry.notification).any { it.subscriptionId == subscription.id }
                }.forEach { manager.cancel(it.tag, it.id) }
                tags.forEach { manager.cancel(it, 0) }
                store.update("清理权益提醒验收记录") { it.copy(subscriptions = it.subscriptions - subscription.id,
                    payments = it.payments - expired.id - future.id) }
                RenewalReminders.setTiming(context, originalTiming)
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

    private fun notificationCards(notification: Notification): List<ReminderCard> = notification.extras.getString(EXTRA_REMINDER_TOKEN)
        ?.let { reminderNotificationBinding(context, it)?.members?.values?.toList() }.orEmpty()

    @Test fun snoozeChoicesAgreeAcrossNotificationAndAgendaAtQuietAndExpiryBoundaries() = runBlocking {
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val originalTiming = RenewalReminders.timing(context)
        val originalOptions = ReminderDevice.options(context)
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val device = UiDevice.getInstance(instrumentation)
        LedgerStore.open(context).use { store ->
            val source = store.awaitCompiled()
            val now = ZonedDateTime.now().withSecond(0).withNano(0)
            val today = LocalDate.now(source.timezone)
            val day = today.toEpochDay()
            val cutoff = today.plusDays(1).atStartOfDay(source.timezone).withZoneSameInstant(now.zone)
            val owner = Subscription(newId(), "静默时段验收", startDay = day - 20, remindDays = listOf(3))
            val service = Payment(newId(), owner.id, day - 20, day - 20, day + 2, Money("22", "CNY"))
            try {
                RenewalReminders.setTiming(context, ReminderTiming(LocalTime.MIDNIGHT, false))
                for (lastDay in listOf(false, true)) {
                    val end = if (lastDay) cutoff else now.plusHours(3)
                    val options = ReminderOptions(quiet = end > now.plusMinutes(5), quietStart = now.plusMinutes(5).toLocalTime(),
                        quietEnd = end.toLocalTime(), evening = LocalTime.MIDNIGHT)
                    ReminderDevice.updateOptions(context, options)
                    val entry = if (lastDay) service.copy(endDay = day) else service
                    store.update("登记稍后提醒验收记录") {
                        it.copy(subscriptions = it.subscriptions + (owner.id to owner), payments = it.payments + (entry.id to entry))
                    }
                    runWorker()
                    val ledger = store.awaitCompiled()
                    val pending = ReminderDevice.pendingEntries(context, ledger.facts.ledgerId.value).single { it.card.subscriptionId == owner.id }
                    if (lastDay) {
                        assertEquals(cutoff.toInstant().toEpochMilli(), pending.until)
                        val late = today.atTime(23, 45).atZone(ledger.timezone)
                        val plan = reminderPlan(ledger, late, ReminderOptions(), emptySet())
                        val due = plan.entries.single { it.card.subscriptionId == owner.id }
                        assertTrue(ReminderOptions().snoozeChoices(due.until, late).isEmpty())
                    }
                    val notification = manager.activeNotifications.single { status ->
                        notificationCards(status.notification).any { it.subscriptionId == owner.id }
                    }.notification
                    val label = if (lastDay) "本期已无可用提醒时间" else "静默时段结束后"
                    val kind = if (lastDay) "expired" else "quiet"
                    fun checkChoices(name: String) {
                        awaitText(label)
                        compose.onNodeWithText("2 小时后").assertDoesNotExist()
                        compose.onNodeWithText("今晚").assertDoesNotExist()
                        compose.onNodeWithText("30 分钟后").assertDoesNotExist()
                        if (!lastDay) compose.onNodeWithText(reminderMomentText(end)).assertExists()
                        device.waitForIdle()
                        compose.reviewCapture("$name-$kind")
                    }
                    val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    try {
                        awaitText("待处理 · 1")
                        sendFromForeground(activity, notification.actions.single { it.title.toString() == "稍后提醒" }.actionIntent)
                        checkChoices("notification")
                        compose.onNodeWithText("取消").performClick()
                        assertTrue(device.wait(Until.hasObject(By.text("待处理 · 1")), 15_000))
                        compose.onNodeWithText(label).assertDoesNotExist()
                        compose.onNodeWithText("待处理 · 1").performClick()
                        awaitText("稍后提醒")
                        compose.onNodeWithText("稍后提醒").performClick()
                        checkChoices("agenda")
                        if (lastDay) {
                            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                            compose.waitUntil(10_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isEmpty() }
                            compose.onNodeWithText("待处理 · 1").assertExists()
                        } else {
                            compose.onNodeWithText(label).performClick()
                            awaitText("已设置稍后提醒")
                            assertTrue(ReminderDevice.pending(context, ledger.facts.ledgerId.value).none { it.subscriptionId == owner.id })
                        }
                    } finally {
                        instrumentation.runOnMainSync { activity.finish() }
                        instrumentation.waitForIdleSync()
                    }
                }
            } finally {
                store.update("清理稍后提醒验收记录") {
                    it.copy(subscriptions = it.subscriptions - owner.id, payments = it.payments - service.id)
                }
                ReminderDevice.updateOptions(context, originalOptions)
                RenewalReminders.setTiming(context, originalTiming)
            }
        }
    }

    @Test fun notificationsKeepActiveEditors() = verifyNotificationEditors(parked = false)

    @Test fun notificationsKeepEditorsOnAnotherTab() {
        assumeTrue(context.resources.configuration.screenWidthDp >= 600)
        verifyNotificationEditors(parked = true)
    }

    private fun verifyNotificationEditors(parked: Boolean) = runBlocking {
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val timing = RenewalReminders.timing(context)
        LedgerStore.open(context).use { store ->
            val today = store.awaitState().businessToday()
            val owner = Subscription(newId(), "录入中的会员", startDay = today, remindDays = emptyList())
            val base = Payment(newId(), owner.id, today, today, today + 45, Money("45", "CNY"))
            val addedOwners = mutableSetOf(owner.id)
            val addedPayments = mutableSetOf(base.id)
            suspend fun issue(count: Int): Notification {
                val subs = (1..count).map { Subscription(newId(), "提醒会员 $it", startDay = today - 10, remindDays = listOf(7)) }
                val payments = subs.map { Payment(newId(), it.id, it.startDay, it.startDay, today + 3, Money("20", "CNY")) }
                val ids = subs.map { it.id }.toSet()
                val notifications = (addedOwners - owner.id)
                val records = (addedPayments - base.id)
                addedOwners.addAll(ids)
                addedPayments.addAll(payments.map { it.id })
                store.update("登记待核对的到期事项") { state ->
                    state.copy(subscriptions = state.subscriptions - notifications + subs.associateBy { it.id },
                        payments = state.payments - records + payments.associateBy { it.id })
                }
                runWorker()
                return manager.activeNotifications.single { status ->
                    notificationCards(status.notification).map { it.subscriptionId }.toSet() == ids
                }.notification
            }
            try {
                RenewalReminders.setTiming(context, ReminderTiming(LocalTime.MIDNIGHT, false))
                store.update("登记通知编辑验收会员") {
                    it.copy(subscriptions = it.subscriptions + (owner.id to owner), payments = it.payments + (base.id to base))
                }
                val fields = listOf("订阅名称" to "DecemberDraft", "本次实付（可留空）" to "37.51", "联合会员名称" to "CinemaDraft")
                for ((index, field) in fields.withIndex()) {
                    val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    try {
                        if (index == 0 && !parked) awaitText("查看概览") else compose.openLibrary()
                        when (index) {
                            0 -> compose.onNodeWithContentDescription("新建订阅").performClick()
                            1 -> {
                                val row = hasText(owner.name) and hasClickAction()
                                compose.onNodeWithTag("subscription-directory").performScrollToNode(row)
                                compose.onNode(row).performClick()
                                awaitText("记一笔")
                                compose.onNodeWithText("记一笔").performScrollTo().performClick()
                            }
                            2 -> {
                                compose.onNode(hasText("联合会员") and hasClickAction()).performClick()
                                compose.onNode(createBundleAction).performClick()
                            }
                        }
                        val (label, input) = field
                        awaitText(label)
                        val editor = hasText(label) and hasSetTextAction()
                        compose.onNode(editor).performScrollTo().performTextReplacement(input)
                        val filled = editor and hasText(input)
                        compose.onNode(filled).assertExists()
                        val link = "https://example.com/control?access_token=sample-test-value"
                        val note = "测试口令 token=sample-test-value"
                        if (index == 0) {
                            compose.onNodeWithText("字段模板").performScrollTo().performClick()
                            compose.onNodeWithText("域名").performClick()
                            awaitText("管理链接")
                            compose.onNodeWithText("管理链接").performScrollTo().performTextReplacement(link)
                            compose.onNodeWithText("更多信息").performScrollTo().performClick()
                            compose.onNodeWithText("备注（可留空）").performScrollTo().performTextReplacement(note)
                            compose.onNode(hasSetTextAction() and hasText(link)).assertExists()
                            compose.onNode(hasSetTextAction() and hasText(note)).assertExists()
                            compose.onNode(editor).performScrollTo()
                        }
                        compose.reviewCapture("draft-$index-input")
                        for (count in 1..2) {
                            if (parked) {
                                compose.onNode(hasText("报表") and hasClickAction()).performClick()
                                awaitText("按月")
                            }
                            val notice = issue(count)
                            sendFromForeground(activity, requireNotNull(notice.contentIntent))
                            if (count == 1) {
                                awaitText("提醒会员 1")
                                awaitDetailEditor()
                            } else {
                                awaitText("待处理 · 2")
                                awaitText("稍后提醒")
                            }
                            val name = "draft-$index-$count"
                            compose.reviewCapture("$name-notice")
                            compose.onNodeWithContentDescription("返回").performClick()
                            if (parked) {
                                awaitText("按月")
                                compose.onNode(hasText("订阅") and hasClickAction()).performClick()
                            }
                            awaitText(label)
                            compose.onNode(editor).performScrollTo()
                            compose.reviewCapture("$name-restored")
                            compose.onNode(filled).assertExists()
                            if (index == 0) {
                                compose.onNode(hasSetTextAction() and hasText(link)).assertExists()
                                compose.onNode(hasSetTextAction() and hasText(note)).assertExists()
                            }
                        }
                        compose.onNodeWithContentDescription("返回").performClick()
                        awaitText("继续编辑")
                        compose.onNodeWithText("放弃").performClick()
                        compose.waitForIdle()
                        if (index == 0) {
                            compose.onNodeWithContentDescription("新建订阅").performClick()
                            awaitText(label)
                            compose.onNode(hasText(input)).assertDoesNotExist()
                            compose.onNodeWithText("更多信息").performScrollTo().performClick()
                            compose.onNode(hasText(note)).assertDoesNotExist()
                        }
                    } finally {
                        instrumentation.runOnMainSync { activity.finish() }
                        instrumentation.waitForIdleSync()
                    }
                }
                assertTrue(store.awaitState().subscriptions.values.none { it.name == "DecemberDraft" })
                assertTrue(store.awaitState().payments.values.none { it.subscriptionId == owner.id && it.id != base.id })
                assertTrue(store.awaitState().bundles.values.none { it.name == "CinemaDraft" })
            } finally {
                store.update("清理通知编辑验收会员") { state ->
                    state.copy(subscriptions = state.subscriptions - addedOwners, payments = state.payments - addedPayments)
                }
                RenewalReminders.setTiming(context, timing)
            }
        }
    }

    @Test fun simultaneousNoticesUseOneSummaryAndKeepRemainingNoticeVisible() = runBlocking {
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val originalTiming = RenewalReminders.timing(context)
        LedgerStore.open(context).use { store ->
            val today = store.awaitState().businessToday()
            val first = Subscription(newId(), "摘要验收甲", startDay = today - 20, mode = TrackingMode.MANUAL, remindDays = listOf(3))
            val second = Subscription(newId(), "摘要验收乙", startDay = today - 20, mode = TrackingMode.MANUAL, remindDays = listOf(3))
            val firstPayment = Payment(newId(), first.id, today - 20, today - 20, today + 2)
            val secondPayment = Payment(newId(), second.id, today - 20, today - 20, today + 2)
            val ids = setOf(first.id, second.id)
            fun notifications() = manager.activeNotifications.filter { entry ->
                notificationCards(entry.notification).any { it.subscriptionId in ids }
            }
            try {
                RenewalReminders.setTiming(context, ReminderTiming(LocalTime.MIDNIGHT, false))
                store.update("登记同时到期的摘要验收订阅") { state ->
                    state.copy(subscriptions = state.subscriptions + (first.id to first) + (second.id to second),
                        payments = state.payments + (firstPayment.id to firstPayment) + (secondPayment.id to secondPayment))
                }
                runWorker()
                val summary = notifications().single()
                val token = requireNotNull(summary.notification.extras.getString(EXTRA_REMINDER_TOKEN))
                assertEquals(36, token.length)
                assertNull(summary.notification.extras.getString(RenewalReminders.EXTRA_RENEWAL_PROOF))
                val cards = notificationCards(summary.notification)
                assertEquals(ids, cards.map { it.subscriptionId }.toSet())
                assertEquals("2 项订阅提醒", summary.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
                assertNotNull(summary.notification.contentIntent)
                assertNotNull(summary.notification.deleteIntent)
                runWorker()
                assertEquals(summary.tag, notifications().single().tag)
                assertEquals(summary.postTime, notifications().single().postTime)
                store.update("更新摘要验收订阅的到期日") { state ->
                    state.copy(payments = state.payments + (firstPayment.id to firstPayment.copy(endDay = today + 30)))
                }
                runWorker()
                val remaining = notifications().single()
                assertFalse(ReminderDevice.actNotification(context, token, ReminderAction.DISMISS))
                assertEquals(renewalTag(store.awaitCompiled().facts.ledgerId.value, second.id, today + 2, 3), remaining.tag)
                assertEquals(summary.notification.`when`, remaining.notification.`when`)
                assertEquals("摘要验收乙 将在 2 天后到期", remaining.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
                assertEquals(listOf("登记续费", "稍后提醒", "本期不再提醒"), remaining.notification.actions.map { it.title.toString() })
                val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                try {
                    sendFromForeground(activity, remaining.notification.actions[1].actionIntent)
                    awaitText("稍后提醒")
                    awaitText("30 分钟后")
                    awaitText("2 小时后")
                    if (ReminderDevice.options(context).snoozeChoice(ReminderAction.TONIGHT) != null) awaitText("今晚")
                    else assertTrue(compose.onAllNodesWithText("今晚").fetchSemanticsNodes().isEmpty())
                    compose.onNodeWithText("30 分钟后").performClick()
                    withTimeout(10_000) { while (notifications().isNotEmpty()) delay(100) }
                    runWorker()
                    assertTrue(notifications().isEmpty())
                } finally {
                    instrumentation.runOnMainSync { activity.finish() }
                    instrumentation.waitForIdleSync()
                }
            } finally {
                notifications().forEach { manager.cancel(it.tag, it.id) }
                store.update("清理摘要验收订阅") { state ->
                    state.copy(subscriptions = state.subscriptions - first.id - second.id,
                        payments = state.payments - firstPayment.id - secondPayment.id)
                }
                RenewalReminders.setTiming(context, originalTiming)
            }
        }
    }

    @Test fun overduePendingAmountNotifiesOnceUntilTheOriginalPaymentIsCorrected() = runBlocking {
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val originalTiming = RenewalReminders.timing(context)
        LedgerStore.open(context).use { store ->
            val today = store.awaitState().businessToday()
            val subscription = Subscription(newId(), "补录提醒验收", startDay = today - 20, remindDays = emptyList())
            val payment = Payment(newId(), subscription.id, today - 20, today - 20, today + 10, cashIssue = CashIssue.Pending(today - 10))
            var tag: String? = null
            try {
                RenewalReminders.setTiming(context, ReminderTiming(LocalTime.MIDNIGHT, false))
                store.update("登记逾期待补录付款") { it.copy(subscriptions = it.subscriptions + (subscription.id to subscription), payments = it.payments + (payment.id to payment)) }
                val ledger = store.awaitCompiled()
                val notice = LedgerQueries(ledger).notices(today).single { it.subscription.value == subscription.id && it.kind == LedgerNoticeKind.CASH_PENDING }
                tag = reminderTag(ledger.facts.ledgerId.value, notice, 0)
                runWorker()
                val first = manager.activeNotifications.single { it.tag == tag }
                assertEquals(listOf("补录金额", "稍后提醒", "本期不再提醒"), first.notification.actions.map { it.title.toString() })
                val proof = Json.decodeFromString<ReminderProof>(requireNotNull(first.notification.extras.getString(RenewalReminders.EXTRA_RENEWAL_PROOF)))
                assertTrue(ledger.matchesNotice(subscription.id, proof, today))
                runWorker()
                assertEquals(first.postTime, manager.activeNotifications.single { it.tag == tag }.postTime)
                val actual = CashDraft(payment.paidDay!!, RecordedAmount.Known(DecimalValue("0"), CurrencyCode("CNY")), Money("0", "CNY"))
                val prepared = requireNotNull(store.prepareCommand("确认实付金额", ledger.facts.head!!.value, LedgerCommand.CorrectCash(LedgerId(subscription.id), notice.fact, actual)))
                store.commitPrepared(prepared, null)
                runWorker()
                assertFalse(manager.activeNotifications.any { it.tag == tag })
                assertFalse(store.awaitCompiled().matchesNotice(subscription.id, proof, today))
            } finally {
                tag?.let { manager.cancel(it, 0) }
                store.update("清理补录提醒验收记录") { it.copy(subscriptions = it.subscriptions - subscription.id, payments = it.payments - payment.id) }
                RenewalReminders.setTiming(context, originalTiming)
            }
        }
    }

    @Test fun summaryTokenRecordsOpenAndDismissForEveryCurrentMember() = runBlocking {
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val originalTiming = RenewalReminders.timing(context)
        LedgerStore.open(context).use { store ->
            val today = store.awaitState().businessToday()
            val subscriptions = (1..3).map { Subscription(newId(), "批量操作验收 $it", startDay = today - 20,
                mode = TrackingMode.MANUAL, remindDays = listOf(3)) }
            val ids = subscriptions.map { it.id }.toSet()
            val payments = subscriptions.map { Payment(newId(), it.id, today - 20, today - 20, today + 2) }
            fun notifications() = manager.activeNotifications.filter { entry ->
                notificationCards(entry.notification).any { it.subscriptionId in ids }
            }
            try {
                RenewalReminders.setTiming(context, ReminderTiming(LocalTime.MIDNIGHT, false))
                store.update("登记批量操作验收账本") { state ->
                    state.copy(subscriptions = state.subscriptions + subscriptions.associateBy { it.id },
                        payments = state.payments + payments.associateBy { it.id })
                }
                runWorker()
                val first = notifications().single().notification
                val firstToken = requireNotNull(first.extras.getString(EXTRA_REMINDER_TOKEN))
                assertEquals(ids, notificationCards(first).map { it.subscriptionId }.toSet())
                val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                try {
                    sendFromForeground(activity, requireNotNull(first.contentIntent))
                    awaitText("待处理 · ${ids.size}")
                } finally {
                    instrumentation.runOnMainSync { activity.finish() }
                    instrumentation.waitForIdleSync()
                }
                assertFalse(ReminderDevice.actNotification(context, firstToken, ReminderAction.OPEN))
                runWorker()
                assertTrue(notifications().isEmpty())

                store.update("登记不同续费日期的批量操作验收账本") { state ->
                    state.copy(payments = state.payments + payments.map { it.copy(endDay = today + 3) }.associateBy { it.id })
                }
                runWorker()
                val second = notifications().single().notification
                val secondToken = requireNotNull(second.extras.getString(EXTRA_REMINDER_TOKEN))
                assertNotEquals(firstToken, secondToken)
                assertFalse(ReminderDevice.actNotification(context, firstToken, ReminderAction.DISMISS))
                assertTrue(ReminderDevice.actNotification(context, secondToken, ReminderAction.DISMISS))
                assertFalse(ReminderDevice.actNotification(context, secondToken, ReminderAction.DISMISS))
                runWorker()
                assertTrue(notifications().isEmpty())
            } finally {
                notifications().forEach { manager.cancel(it.tag, it.id) }
                store.update("清理批量操作验收账本") { state ->
                    state.copy(subscriptions = state.subscriptions - ids, payments = state.payments - payments.map { it.id }.toSet())
                }
                RenewalReminders.setTiming(context, originalTiming)
            }
        }
    }
}
