package icu.gxb.subtrace.domain

import java.util.Base64
import kotlin.random.Random
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class SubscriptionIconTest {
    @Test
    fun subscriptionChoicesAndTransparentPixelsRoundTrip() {
        val random = Random(47)
        val pixels = IntArray(128 * 128) { random.nextInt() }
        val photo = SubscriptionIcon.Photo.fromPixels(pixels)
        val subscription = Subscription("original", "会员", startDay = 20_700L)
        for (icon in listOf(photo, SubscriptionIcon.Brand(IconBrand.BILIBILI, IconTone.TERTIARY),
            SubscriptionIcon.Symbol(IconSymbol.GAME, IconTone.NEUTRAL))) {
            val expected = subscription.copy(icon = icon, linkedPackage = "example.member")
            assertEquals(expected, Json.decodeFromString<Subscription>(Json.encodeToString(expected)))
        }
        assertArrayEquals(pixels, photo.pixels())
        assertNull(Json.decodeFromString<Subscription>("""{"id":"old","name":"订阅","startDay":20700}""").icon)
    }

    @Test
    fun corruptImagesAreRejectedBeforeTheyCanEnterAnAccount() {
        val photo = SubscriptionIcon.Photo.fromPixels(IntArray(128 * 128) { it })
        val bytes = Base64.getDecoder().decode(photo.argbZlib)
        val invalid = listOf(bytes.copyOf(bytes.size - 2), bytes + byteArrayOf(0), ByteArray(200))
        for (data in invalid) assertThrows(IllegalArgumentException::class.java) {
            SubscriptionIcon.Photo(Base64.getEncoder().encodeToString(data))
        }
        assertThrows(IllegalArgumentException::class.java) { SubscriptionIcon.Photo("x".repeat(88_001)) }
        assertThrows(IllegalArgumentException::class.java) { SubscriptionIcon.Photo.fromPixels(IntArray(127 * 128)) }
    }
}
