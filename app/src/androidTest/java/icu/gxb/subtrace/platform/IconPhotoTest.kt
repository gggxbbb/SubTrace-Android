package icu.gxb.subtrace.platform

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import icu.gxb.subtrace.domain.IconBrand
import icu.gxb.subtrace.domain.SubscriptionIcon.Photo
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IconPhotoTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun selectedJpegUsesSquareCenterCropAndExifMirrorRotation() = runBlocking {
        val file = File.createTempFile("icon-orientation-", ".jpg", context.cacheDir)
        try {
            val width = 512
            val height = 256
            val colors = IntArray(width * height) { index ->
                when (index % width) {
                    in 128..255 -> Color.RED
                    in 256..383 -> Color.BLUE
                    else -> Color.GREEN
                }
            }
            val bitmap = Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)) }
            for ((orientation, redAtTop) in listOf(ExifInterface.ORIENTATION_ROTATE_90 to true,
                ExifInterface.ORIENTATION_TRANSVERSE to false)) {
                ExifInterface(file).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                    saveAttributes()
                }
                val pixels = readIconPhoto(context, Uri.fromFile(file)).pixels()
                val top = pixels[Photo.SIDE * 8 + 64]
                val bottom = pixels[Photo.SIDE * 120 + 64]
                assertTrue(Color.red(if (redAtTop) top else bottom) > 240)
                assertTrue(Color.blue(if (redAtTop) bottom else top) > 240)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun everyBrandHasAnOfflineGlyph() {
        val assets = requireNotNull(context.assets.list("brands")).filter { it.endsWith(".svg") }
            .map { it.removeSuffix(".svg") }.toSet()
        assertEquals(assets, IconBrand.entries.map { it.asset }.toSet())
        for (brand in IconBrand.entries) assertEquals(128, BrandIcons.image(context, brand.asset).width)
        assertEquals(IconBrand.NETEASECLOUDMUSIC.asset, BrandIcons.match("网易云音乐会员"))
    }
}
