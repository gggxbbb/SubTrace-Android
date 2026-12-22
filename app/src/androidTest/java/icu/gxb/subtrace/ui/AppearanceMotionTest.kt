package icu.gxb.subtrace.ui

import android.os.Build
import android.view.View
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.activity.ComponentActivity
import androidx.test.filters.SdkSuppress
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.data.LedgerStore
import icu.gxb.subtrace.domain.LedgerTheme
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import icu.gxb.subtrace.platform.LinkedAppAvatar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AvatarSizeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun matchedBrandsAndInitialsRespectAllThreePresentationSizes() {
        compose.setContent {
            Row {
                for (size in listOf(28, 40, 64)) {
                    for (name in listOf("Spotify", "读书会")) {
                        LinkedAppAvatar(null, Modifier.testTag("$name-$size"), fallbackText = name, size = size.dp)
                    }
                }
            }
        }
        for (size in listOf(28, 40, 64)) {
            for (name in listOf("Spotify", "读书会")) {
                compose.onNodeWithTag("$name-$size").assertWidthIsEqualTo(size.dp).assertHeightIsEqualTo(size.dp)
            }
        }
    }
}

class WallpaperPreferenceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun themeDialogReadsTheSavedChoiceAndAppliesEachSelectionImmediately() {
        val store = LedgerStore.open(compose.activity)
        val previous = runBlocking { store.awaitState().presentation.theme }
        try {
            runBlocking { store.update("测试主题") { it.copy(presentation = it.presentation.copy(theme = LedgerTheme.DARK)) } }
            openSettings()
            val theme = compose.onNode(hasText("主题") and hasClickAction())
            theme.performScrollTo().assert(hasText("深色")).assertHeightIsAtLeast(48.dp)
            val themeBounds = theme.getUnclippedBoundsInRoot()
            val reference = compose.onNode(hasText("分类管理") and hasClickAction()).getUnclippedBoundsInRoot()
            assertEquals(reference.left, themeBounds.left)
            assertEquals(reference.right, themeBounds.right)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                compose.onNode(hasText("跟随壁纸动态取色")).assertDoesNotExist()
            }

            val radio = hasAnyAncestor(isDialog()) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
            fun choose(current: String, next: String, stored: String) {
                theme.performTouchInput { click(Offset(centerX, height - 4.dp.toPx())) }
                compose.waitUntil(5_000) { compose.onAllNodes(radio).fetchSemanticsNodes().isNotEmpty() }
                compose.onAllNodes(radio).assertCountEquals(3)
                compose.onNode(radio and hasText(current)).assertIsSelected()
                compose.onNode(radio and hasText(next)).performClick()
                compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
                runBlocking { withTimeout(10_000) { store.state.first { it.presentation.theme.name == stored } } }
                compose.waitUntil(10_000) { compose.onAllNodes(hasText("主题") and hasText(next) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
                theme.assert(hasText(next))
            }
            choose("深色", "浅色", "LIGHT")
            compose.activityRule.scenario.recreate()
            awaitAppearance()
            theme.performScrollTo().assert(hasText("浅色"))
            choose("浅色", "跟随系统", "SYSTEM")
        } finally {
            runBlocking { store.update("恢复测试主题") { it.copy(presentation = it.presentation.copy(theme = previous)) } }
            store.close()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
    fun wallpaperChoiceSurvivesActivityRecreation() {
        val store = LedgerStore.open(compose.activity)
        val previous = runBlocking { store.awaitState().presentation.dynamicColors }
        try {
            runBlocking { store.update("测试动态取色") { it.copy(presentation = it.presentation.copy(dynamicColors = false)) } }
            openSettings()
            val match = hasText("跟随壁纸动态取色") and hasClickAction()
            val control = compose.onNode(match)
            control.performScrollTo().assertIsOff().assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            val switchRow = hasAnyDescendant(hasText("跟随壁纸动态取色")) and hasClickAction()
            compose.onNode(switchRow, useUnmergedTree = true).assertExists()
            compose.onAllNodes(hasAnyAncestor(switchRow) and hasClickAction(), useUnmergedTree = true).assertCountEquals(0)
            val theme = compose.onNode(hasText("主题") and hasClickAction()).getUnclippedBoundsInRoot()
            val bounds = control.getUnclippedBoundsInRoot()
            assertEquals(theme.left, bounds.left)
            assertEquals(theme.right, bounds.right)
            assertEquals(2f, (bounds.top - theme.bottom).value, 1f)

            control.performTouchInput { click(Offset(centerX, height - 4.dp.toPx())) }
            runBlocking { withTimeout(10_000) { store.state.first { it.presentation.dynamicColors } } }
            control.assertIsOn()
            compose.activityRule.scenario.recreate()
            awaitAppearance()
            control.performScrollTo().assertIsOn()
            val rtl = compose.activity.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
            control.performTouchInput {
                // 末端内边距为 16 dp，开关轨道宽 52 dp。
                val distance = 42.dp.toPx()
                click(Offset(if (rtl) distance else width - distance, centerY))
            }
            runBlocking { withTimeout(10_000) { store.state.first { !it.presentation.dynamicColors } } }
            control.assertIsOff()
        } finally {
            runBlocking { store.update("恢复测试动态取色") { it.copy(presentation = it.presentation.copy(dynamicColors = previous)) } }
            store.close()
        }
    }

    private fun openSettings() {
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("设置").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("设置").performClick()
        awaitAppearance()
    }

    private fun awaitAppearance() {
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("主题") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
    }
}
