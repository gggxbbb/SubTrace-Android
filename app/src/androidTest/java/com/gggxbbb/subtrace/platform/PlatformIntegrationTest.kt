package com.gggxbbb.subtrace.platform

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.gggxbbb.subtrace.MainActivity
import com.gggxbbb.subtrace.data.LedgerStore
import com.gggxbbb.subtrace.domain.Billing
import com.gggxbbb.subtrace.domain.Payment
import com.gggxbbb.subtrace.domain.Subscription
import com.gggxbbb.subtrace.domain.TrackingMode
import com.gggxbbb.subtrace.domain.newId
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
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlatformIntegrationTest {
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
        val today = Billing.today()
        val id = newId()
        val subscription = Subscription(id = id, name = "通知验证", startDay = today - 20, mode = TrackingMode.MANUAL)
        val payment = Payment(newId(), id, today - 20, today - 20, today + 3, null)
        val tag = "subtrace://renewal/$id/${today + 3}/3"
        LedgerStore.open(context).use { store ->
            store.update("添加通知验证记录") {
                it.copy(subscriptions = it.subscriptions + (id to subscription), payments = it.payments + (payment.id to payment))
            }
            try {
                runWorker()
                val sent = manager.activeNotifications.single { it.tag == tag }.notification
                assertEquals("通知验证 将在 3 天后到期", sent.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
                assertNotNull(sent.contentIntent)
                runWorker()
                assertEquals(sent.`when`, manager.activeNotifications.single { it.tag == tag }.notification.`when`)
                store.update("更新通知验证记录") {
                    it.copy(payments = it.payments + (payment.id to payment.copy(endDay = today + 30)))
                }
                runWorker()
                assertFalse(manager.activeNotifications.any { it.tag == tag })
            } finally {
                store.update("删除通知验证记录") {
                    it.copy(subscriptions = it.subscriptions - id, payments = it.payments - payment.id)
                }
                manager.cancel(tag, 0)
            }
        }
    }

    private suspend fun runWorker() {
        val workManager = WorkManager.getInstance(context)
        val request = OneTimeWorkRequestBuilder<RenewalReminderWorker>().build()
        workManager.enqueue(request)
        val completed = withTimeout(30_000) {
            workManager.getWorkInfoByIdFlow(request.id).first { it?.state?.isFinished == true }
        }
        assertEquals(WorkInfo.State.SUCCEEDED, completed?.state)
    }
}
