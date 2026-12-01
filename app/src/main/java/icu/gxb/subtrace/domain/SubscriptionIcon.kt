package icu.gxb.subtrace.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Base64
import java.util.zip.DataFormatException
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater

@Serializable
enum class IconTone(val title: String) { PRIMARY("主色"), SECONDARY("辅助色"), TERTIARY("强调色"), NEUTRAL("中性色") }

@Serializable
enum class IconSymbol(val title: String) {
    MUSIC("音乐"), VIDEO("影音"), GAME("游戏"), CLOUD("云服务"), TOOLS("工具"), SHOPPING("购物"),
    HOME("家庭"), SECURITY("安全"), MAIL("邮件"), FAVORITE("收藏"), PHONE("通讯"), PLACES("出行"),
}

@Serializable
enum class IconBrand(val title: String, vararg val aliases: String) {
    NETFLIX("Netflix", "奈飞", "网飞"), SPOTIFY("Spotify", "声田"), APPLEMUSIC("Apple Music", "苹果音乐"),
    ICLOUD("iCloud"), APPLE("Apple", "macbook", "iphone", "ipad", "airpods", "苹果"),
    YOUTUBEMUSIC("YouTube Music", "yt music"), YOUTUBE("YouTube", "油管"), BILIBILI("哔哩哔哩", "b站", "大会员"),
    NETEASECLOUDMUSIC("网易云音乐", "netease", "网易云", "云音乐"), QQ("QQ", "超级会员"),
    TAOBAO("淘宝", "88vip", "天猫"), ALIPAY("支付宝"), WECHAT("微信"), BAIDU("百度"), ZHIHU("知乎", "盐选"),
    SINAWEIBO("微博", "weibo"), CLAUDE("Claude"), ANTHROPIC("Anthropic"), GOOGLEGEMINI("Google Gemini", "gemini", "google ai"),
    GOOGLEDRIVE("Google Drive", "google one"), GOOGLE("Google", "谷歌"), GITHUB("GitHub", "copilot"), GITLAB("GitLab"),
    JETBRAINS("JetBrains", "intellij", "webstorm", "pycharm", "goland"), VERCEL("Vercel"), CLOUDFLARE("Cloudflare"),
    SUPABASE("Supabase"), DIGITALOCEAN("DigitalOcean"), DOCKER("Docker"), TAILSCALE("Tailscale"), LINEAR("Linear"),
    RAYCAST("Raycast"), NOTION("Notion"), FIGMA("Figma"), OBSIDIAN("Obsidian"), EVERNOTE("Evernote", "印象笔记"),
    ONEPASSWORD("1Password"), BITWARDEN("Bitwarden"), PROTON("Proton"), SETAPP("Setapp"), DROPBOX("Dropbox"),
    MEGA("MEGA"), DISCORD("Discord", "nitro"), TELEGRAM("Telegram", "电报", "tg"), ZOOM("Zoom"),
    X("X", "twitter", "x.com", "x premium", "grok"), REDDIT("Reddit"), MEDIUM("Medium"), SUBSTACK("Substack"),
    STEAM("Steam"), PLAYSTATION("PlayStation", "psn", "ps plus", "ps5"), EPICGAMES("Epic Games", "epic"),
    TWITCH("Twitch"), CRUNCHYROLL("Crunchyroll"), HBO("HBO Max", "hbo", "max"), PATREON("Patreon"),
    DUOLINGO("Duolingo", "多邻国"), AUDIBLE("Audible"), STRAVA("Strava"), GARMIN("Garmin", "佳明");

    val asset: String get() = if (this == ONEPASSWORD) "1password" else name.lowercase()
}

@Serializable
sealed interface SubscriptionIcon {
    @Serializable @SerialName("brand")
    data class Brand(val brand: IconBrand, val tone: IconTone = IconTone.SECONDARY) : SubscriptionIcon

    @Serializable @SerialName("symbol")
    data class Symbol(val symbol: IconSymbol, val tone: IconTone = IconTone.PRIMARY) : SubscriptionIcon

    /** 128 × 128 个按行排列的大端序 ARGB 像素，使用 zlib 压缩和 Base64 编码。 */
    @Serializable @SerialName("image")
    data class Photo(val argbZlib: String) : SubscriptionIcon {
        init { pixels() }

        fun pixels(): IntArray {
            require(argbZlib.length in 1..88_000) { "图标文件大小无效" }
            val compressed = Base64.getDecoder().decode(argbZlib)
            val inflater = Inflater()
            val bytes = ByteArray(SIDE * SIDE * 4 + 1)
            try {
                inflater.setInput(compressed)
                val length = inflater.inflate(bytes)
                require(length == bytes.size - 1 && inflater.finished() && inflater.remaining == 0) { "图标像素数据无效" }
            } catch (e: DataFormatException) {
                throw IllegalArgumentException("图标压缩数据损坏", e)
            } finally {
                inflater.end()
            }
            return IntArray(SIDE * SIDE).also { ByteBuffer.wrap(bytes).asIntBuffer().get(it) }
        }

        companion object {
            const val SIDE = 128

            fun fromPixels(pixels: IntArray): Photo {
                require(pixels.size == SIDE * SIDE)
                val bytes = ByteBuffer.allocate(pixels.size * 4)
                bytes.asIntBuffer().put(pixels)
                val compressed = ByteArrayOutputStream()
                DeflaterOutputStream(compressed).use { it.write(bytes.array()) }
                return Photo(Base64.getEncoder().encodeToString(compressed.toByteArray()))
            }
        }
    }
}
