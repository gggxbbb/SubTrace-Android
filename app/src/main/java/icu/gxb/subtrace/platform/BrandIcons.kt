package icu.gxb.subtrace.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.core.graphics.createBitmap
import com.caverock.androidsvg.SVG
import icu.gxb.subtrace.domain.IconBrand
import java.util.Locale

internal object BrandIcons {
    private val images = LruCache<String, Bitmap>(64)
    private val keywords = IconBrand.entries.flatMap { brand ->
        (listOf(brand.asset, brand.title) + brand.aliases).distinct().map { it.lowercase(Locale.ROOT) to brand }
    }.sortedByDescending { it.first.length }

    fun match(name: String): String? {
        val text = name.trim().lowercase(Locale.ROOT)
        return keywords.firstOrNull { (key, _) ->
            if (key == "x") text == key else key in text
        }?.second?.asset
    }

    fun image(context: Context, brand: String): Bitmap {
        images.get(brand)?.let { return it }
        val svg = context.assets.open("brands/$brand.svg").use(SVG::getFromInputStream)
        return createBitmap(128, 128).also {
            svg.renderToCanvas(Canvas(it))
            images.put(brand, it)
        }
    }
}
