package icu.gxb.subtrace.ui

import android.os.Build
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerColorContrastTest {
    @Test
    fun ledgerTextMeetsContrastInBrandAndWallpaperThemes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (dark in listOf(false, true)) {
            val brand = ledgerColorScheme(context, dark, dynamic = false)
            assertEquals(if (dark) 0xff00dec9.toInt() else 0xff006b60.toInt(), brand.primary.toArgb())
            for (dynamic in listOf(false, true)) {
                val scheme = ledgerColorScheme(context, dark, dynamic)
                if (dynamic && Build.VERSION.SDK_INT >= 31) {
                    val system = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                    assertEquals(system.primary, scheme.primary)
                    assertEquals(system.surfaceContainerHigh, scheme.surfaceContainerHigh)
                }
                with(scheme) {
                    val roles = listOf(
                        onPrimary to primary, onPrimaryContainer to primaryContainer,
                        onSecondary to secondary, onSecondaryContainer to secondaryContainer,
                        onTertiary to tertiary, onTertiaryContainer to tertiaryContainer,
                        onError to error, onErrorContainer to errorContainer,
                        onSurface to surface, onSurface to surfaceContainerLow,
                        onSurfaceVariant to surfaceContainerHigh, onSurfaceVariant to surfaceContainerHighest,
                        error to surfaceContainerLow, primary to surfaceContainerLow,
                    )
                    for ((foreground, background) in roles) {
                        val ratio = ColorUtils.calculateContrast(foreground.toArgb(), background.toArgb())
                        assertTrue("dark=$dark dynamic=$dynamic $foreground / $background = $ratio", ratio >= 4.5)
                    }
                }
            }
        }
    }
}
