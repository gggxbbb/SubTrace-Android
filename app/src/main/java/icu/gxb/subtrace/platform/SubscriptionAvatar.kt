package icu.gxb.subtrace.platform

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MailOutline
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import icu.gxb.subtrace.R
import icu.gxb.subtrace.domain.IconSymbol
import icu.gxb.subtrace.domain.IconTone
import icu.gxb.subtrace.domain.Subscription
import icu.gxb.subtrace.domain.SubscriptionIcon
import java.security.MessageDigest

@Composable
internal fun SubscriptionAvatar(subscription: Subscription, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    SubscriptionAvatar(subscription.icon, subscription.name, subscription.linkedPackage, modifier, size)
}

@Composable
internal fun SubscriptionAvatar(
    icon: SubscriptionIcon?, name: String, packageName: String?, modifier: Modifier = Modifier, size: Dp = 40.dp,
) {
    if (icon == null) {
        LinkedAppAvatar(packageName, modifier = modifier, fallbackText = name, size = size)
        return
    }
    val tone = when (icon) {
        is SubscriptionIcon.Brand -> icon.tone
        is SubscriptionIcon.Symbol -> icon.tone
        is SubscriptionIcon.Photo -> IconTone.NEUTRAL
    }
    val (container, ink) = tone.colors()
    Surface(modifier.size(size), shape = CircleShape, color = container, contentColor = ink) {
        Box(contentAlignment = Alignment.Center) {
            when (icon) {
                is SubscriptionIcon.Photo -> {
                    val bitmap = remember(icon) {
                        Bitmap.createBitmap(icon.pixels(), SubscriptionIcon.Photo.SIDE, SubscriptionIcon.Photo.SIDE,
                            Bitmap.Config.ARGB_8888).asImageBitmap()
                    }
                    Image(bitmap, null, Modifier.fillMaxSize())
                }
                is SubscriptionIcon.Symbol -> SymbolGlyph(icon.symbol, Modifier.size(size * 0.56f))
                is SubscriptionIcon.Brand -> {
                    val context = LocalContext.current
                    val image = remember(context, icon.brand) { BrandIcons.image(context, icon.brand.asset).asImageBitmap() }
                    Image(image, null, Modifier.size(size * 0.56f), colorFilter = ColorFilter.tint(ink))
                }
            }
        }
    }
}

@Composable
internal fun IconTone.colors(): Pair<Color, Color> = with(MaterialTheme.colorScheme) {
    when (this@colors) {
        IconTone.PRIMARY -> primaryContainer to onPrimaryContainer
        IconTone.SECONDARY -> secondaryContainer to onSecondaryContainer
        IconTone.TERTIARY -> tertiaryContainer to onTertiaryContainer
        IconTone.NEUTRAL -> surfaceContainerHighest to onSurface
    }
}

@Composable
private fun SymbolGlyph(symbol: IconSymbol, modifier: Modifier) {
    val vector = when (symbol) {
        IconSymbol.VIDEO -> Icons.Rounded.PlayArrow
        IconSymbol.TOOLS -> Icons.Rounded.Build
        IconSymbol.SHOPPING -> Icons.Rounded.ShoppingCart
        IconSymbol.HOME -> Icons.Rounded.Home
        IconSymbol.SECURITY -> Icons.Rounded.Lock
        IconSymbol.MAIL -> Icons.Rounded.MailOutline
        IconSymbol.FAVORITE -> Icons.Rounded.Favorite
        IconSymbol.PHONE -> Icons.Rounded.Phone
        IconSymbol.PLACES -> Icons.Rounded.LocationOn
        else -> null
    }
    if (vector != null) Icon(vector, null, modifier) else {
        val resource = when (symbol) {
            IconSymbol.MUSIC -> R.drawable.ic_subscription_music
            IconSymbol.GAME -> R.drawable.ic_subscription_game
            IconSymbol.CLOUD -> R.drawable.ic_subscription_cloud
            else -> error("缺少图标资源")
        }
        Icon(painterResource(resource), null, modifier)
    }
}

internal fun iconTitle(icon: SubscriptionIcon?): String = when (icon) {
    null -> "自动匹配"
    is SubscriptionIcon.Brand -> icon.brand.title
    is SubscriptionIcon.Symbol -> icon.symbol.title
    is SubscriptionIcon.Photo -> "本机图片"
}

internal fun iconDescription(icon: SubscriptionIcon?): String = when (icon) {
    is SubscriptionIcon.Brand -> "${icon.brand.title} · ${icon.tone.title}"
    is SubscriptionIcon.Symbol -> "${icon.symbol.title} · ${icon.tone.title}"
    is SubscriptionIcon.Photo -> {
        val digest = MessageDigest.getInstance("SHA-256").digest(icon.argbZlib.toByteArray(Charsets.US_ASCII))
        "本机图片 · " + digest.take(4).joinToString("") { "%02x".format(it) }
    }
    null -> "自动匹配"
}
