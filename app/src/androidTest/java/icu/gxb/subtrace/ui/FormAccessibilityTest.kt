package icu.gxb.subtrace.ui

import android.content.Context
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasImeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import icu.gxb.subtrace.data.LedgerDatabase
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.CurrencySwitch
import icu.gxb.subtrace.domain.FxSettings
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Payment
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionStatus
import icu.gxb.subtrace.domain.money
import icu.gxb.subtrace.platform.BeijingCalendar
import icu.gxb.subtrace.platform.RenewalNotificationPermission
import icu.gxb.subtrace.platform.RenewalReminders
import icu.gxb.subtrace.platform.newId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FormAccessibilityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun invalidDateExposesTheDateLabelAndErrorTogether() {
        val day = BeijingCalendar.today()
        val error = "到期日必须晚于起始日"
        compose.setContent {
            CompactLargeText { DateField("到期日", day, error = error) {} }
        }

        val date = compose.onNode(hasText("到期日") and hasText(dateText(day)) and hasClickAction())
        date.assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, error))
        assertTouchTarget(date)
        assertTextFits(error)
    }

    @Test
    fun nextImeActionMovesFocusToTheFollowingInput() {
        compose.setContent {
            CompactLargeText {
                TextField("订阅名称", "", {})
                TextField("备注", "", {}, imeAction = ImeAction.Done)
            }
        }

        compose.onNode(hasText("订阅名称") and hasImeAction(ImeAction.Next))
            .performClick().assertIsFocused().performImeAction()
        compose.onNode(hasText("备注") and hasImeAction(ImeAction.Done))
            .assertIsFocused()
    }

    @Test
    fun categoryImeNextClosesSuggestionsAndMovesFocus() {
        compose.setContent {
            CompactLargeText {
                var category by remember { mutableStateOf("") }
                SubscriptionCategoryField(category, listOf("影音收藏")) { category = it }
                TextField("备注", "", {}, imeAction = ImeAction.Done)
            }
        }
        val category = compose.onNode(hasText("分类") and hasImeAction(ImeAction.Next))
        category.performClick().performTextReplacement("影音")
        category.assertIsFocused()
        compose.onNodeWithText("影音收藏").assertIsDisplayed()
        category.performImeAction()
        compose.onNodeWithText("影音收藏").assertDoesNotExist()
        compose.onNode(hasText("备注") and hasImeAction(ImeAction.Done)).assertIsFocused()
        category.assert(hasText("影音"))
    }

    @Test
    fun subscriptionListFitsLargeCurrencyAndKeepsSelectedStatusContrast() {
        val context = compose.activity
        val preferences = context.getSharedPreferences("subscription-list", Context.MODE_PRIVATE)
        val wasCards = preferences.getBoolean("cards", false)
        preferences.edit().putBoolean("cards", false).apply()
        val day = BeijingCalendar.today()
        val expired = Subscription(newId(), "到期订阅", startDay = day - 7)
        val active = Subscription(newId(), "外币订阅", startDay = day)
        val ledger = LedgerState(
            subscriptions = listOf(expired, active).associateBy(Subscription::id),
            fx = FxSettings(switches = listOf(CurrencySwitch("KWD", "23"))),
        )
        val payments = listOf(
            Payment(newId(), expired.id, day - 7, day - 7, day - 1),
            Payment(newId(), active.id, day, day, day + 1, ledger.money("123.456", "KWD", null)),
        ).associateBy(Payment::id)
        val schemes = listOf(false, true).flatMap { dark ->
            listOf(false, true).map { dynamic -> ledgerColorScheme(context, dark, dynamic) }
        }
        var scheme by mutableStateOf(schemes.first())
        val selected = hasText(expired.name) and hasClickAction()
        val statusText = "已到期 · ${dateText(day - 1)} · 待补金额"
        try {
            compose.setContent {
                CompactLargeText {
                    MaterialExpressiveTheme(colorScheme = scheme) {
                        SubscriptionList(ledger.copy(payments = payments), day, selectedId = expired.id, open = {})
                    }
                }
            }
            val directory = compose.onNodeWithTag("subscription-directory")
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("subscription-directory").fetchSemanticsNodes().isNotEmpty() }
            directory.performScrollToNode(hasText(active.name) and hasClickAction())
            val selectableRow = hasClickAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)
            val currencyLabel = "KWD 123.456"
            val amount = textLayout(hasText(currencyLabel) and hasAnyAncestor(selectableRow))
            val layoutDetails = "${amount.layoutInput.constraints}, ${amount.size}, " +
                "text=${amount.getLineLeft(0)}..${amount.getLineRight(0)} × ${amount.getLineBottom(0)}"
            assertEquals(layoutDetails, 1, amount.lineCount)
            assertEquals(layoutDetails, currencyLabel.length, amount.getLineEnd(0))
            assertTrue(layoutDetails, amount.getLineLeft(0) >= -1f && amount.getLineRight(0) <= amount.size.width + 1f)
            assertTrue(layoutDetails, amount.getLineTop(0) >= -1f && amount.getLineBottom(0) <= amount.size.height + 1f)
            directory.performScrollToNode(selected)
            compose.onNode(selected).assertIsSelected().assert(hasText(statusText))

            for (colors in schemes) {
                compose.runOnIdle { scheme = colors }
                val layout = textLayout(hasText(statusText))
                assertTrue(layout.layoutInput.text.spanStyles.isEmpty())
                val color = layout.layoutInput.style.color
                assertEquals(colors.onSecondaryContainer, color)
                assertTrue(ColorUtils.calculateContrast(color.toArgb(), colors.secondaryContainer.toArgb()) >= 4.5)
            }
        } finally {
            preferences.edit().putBoolean("cards", wasCards).apply()
        }
    }

    @Test
    fun dateAndNotificationControlsFitLargeTextOnCompactPhone() {
        val day = BeijingCalendar.today()
        var chosen: Long? = null
        compose.setContent {
            CompactLargeText {
                var currency by remember { mutableStateOf("USD") }
                var amount by remember { mutableStateOf("10") }
                var converted by remember { mutableStateOf("71") }
                DateField("服务开始日期", day) { chosen = it }
                RenewalNotificationPermission()
                MoneyFields("实付金额", amount, { amount = it }, currency, { currency = it }, converted, { converted = it })
            }
        }
        val date = compose.onNode(hasText("服务开始日期") and hasText(dateText(day)) and hasClickAction())
        assertTouchTarget(date)
        val notification = compose.onNode(hasText("到期通知") and hasClickAction())
        assertTouchTarget(notification)
        for (label in listOf("服务开始日期", dateText(day), "到期通知")) assertTextFits(label)
        val amount = compose.onNode(hasText("实付金额") and hasSetTextAction()).getUnclippedBoundsInRoot()
        val currency = compose.onNode(hasText("币种") and hasSetTextAction())
        val converted = compose.onNode(hasText("折算金额（CNY）") and hasSetTextAction())
        assertTrue(amount.bottom <= currency.getUnclippedBoundsInRoot().top)
        assertTrue(currency.getUnclippedBoundsInRoot().bottom <= converted.getUnclippedBoundsInRoot().top)
        date.performClick()
        compose.onNodeWithText("确定").performClick()
        compose.runOnIdle { assertEquals(day, chosen) }
        currency.performTextReplacement("JP")
        compose.onNodeWithText("JPY").assertIsDisplayed().performClick()
        compose.onNode(hasText("JPY") and hasSetTextAction()).assertIsDisplayed()
        currency.performTextReplacement("XTS")
        compose.onNode(hasText("XTS") and hasSetTextAction()).assertIsDisplayed()
        currency.performTextReplacement("CNY")
        converted.assertDoesNotExist()
    }

    @Test
    fun managementRowsRemainReadableAndArchiveTheSelectedSubscription() {
        val context = compose.activity
        val snackbar = SnackbarHostState()
        val database = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
        LedgerStore(database, newId()).use { store ->
            val day = BeijingCalendar.today()
            val subscription = Subscription(newId(), "阅读订阅", startDay = day)
            val initial = runBlocking {
                store.update("登记阅读订阅") { it.copy(subscriptions = mapOf(subscription.id to subscription)) }
                store.state.first()
            }
            compose.setContent {
                CompactLargeText {
                    val ledger by store.state.collectAsStateWithLifecycle(initial)
                    val scope = rememberCoroutineScope()
                    val actions = remember { LedgerActions(store, scope, snackbar) { RenewalReminders.scanSoon(context) } }
                    Box {
                        SubscriptionDetail(ledger, subscription.id, day, actions, {}, {}, { _, _ -> })
                        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
            for (label in listOf("取消订阅", "归档", "删除")) {
                val action = compose.onNode(hasClickAction() and hasText(label)).performScrollTo()
                assertTouchTarget(action)
                assertTextFits(label)
            }
            compose.onNodeWithText("归档").performScrollTo().performClick()
            val undo = compose.onNodeWithText("撤销")
            compose.waitUntil(10_000) { compose.onAllNodes(hasText("撤销")).fetchSemanticsNodes().isNotEmpty() }
            undo.assertIsDisplayed()
            compose.runOnIdle {
                val visuals = requireNotNull(snackbar.currentSnackbarData).visuals
                assertEquals(SnackbarDuration.Long, visuals.duration)
                assertEquals("撤销", visuals.actionLabel)
                assertTrue(visuals.withDismissAction)
            }
            compose.waitUntil(15_000) { snackbar.currentSnackbarData == null }
            compose.waitUntil(5_000) { compose.onAllNodes(hasText("撤销")).fetchSemanticsNodes().isEmpty() }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText("恢复订阅")).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(SubscriptionStatus.ARCHIVED, runBlocking { store.state.first().subscriptions.getValue(subscription.id).status })
        }
    }

    private fun textLayout(matcher: SemanticsMatcher): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(matcher and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
            useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read ->
            assertTrue(read(layouts))
        }
        return layouts.single()
    }

    private fun assertTouchTarget(node: SemanticsNodeInteraction) {
        val bounds = node.assertIsDisplayed().fetchSemanticsNode().touchBoundsInRoot
        val minimum = with(compose.density) { 48.dp.toPx() }
        assertTrue("触控范围为 ${bounds.width} × ${bounds.height} px", bounds.width >= minimum && bounds.height >= minimum)
    }

    private fun assertTextFits(label: String) {
        val text = compose.onNode(hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
            useUnmergedTree = true)
        val node = text.fetchSemanticsNode()
        text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read ->
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(read(layouts))
            assertTrue(layouts.isNotEmpty())
            for (layout in layouts) {
                val lines = (0 until layout.lineCount).joinToString { line ->
                    "${layout.getLineStart(line)}..${layout.getLineEnd(line)} " +
                        "${layout.getLineLeft(line)},${layout.getLineTop(line)}..${layout.getLineRight(line)},${layout.getLineBottom(line)} " +
                        "ellipsis=${layout.isLineEllipsized(line)}"
                }
                val details = "$label ${layout.layoutInput.constraints} density=${layout.layoutInput.density} size=${layout.size} " +
                    "paragraph=${layout.multiParagraph.width}×${layout.multiParagraph.height} " +
                    "widthOverflow=${layout.didOverflowWidth} heightOverflow=${layout.didOverflowHeight} " +
                    "node=${node.boundsInRoot} lines=$lines"
                Log.i("FormAccessibility", details)
                val bounds = node.boundsInRoot
                assertEquals(details, label, layout.layoutInput.text.text)
                assertEquals(details, label.length, layout.getLineEnd(layout.lineCount - 1))
                for (line in 0 until layout.lineCount) {
                    assertFalse(details, layout.isLineEllipsized(line))
                    assertTrue(details, layout.getLineLeft(line) >= -1f && layout.getLineRight(line) <= bounds.width + 1f)
                    assertTrue(details, layout.getLineTop(line) >= -1f && layout.getLineBottom(line) <= bounds.height + 1f)
                }
            }
        }
    }
}

@Composable
private fun CompactLargeText(content: @Composable () -> Unit) {
    val density = Density(LocalDensity.current.density, 1.45f)
    CompositionLocalProvider(LocalDensity provides density) {
        SubTraceTheme(darkTheme = false) { Column(Modifier.width(320.dp)) { content() } }
    }
}
