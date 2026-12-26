package icu.gxb.subtrace.ui

import android.content.Context
import android.os.Build
import androidx.compose.animation.core.snap
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

// Material Color Utilities Vibrant，种子色 #006B60，浅色主容器使用柔和青绿。
private val light = lightColorScheme(
    primary = Color(0xFF006B60), onPrimary = Color.White,
    primaryContainer = Color(0xFF9EF2E5), onPrimaryContainer = Color(0xFF005048),
    inversePrimary = Color(0xFF00DEC9),
    secondary = Color(0xFF386569), onSecondary = Color.White,
    secondaryContainer = Color(0xFFBCEBEF), onSecondaryContainer = Color(0xFF1E4D51),
    tertiary = Color(0xFF216678), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFB1ECFF), onTertiaryContainer = Color(0xFF004E5E),
    error = Color(0xFFBA1A1A), onError = Color.White,
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF93000A),
    background = Color(0xFFEEFDF8), onBackground = Color(0xFF111E1C),
    surface = Color(0xFFEEFDF8), onSurface = Color(0xFF111E1C), surfaceTint = Color(0xFF006B60),
    surfaceVariant = Color(0xFFD4E7E2), onSurfaceVariant = Color(0xFF394A47),
    inverseSurface = Color(0xFF263330), inverseOnSurface = Color(0xFFE5F4F0),
    outline = Color(0xFF697B77), outlineVariant = Color(0xFFB8CAC6),
    surfaceDim = Color(0xFFCFDDD9), surfaceBright = Color(0xFFEEFDF8),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFE8F7F2),
    surfaceContainer = Color(0xFFE2F1ED), surfaceContainerHigh = Color(0xFFDDEBE7),
    surfaceContainerHighest = Color(0xFFD7E6E1),
    primaryFixed = Color(0xFF9EF2E5), primaryFixedDim = Color(0xFF82D5C8),
    onPrimaryFixed = Color(0xFF00201C), onPrimaryFixedVariant = Color(0xFF005048),
    secondaryFixed = Color(0xFFBCEBEF), secondaryFixedDim = Color(0xFFA0CFD2),
    onSecondaryFixed = Color(0xFF002022), onSecondaryFixedVariant = Color(0xFF1E4D51),
    tertiaryFixed = Color(0xFFB1ECFF), tertiaryFixedDim = Color(0xFF91D0E4),
    onTertiaryFixed = Color(0xFF001F27), onTertiaryFixedVariant = Color(0xFF004E5E),
)

private val dark = darkColorScheme(
    primary = Color(0xFF00DEC9), onPrimary = Color(0xFF003731),
    primaryContainer = Color(0xFF005048), onPrimaryContainer = Color(0xFF00FEE5),
    inversePrimary = Color(0xFF006B60),
    secondary = Color(0xFFA0CFD2), onSecondary = Color(0xFF00373A),
    secondaryContainer = Color(0xFF1E4D51), onSecondaryContainer = Color(0xFFBCEBEF),
    tertiary = Color(0xFF91D0E4), onTertiary = Color(0xFF003642),
    tertiaryContainer = Color(0xFF004E5E), onTertiaryContainer = Color(0xFFB1ECFF),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF091613), onBackground = Color(0xFFD7E6E1),
    surface = Color(0xFF091613), onSurface = Color(0xFFD7E6E1), surfaceTint = Color(0xFF00DEC9),
    surfaceVariant = Color(0xFF394A47), onSurfaceVariant = Color(0xFFB8CAC6),
    inverseSurface = Color(0xFFD7E6E1), inverseOnSurface = Color(0xFF263330),
    outline = Color(0xFF829490), outlineVariant = Color(0xFF394A47),
    surfaceDim = Color(0xFF091613), surfaceBright = Color(0xFF2F3C39),
    surfaceContainerLowest = Color(0xFF05100E), surfaceContainerLow = Color(0xFF111E1C),
    surfaceContainer = Color(0xFF152220), surfaceContainerHigh = Color(0xFF202C2A),
    surfaceContainerHighest = Color(0xFF2A3735),
    primaryFixed = light.primaryFixed, primaryFixedDim = light.primaryFixedDim,
    onPrimaryFixed = light.onPrimaryFixed, onPrimaryFixedVariant = light.onPrimaryFixedVariant,
    secondaryFixed = light.secondaryFixed, secondaryFixedDim = light.secondaryFixedDim,
    onSecondaryFixed = light.onSecondaryFixed, onSecondaryFixedVariant = light.onSecondaryFixedVariant,
    tertiaryFixed = light.tertiaryFixed, tertiaryFixedDim = light.tertiaryFixedDim,
    onTertiaryFixed = light.onTertiaryFixed, onTertiaryFixedVariant = light.onTertiaryFixedVariant,
)

private val ledgerShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp),
    largeIncreased = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(28.dp),
    extraLargeIncreased = RoundedCornerShape(32.dp), extraExtraLarge = RoundedCornerShape(48.dp),
)

private val ledgerTypography = Typography().let {
    Typography(
        displaySmall = it.displaySmallEmphasized,
        headlineSmall = it.headlineSmallEmphasized,
        titleLarge = it.titleLargeEmphasized,
        titleMedium = it.titleMediumEmphasized,
    )
}

internal fun ledgerColorScheme(context: Context, darkTheme: Boolean, dynamic: Boolean): ColorScheme = when {
    Build.VERSION.SDK_INT >= 31 && dynamic && darkTheme -> dynamicDarkColorScheme(context)
    Build.VERSION.SDK_INT >= 31 && dynamic -> dynamicLightColorScheme(context)
    darkTheme -> dark
    else -> light
}

internal object NoMotion : MotionScheme {
    override fun <T> defaultSpatialSpec() = snap<T>()
    override fun <T> fastSpatialSpec() = snap<T>()
    override fun <T> slowSpatialSpec() = snap<T>()
    override fun <T> defaultEffectsSpec() = snap<T>()
    override fun <T> fastEffectsSpec() = snap<T>()
    override fun <T> slowEffectsSpec() = snap<T>()
}

@Composable
internal fun SubTraceTheme(darkTheme: Boolean, dynamicColors: Boolean = true, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme = ledgerColorScheme(context, darkTheme, dynamicColors)
    val scale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = if (scale == 0f) NoMotion else MotionScheme.expressive(),
        shapes = ledgerShapes, typography = ledgerTypography, content = content)
}
