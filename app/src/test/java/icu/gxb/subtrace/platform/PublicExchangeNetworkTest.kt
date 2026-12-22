package icu.gxb.subtrace.platform

import icu.gxb.subtrace.domain.FxSettings
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicExchangeNetworkTest {
    @Test fun publicAddressPolicyRejectsLocalSpecialAndTransitionAddresses() {
        val restricted = listOf("0.0.0.0", "10.0.0.1", "100.64.0.1", "127.0.0.1", "169.254.169.254", "172.31.0.1",
            "192.0.0.1", "192.0.2.1", "192.168.1.1", "192.88.99.1", "198.19.0.1", "198.51.100.1", "203.0.113.1",
            "224.0.0.1", "255.255.255.255", "::", "::1", "::ffff:127.0.0.1", "fc00::1", "fe80::1", "ff02::1",
            "64:ff9b::a00:1", "2001::1", "2001:db8::1", "2002:0a00:1::", "3fff::1")
        for (address in restricted) assertFalse(address, InetAddress.getByName(address).isPublicExchangeAddress())
        for (address in listOf("1.1.1.1", "8.8.8.8", "172.217.0.1", "2606:4700:4700::1111", "2001:4860:4860::8888")) {
            assertTrue(address, InetAddress.getByName(address).isPublicExchangeAddress())
        }
    }

    @Test fun realHttpClientRejectsLoopbackAndLocalDnsResolution() {
        for (url in listOf("https://127.0.0.1/", "https://localhost/", "https://[::1]/")) {
            assertThrows(IOException::class.java) { PublicExchangeNetwork.get(url, null) }
        }
    }

    @Test fun responseLimitAppliesToDecompressedBytes() {
        fun compressed(size: Int): ByteArray = ByteArrayOutputStream().also { destination ->
            GZIPOutputStream(destination).use { it.write(ByteArray(size) { 'x'.code.toByte() }) }
        }.toByteArray()
        val limit = 256 * 1024
        GZIPInputStream(ByteArrayInputStream(compressed(limit))).use { assertEquals(limit, readExchangeBody(it).length) }
        GZIPInputStream(ByteArrayInputStream(compressed(limit + 1))).use {
            assertThrows(IllegalArgumentException::class.java) { readExchangeBody(it) }
        }
    }

    @Test fun networkSourceRejectsCredentialsAndVariableHosts() {
        for (address in listOf("http://example.com/{base}", "https://user:password@example.com/{base}",
            "https://example.com/{base}?api_key=secret-value", "https://example.com/{base}?access_key=secret-value", "https://example.com/{base}?app_id=secret-value",
            "https://example.com/{base}?%74oken=secret-value", "https://{base}.example.com/rates", "https://{token}.example.com/{base}",
            "https://example.com/{base}#fragment")) {
            assertThrows(IllegalArgumentException::class.java) { FxSettings(address).validateNetworkSource() }
        }
        FxSettings("https://example.com/rates?base={base}").validateNetworkSource()
        val credentialTemplate = FxSettings("https://example.com/rates/{token}/{base}?access_key={token}")
        credentialTemplate.validateNetworkSource()
        assertThrows(IllegalArgumentException::class.java) { credentialTemplate.requestAddress(null) }
        assertEquals("https://example.com/rates/a%2Bb%2Fc/CNY?access_key=a%2Bb%2Fc", credentialTemplate.requestAddress("a+b/c").toASCIIString())
    }
}
