package icu.gxb.subtrace.ui

import android.os.Build
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.activity.ComponentActivity
import androidx.test.filters.SdkSuppress
import icu.gxb.subtrace.MainActivity
import icu.gxb.subtrace.platform.LinkedAppAvatar
import org.junit.Assert.assertEquals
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

@SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
class WallpaperPreferenceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun wallpaperChoiceSurvivesActivityRecreation() {
        compose.onNodeWithContentDescription("设置").performClick()
        val control = compose.onNodeWithText("跟随壁纸动态取色")
        fun value() = control.performScrollTo().fetchSemanticsNode().config[SemanticsProperties.ToggleableState]
        val previous = value()
        try {
            control.performClick()
            compose.activityRule.scenario.recreate()
            assertEquals(if (previous == ToggleableState.On) ToggleableState.Off else ToggleableState.On, value())
        } finally {
            if (value() != previous) control.performClick()
        }
    }
}
