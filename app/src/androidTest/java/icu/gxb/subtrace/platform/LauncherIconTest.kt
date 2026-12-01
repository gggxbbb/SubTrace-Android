package icu.gxb.subtrace.platform

import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Build
import androidx.core.graphics.drawable.toBitmap
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherIconTest {
    @Test
    fun launcherLayersKeepTheBrandInsideTheSafeZoneAndTheNotificationPreservesItsDot() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val icon = context.packageManager.getApplicationIcon(context.applicationInfo) as AdaptiveIconDrawable
        val foreground = icon.foreground.toBitmap(108, 108)
        val monochrome = if (Build.VERSION.SDK_INT >= 33) requireNotNull(icon.monochrome).toBitmap(108, 108) else null
        var painted = 0
        for (y in 0 until 108) for (x in 0 until 108) {
            val alpha = Color.alpha(foreground.getPixel(x, y))
            if (alpha > 0) {
                painted++
                assertTrue("启动图案超出安全区域 ($x, $y)", (x - 54) * (x - 54) + (y - 54) * (y - 54) <= 33 * 33)
            }
            if (monochrome != null) assertEquals(alpha, Color.alpha(monochrome.getPixel(x, y)))
        }
        assertTrue(painted > 0)
        val small = requireNotNull(context.getDrawable(R.drawable.ic_subtrace)).toBitmap(24, 24)
        assertTrue(Color.alpha(small.getPixel(19, 5)) > 200)
        assertEquals(0, Color.alpha(small.getPixel(16, 5)))
        assertTrue(Color.alpha(small.getPixel(12, 12)) > 200)
    }
}
