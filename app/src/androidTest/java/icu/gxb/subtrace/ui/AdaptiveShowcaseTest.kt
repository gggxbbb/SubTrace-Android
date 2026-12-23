package icu.gxb.subtrace.ui

import android.content.ContentValues
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.IconSymbol
import icu.gxb.subtrace.domain.IconTone
import icu.gxb.subtrace.domain.Money
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Reports
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionIcon
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.platform.newId
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class AdaptiveShowcaseTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun directoryNavigationDetailAndReportAtCurrentWidth() {
        val requested = InstrumentationRegistry.getArguments().getString("showcaseProfile")
        assumeTrue(requested != null)
        val profile = requireNotNull(requested)
        require(profile.matches(Regex("[A-Za-z0-9_-]{1,40}")))
        val today = BeijingCalendar.today()
        val spotify = sample("Spotify", "音乐", "18", today, 3)
        val samples = listOf(spotify, sample("iCloud+", "云存储", "6", today, 6),
            sample("GitHub Copilot", "开发工具", "72", today, 13),
            sample("Netflix", "影音", "48", today, 19),
            sample("城市读书会", "阅读", "28", today, 25, SubscriptionIcon.Symbol(IconSymbol.FAVORITE, IconTone.TERTIARY)))
        val subscriptions = samples.associate { it.first.id to it.first }
        val payments = samples.associate { it.second.id to it.second }
        LedgerStore.open(context).use { store ->
            runBlocking {
                store.update("登记个人订阅与付款") {
                    it.copy(subscriptions = it.subscriptions + subscriptions, payments = it.payments + payments)
                }
            }
            try {
                ActivityScenario.launch(MainActivity::class.java).use { activity ->
                    val directory = compose.onNodeWithTag("subscription-directory")
                    compose.waitUntil(20_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNode(hasClickAction() and hasText("近期")).performClick()
                    compose.waitUntil(20_000) { compose.onAllNodesWithText("本月已记录实付", substring = true).fetchSemanticsNodes().isNotEmpty() }
                    val dayReport = Reports.calculate(runBlocking { store.state.first() }, today, today + 1)
                    compose.onAllNodes(hasText("今日已记录摊销", substring = true) and
                        hasText(displayAmount(dayReport.totalAmortized, dayReport.baseCurrency), substring = true)).onFirst()
                        .assertIsDisplayed()
                    capture(profile, "recent")
                    compose.onNode(hasClickAction() and hasText("订阅")).performClick()
                    compose.waitUntil(15_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
                    directory.assertIsDisplayed()
                    val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
                    var widthDp = 0f
                    var compact = false
                    var rtl = false
                    activity.onActivity {
                        widthDp = it.window.decorView.width / it.resources.displayMetrics.density
                        compact = it.window.decorView.height / it.resources.displayMetrics.density < 520 ||
                            it.resources.configuration.fontScale >= 1.4f
                        rtl = it.window.decorView.layoutDirection == View.LAYOUT_DIRECTION_RTL
                    }
                    val wide = widthDp >= 600
                    if (compact) {
                        val filter = compose.onNodeWithContentDescription("筛选与排序").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                        val create = compose.onNodeWithContentDescription("新建订阅").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                        assertTrue("新建与筛选按钮必须能独立点击", !filter.overlaps(create))
                        val firstRow = compose.onAllNodesWithTag("subscription-row").onFirst()
                            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                        assertTrue("首条订阅应出现在首页内", firstRow.height > 0 && firstRow.top >= filter.bottom)
                        val first = directoryContent(runBlocking { store.awaitCompiled() }, today).rows
                            .filter { it.matches(SubscriptionFilter.ALL, today) }
                            .minWith(subscriptionOrder(SubscriptionSort.ATTENTION, true, today))
                        val inRow = hasAnyAncestor(hasTestTag("subscription-row"))
                        val title = compose.onNode(inRow and hasText(first.subscription.name), useUnmergedTree = true)
                        val viewport = compose.onRoot().getUnclippedBoundsInRoot()
                        assertTrue("首条订阅的名称应完整可见", title.getUnclippedBoundsInRoot().bottom <= viewport.bottom)
                        first.daily?.let { daily ->
                            val amount = displayAmount(daily, dayReport.baseCurrency)
                            val figure = compose.onAllNodes(inRow and hasText(amount), useUnmergedTree = true).onFirst()
                            assertTrue("首条订阅的金额应完整可见", figure.getUnclippedBoundsInRoot().bottom <= viewport.bottom)
                        }
                    }
                    val reportNav = compose.onNode(hasClickAction() and hasText("报表"))
                    val nav = reportNav.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    if (wide) assertTrue(if (rtl) nav.center.x > root.width * 0.75f else nav.center.x < root.width * 0.25f)
                    else assertTrue(nav.center.y > root.height * 0.75f)
                    if (wide && compact) {
                        val viewport = compose.onRoot().getUnclippedBoundsInRoot()
                        for (title in listOf("近期", "订阅", "报表")) {
                            val item = compose.onNode(hasClickAction() and hasText(title)).getUnclippedBoundsInRoot()
                            assertTrue("$title 导航项应完整可见", item.top >= viewport.top && item.bottom <= viewport.bottom)
                            assertTrue("$title 应保留完整触控区域", item.bottom - item.top >= 48.dp)
                        }
                    }
                    compose.onNode(hasClickAction() and hasText("订阅")).assertIsSelected()
                    capture(profile, "overview")
                    val selected = hasClickAction() and hasText(spotify.first.name)
                    directory.performScrollToNode(hasText("城市读书会"))
                    capture(profile, "directory")
                    directory.performScrollToNode(selected)
                    compose.onNode(selected).performClick()
                    compose.waitUntil(15_000) { compose.onAllNodesWithText("记一笔").fetchSemanticsNodes().isNotEmpty() }
                    val detail = compose.onNodeWithText("记一笔").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    compose.onAllNodesWithText("${dateText(requireNotNull(spotify.second.endDay))} 到期", substring = true).onFirst().assertExists()
                    if (widthDp >= 840f) {
                        val list = directory.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                        assertTrue(if (rtl) detail.center.x < list.left else detail.center.x > list.right)
                    } else compose.onNodeWithTag("subscription-directory").assertDoesNotExist()
                    capture(profile, "detail")
                    compose.onNodeWithText("记一笔").performClick()
                    compose.waitUntil(15_000) { compose.onAllNodesWithText("付款日期").fetchSemanticsNodes().isNotEmpty() }
                    capture(profile, "payment")
                    compose.onNodeWithContentDescription("返回").performClick()
                    compose.waitUntil(15_000) { compose.onAllNodesWithText("记录").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("记录").performClick()
                    capture(profile, "records")
                    if (!wide) compose.onNodeWithContentDescription("返回").performClick()
                    reportNav.performClick()
                    compose.waitUntil(15_000) { compose.onAllNodesWithText("已记录摊销").fetchSemanticsNodes().isNotEmpty() }
                    reportNav.assertIsSelected()
                    val start = LocalDate.ofEpochDay(today).withDayOfMonth(1)
                    val state = runBlocking { store.state.first() }
                    val report = Reports.calculate(state, start.toEpochDay(), today + 1)
                    val paid = displayAmount(report.totalPaid, report.baseCurrency)
                    assertTrue(report.totalPaid.signum() > 0)
                    compose.onNode(hasText("已记录实付") and hasText(paid)).assertIsDisplayed()
                    capture(profile, "report")
                }
            } finally {
                runBlocking {
                    store.update("移除展示订阅") { state ->
                        state.copy(subscriptions = state.subscriptions - subscriptions.keys, payments = state.payments - payments.keys)
                    }
                }
            }
        }
    }

    private fun sample(name: String, category: String, price: String, today: Long, daysUntilExpiry: Int,
        icon: SubscriptionIcon? = null): Pair<Subscription, Payment> {
        val end = today + daysUntilExpiry
        val amount = Money(price, "CNY")
        val sub = Subscription(newId(), name, category, startDay = end - 30, standardPrice = amount, icon = icon)
        return sub to Payment(newId(), sub.id, paidDay = today, startDay = sub.startDay, endDay = end, amount = amount)
    }

    private fun capture(profile: String, screen: String) {
        compose.waitForIdle()
        instrumentation.waitForIdleSync()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val name = "$profile-$screen.png"
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val uri = publishScreenshot(name, bitmap)
                instrumentation.addResults(Bundle().apply { putString("showcase.$profile.$screen", uri.toString()) })
            } else {
                val output = File(requireNotNull(context.getExternalFilesDir(null)), "showcase")
                check(output.isDirectory || output.mkdirs())
                File(output, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            }
        } finally {
            bitmap.recycle()
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun publishScreenshot(name: String, bitmap: Bitmap): android.net.Uri {
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/SubTraceShowcase/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(collection, values))
        var published = false
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, ready, null, null) == 1)
            published = true
            return uri
        } finally {
            if (!published) resolver.delete(uri, null, null)
        }
    }
}
