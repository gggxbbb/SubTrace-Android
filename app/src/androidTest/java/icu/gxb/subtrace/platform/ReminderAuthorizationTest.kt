package icu.gxb.subtrace.platform

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import java.util.regex.Pattern
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class ReminderAuthorizationTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun firstReminderOffersPermissionAndDenialPreservesLedger() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
        val device = UiDevice.getInstance(instrumentation)
        val previous = context.getSharedPreferences("renewal_permission", Context.MODE_PRIVATE)
        val wasAsked = previous.getBoolean("asked", false)
        val id = newId()
        val today = BeijingCalendar.today()
        val subscription = Subscription(id, "授权验证", startDay = today, remindDays = emptyList())
        val expiry = Payment(newId(), id, null, today, today + 3, onlyExpiry = true)
        LedgerStore.open(context).use { store ->
            runBlocking { store.update("添加授权验证订阅") {
                it.copy(subscriptions = it.subscriptions + (id to subscription), payments = it.payments + (expiry.id to expiry))
            } }
            try {
                previous.edit().remove("asked").commit()
                val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(RenewalReminders.EXTRA_SUBSCRIPTION_ID, id)
                ActivityScenario.launch<MainActivity>(intent).use {
                    compose.waitUntil(15_000) { compose.onAllNodesWithText("记一笔").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithContentDescription("编辑").performScrollTo().performClick()
                    compose.onNodeWithText("到期提醒").performScrollTo().performClick()
                    compose.onNodeWithText("提前 3 天").performScrollTo().performClick()
                    compose.onNodeWithText("已停用").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("保存").performClick()
                    val deny = By.res(Pattern.compile(".+:id/permission_deny_button"))
                    compose.waitUntil(20_000) { device.hasObject(deny) }
                    requireNotNull(device.findObject(deny)) { "系统未显示通知授权弹窗" }.click()
                    assertEquals(listOf(3), runBlocking { store.state.first().subscriptions.getValue(id).remindDays })
                    assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS))
                    compose.onNodeWithContentDescription("编辑").performScrollTo().performClick()
                    compose.onNodeWithText("到期提醒").performScrollTo().performClick()
                    compose.onNodeWithText("已停用").performScrollTo().assertIsDisplayed()
                }
            } finally {
                if (wasAsked) previous.edit().putBoolean("asked", true).commit() else previous.edit().remove("asked").commit()
                runBlocking { store.update("移除授权验证订阅") {
                    it.copy(subscriptions = it.subscriptions - id, payments = it.payments - expiry.id)
                } }
            }
        }
    }
}
