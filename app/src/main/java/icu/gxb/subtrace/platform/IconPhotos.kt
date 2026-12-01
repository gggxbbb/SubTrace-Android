package icu.gxb.subtrace.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import icu.gxb.subtrace.domain.SubscriptionIcon.Photo
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun readIconPhoto(context: Context, uri: Uri): Photo = withContext(Dispatchers.IO) {
    val document = File.createTempFile("subscription-icon-", ".image", context.cacheDir)
    try {
        val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("无法打开所选图片")
        stream.use { input ->
            document.outputStream().use { output ->
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                var count = input.read(buffer)
                while (count >= 0) {
                    total += count
                    require(total <= 32L * 1024 * 1024) { "请选择 32 MB 以内的图片" }
                    output.write(buffer, 0, count)
                    count = input.read(buffer)
                }
            }
        }
        decodeSquarePhoto(document)
    } finally {
        document.delete()
    }
}

@Suppress("DEPRECATION")
private fun decodeSquarePhoto(file: File): Photo {
    val orientation = ExifInterface(file)
    val decoder = BitmapRegionDecoder.newInstance(file.path, false) ?: throw IOException("无法解码所选图片")
    val crop = try {
        val width = decoder.width
        val height = decoder.height
        require(width.toLong() * height in 1..160_000_000L) { "请选择 1.6 亿像素以内的图片" }
        val edge = minOf(width, height)
        val left = (width - edge) / 2
        val top = (height - edge) / 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = Integer.highestOneBit((edge / Photo.SIDE).coerceAtLeast(1))
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        decoder.decodeRegion(Rect(left, top, left + edge, top + edge), options) ?: throw IOException("图像数据损坏")
    } finally {
        decoder.recycle()
    }
    val transform = Matrix().apply {
        if (orientation.isFlipped) postScale(-1f, 1f)
        postRotate(orientation.rotationDegrees.toFloat())
    }
    val oriented = Bitmap.createBitmap(crop, 0, 0, crop.width, crop.height, transform, true)
    val square = oriented.scale(Photo.SIDE, Photo.SIDE)
    val pixels = IntArray(Photo.SIDE * Photo.SIDE)
    square.getPixels(pixels, 0, Photo.SIDE, 0, 0, Photo.SIDE, Photo.SIDE)
    return Photo.fromPixels(pixels)
}
