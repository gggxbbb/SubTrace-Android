package icu.gxb.subtrace.ui

import android.os.Build
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

// Material Color Utilities · Tonal Spot · #006B60
private val light = lightColorScheme(
    primary = Color(0xFF006B60), onPrimary = Color.White,
    primaryContainer = Color(0xFF9EF2E3), onPrimaryContainer = Color(0xFF005048),
    inversePrimary = Color(0xFF82D5C7),
    secondary = Color(0xFF4A635E), onSecondary = Color.White,
    secondaryContainer = Color(0xFFCCE8E2), onSecondaryContainer = Color(0xFF334B47),
    tertiary = Color(0xFF456179), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCCE5FF), onTertiaryContainer = Color(0xFF2D4960),
    background = Color(0xFFF4FBF8), onBackground = Color(0xFF161D1B),
    surface = Color(0xFFF4FBF8), onSurface = Color(0xFF161D1B), surfaceTint = Color(0xFF006B60),
    surfaceVariant = Color(0xFFDAE5E1), onSurfaceVariant = Color(0xFF3F4946),
    inverseSurface = Color(0xFF2B3230), inverseOnSurface = Color(0xFFECF2EF),
    outline = Color(0xFF6F7976), outlineVariant = Color(0xFFBEC9C5),
    surfaceDim = Color(0xFFD5DBD9), surfaceBright = Color(0xFFF4FBF8),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFEFF5F2),
    surfaceContainer = Color(0xFFE9EFEC), surfaceContainerHigh = Color(0xFFE3EAE7),
    surfaceContainerHighest = Color(0xFFDDE4E1),
    primaryFixed = Color(0xFF9EF2E3), primaryFixedDim = Color(0xFF82D5C7),
    onPrimaryFixed = Color(0xFF00201C), onPrimaryFixedVariant = Color(0xFF005048),
    secondaryFixed = Color(0xFFCCE8E2), secondaryFixedDim = Color(0xFFB1CCC6),
    onSecondaryFixed = Color(0xFF05201C), onSecondaryFixedVariant = Color(0xFF334B47),
    tertiaryFixed = Color(0xFFCCE5FF), tertiaryFixedDim = Color(0xFFADCAE5),
    onTertiaryFixed = Color(0xFF001E31), onTertiaryFixedVariant = Color(0xFF2D4960),
)

private val dark = darkColorScheme(
    primary = Color(0xFF82D5C7), onPrimary = Color(0xFF003731),
    primaryContainer = Color(0xFF005048), onPrimaryContainer = Color(0xFF9EF2E3),
    inversePrimary = Color(0xFF006B60),
    secondary = Color(0xFFB1CCC6), onSecondary = Color(0xFF1C3531),
    secondaryContainer = Color(0xFF334B47), onSecondaryContainer = Color(0xFFCCE8E2),
    tertiary = Color(0xFFADCAE5), onTertiary = Color(0xFF143349),
    tertiaryContainer = Color(0xFF2D4960), onTertiaryContainer = Color(0xFFCCE5FF),
    background = Color(0xFF0E1513), onBackground = Color(0xFFDDE4E1),
    surface = Color(0xFF0E1513), onSurface = Color(0xFFDDE4E1), surfaceTint = Color(0xFF82D5C7),
    surfaceVariant = Color(0xFF3F4946), onSurfaceVariant = Color(0xFFBEC9C5),
    inverseSurface = Color(0xFFDDE4E1), inverseOnSurface = Color(0xFF2B3230),
    outline = Color(0xFF899390), outlineVariant = Color(0xFF3F4946),
    surfaceDim = Color(0xFF0E1513), surfaceBright = Color(0xFF343B39),
    surfaceContainerLowest = Color(0xFF090F0E), surfaceContainerLow = Color(0xFF161D1B),
    surfaceContainer = Color(0xFF1A211F), surfaceContainerHigh = Color(0xFF252B2A),
    surfaceContainerHighest = Color(0xFF303634),
    primaryFixed = light.primaryFixed, primaryFixedDim = light.primaryFixedDim,
    onPrimaryFixed = light.onPrimaryFixed, onPrimaryFixedVariant = light.onPrimaryFixedVariant,
    secondaryFixed = light.secondaryFixed, secondaryFixedDim = light.secondaryFixedDim,
    onSecondaryFixed = light.onSecondaryFixed, onSecondaryFixedVariant = light.onSecondaryFixedVariant,
    tertiaryFixed = light.tertiaryFixed, tertiaryFixedDim = light.tertiaryFixedDim,
    onTertiaryFixed = light.onTertiaryFixed, onTertiaryFixedVariant = light.onTertiaryFixedVariant,
)

@Composable
internal fun SubTraceTheme(darkTheme: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 && darkTheme -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(context)
        darkTheme -> dark
        else -> light
    }
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), content = content)
}
