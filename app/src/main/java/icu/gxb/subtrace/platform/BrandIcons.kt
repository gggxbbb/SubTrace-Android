package icu.gxb.subtrace.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import com.caverock.androidsvg.SVG
import java.util.Locale

internal object BrandIcons {
    private val aliases = linkedMapOf(
        "netflix" to listOf("奈飞", "网飞"), "spotify" to listOf("声田"),
        "applemusic" to listOf("apple music"), "icloud" to emptyList(),
        "apple" to listOf("macbook", "iphone", "ipad", "airpods", "苹果"),
        "youtubemusic" to listOf("youtube music", "yt music"), "youtube" to listOf("油管"),
        "bilibili" to listOf("b站", "哔哩哔哩", "大会员"), "neteasecloudmusic" to listOf("netease", "网易云", "云音乐"),
        "qq" to listOf("超级会员"), "taobao" to listOf("88vip", "淘宝", "天猫"),
        "alipay" to listOf("支付宝"), "wechat" to listOf("微信"), "baidu" to listOf("百度"),
        "zhihu" to listOf("知乎", "盐选"), "sinaweibo" to listOf("weibo", "微博"),
        "claude" to emptyList(), "anthropic" to emptyList(),
        "googlegemini" to listOf("gemini", "google ai"), "googledrive" to listOf("google drive", "google one"),
        "google" to listOf("谷歌"), "github" to listOf("copilot"), "gitlab" to emptyList(),
        "jetbrains" to listOf("intellij", "webstorm", "pycharm", "goland"),
        "vercel" to emptyList(), "cloudflare" to emptyList(), "supabase" to emptyList(),
        "digitalocean" to emptyList(), "docker" to emptyList(), "tailscale" to emptyList(),
        "linear" to emptyList(), "raycast" to emptyList(), "notion" to emptyList(), "figma" to emptyList(),
        "obsidian" to emptyList(), "evernote" to listOf("印象笔记"), "1password" to emptyList(),
        "bitwarden" to emptyList(), "proton" to emptyList(), "setapp" to emptyList(),
        "dropbox" to emptyList(), "mega" to emptyList(), "discord" to listOf("nitro"),
        "telegram" to listOf("电报", "tg"), "zoom" to emptyList(), "x" to listOf("twitter", "x.com", "x premium", "grok"),
        "reddit" to emptyList(), "medium" to emptyList(), "substack" to emptyList(), "steam" to emptyList(),
        "playstation" to listOf("psn", "ps plus", "ps5"), "epicgames" to listOf("epic"),
        "twitch" to emptyList(), "crunchyroll" to emptyList(), "hbo" to listOf("max"),
        "patreon" to emptyList(), "duolingo" to listOf("多邻国"), "audible" to emptyList(),
        "strava" to emptyList(), "garmin" to listOf("佳明"),
    )
    private val images = LruCache<String, Bitmap>(64)

    fun match(name: String): String? {
        val text = name.trim().lowercase(Locale.ROOT)
        return aliases.entries.firstOrNull { (brand, keywords) ->
            (if (brand == "x") text == brand else brand in text) || keywords.any(text::contains)
        }?.key
    }

    fun image(context: Context, brand: String): Bitmap {
        images.get(brand)?.let { return it }
        val svg = context.assets.open("brands/$brand.svg").use(SVG::getFromInputStream)
        return Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also {
            svg.renderToCanvas(Canvas(it))
            images.put(brand, it)
        }
    }
}
