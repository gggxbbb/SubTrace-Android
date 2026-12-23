package icu.gxb.subtrace.platform

import android.Manifest
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.TrackingMode
import java.time.ZonedDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ReminderAlarmTest {
    @Test fun deniedNotificationRemainsPendingAndPostsOnceOnPermissionRecovery() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        LedgerStore.open(context).use { store ->
            val ledger = store.awaitCompiled()
            val ledgerId = ledger.facts.ledgerId.value
            val due = java.time.LocalDate.now(ledger.timezone).toEpochDay() + 2
            val sub = Subscription(newId(), "授权恢复验收", startDay = due - 30, mode = TrackingMode.MANUAL)
            val payment = Payment(newId(), sub.id, sub.startDay, sub.startDay, due)
            val tag = renewalTag(ledgerId, sub.id, due, 3)
            try {
                store.update("登记授权恢复验收订阅") {
                    it.copy(subscriptions = it.subscriptions + (sub.id to sub), payments = it.payments + (payment.id to payment))
                }
                RenewalReminders.onForeground(context)
                assertTrue(ReminderDevice.pending(context, ledgerId).any { it.subscriptionId == sub.id })
                assertEquals("应用通知已关闭", ReminderDevice.status(context).problem)
                assertFalse(manager.activeNotifications.any { it.tag == tag })
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
                RenewalReminders.onForeground(context)
                withTimeout(5_000) { while (manager.activeNotifications.none { it.tag == tag }) delay(100) }
                val posted = manager.activeNotifications.single { it.tag == tag }.postTime
                RenewalReminders.onForeground(context)
                assertEquals(posted, manager.activeNotifications.single { it.tag == tag }.postTime)
                assertEquals(null, ReminderDevice.status(context).problem)
                val card = ReminderDevice.pending(context, ledgerId).single { it.subscriptionId == sub.id }
                assertTrue(ReminderDevice.act(context, card, ReminderAction.OPEN))
                assertFalse(manager.activeNotifications.any { it.tag == tag })
                assertTrue(ReminderDevice.pending(context, ledgerId).contains(card))
            } finally {
                store.update("移除授权恢复验收订阅") {
                    it.copy(subscriptions = it.subscriptions - sub.id, payments = it.payments - payment.id)
                }
                manager.cancel(tag, 0)
            }
        }
    }

    @Test fun exactAlarmPublishesAnImportantRenewalAndAdvancesItsPlan() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        RenewalReminders.createChannel(context)
        assumeTrue(ReminderDiagnostics.systemStatus(context).exactAlarmAllowed)
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val original = ReminderDevice.options(context)
        LedgerStore.open(context).use { store ->
            val ledger = store.awaitCompiled()
            val policy = store.awaitState().reminderPolicy
            val ledgerId = ledger.facts.ledgerId.value
            val target = ZonedDateTime.now().plusSeconds(20).withNano(0)
            val at = target.toInstant().toEpochMilli()
            val due = target.withZoneSameInstant(ledger.timezone).toLocalDate().toEpochDay() + 1
            val sub = Subscription(newId(), "重要提醒定时验收", startDay = due - 30, mode = TrackingMode.MANUAL, remindDays = listOf(0))
            val payment = Payment(newId(), sub.id, sub.startDay, sub.startDay, due)
            val tag = renewalTag(ledgerId, sub.id, due, 1)
            try {
                ReminderDevice.updateOptions(context, ReminderOptions(exact = true, evening = target.toLocalTime()))
                ReminderDevice.setImportant(context, ledgerId, sub.id, true)
                store.update("登记定时验收订阅") {
                    it.copy(subscriptions = it.subscriptions + (sub.id to sub), payments = it.payments + (payment.id to payment),
                        reminderPolicy = ReminderTiming(target.toLocalTime(), false).toPolicy())
                }
                withTimeout(15_000) { while (ReminderDevice.status(context).nextAt != at) delay(100) }
                assertFalse(manager.activeNotifications.any { it.tag == tag })
                withTimeout(45_000) { while (manager.activeNotifications.none { it.tag == tag }) delay(200) }
                val posted = manager.activeNotifications.single { it.tag == tag }.notification
                assertEquals(RenewalReminders.IMPORTANT_CHANNEL_ID, posted.channelId)
                val health = ReminderDevice.status(context)
                assertTrue(requireNotNull(health.triggeredAt) >= at)
                assertTrue(requireNotNull(health.publishedAt) >= at)
                assertTrue(requireNotNull(health.nextAt) > at)
                val card = ReminderDevice.pending(context, ledgerId).single { it.subscriptionId == sub.id }
                assertTrue(ReminderDevice.act(context, card, ReminderAction.CLOSE))
                assertFalse(manager.activeNotifications.any { it.tag == tag })
                assertFalse(ReminderDevice.act(context, card, ReminderAction.HALF_HOUR))
            } finally {
                ReminderDevice.setImportant(context, ledgerId, sub.id, false)
                ReminderDevice.updateOptions(context, original)
                store.update("移除定时验收订阅") {
                    it.copy(subscriptions = it.subscriptions - sub.id, payments = it.payments - payment.id, reminderPolicy = policy)
                }
            }
        }
        Unit
    }
}
