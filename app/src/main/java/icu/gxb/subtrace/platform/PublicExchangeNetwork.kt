package icu.gxb.subtrace.platform

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 拒绝 IANA 特殊用途、非全球单播地址，以及可能封装非公网地址的转换前缀。 */
internal fun InetAddress.isPublicExchangeAddress(): Boolean {
    if (isAnyLocalAddress || isLoopbackAddress || isLinkLocalAddress || isSiteLocalAddress || isMulticastAddress) return false
    val bytes = address.map { it.toInt() and 0xff }
    return when (this) {
        is Inet4Address -> {
            val (first, second, third) = bytes
            first in 1..223 && first !in setOf(10, 127) &&
                !(first == 100 && second in 64..127) && !(first == 169 && second == 254) &&
                !(first == 172 && second in 16..31) && !(first == 192 && second == 168) &&
                !(first == 192 && second == 0 && third in setOf(0, 2)) && !(first == 192 && second == 88 && third == 99) &&
                !(first == 198 && second in 18..19) && !(first == 198 && second == 51 && third == 100) &&
                !(first == 203 && second == 0 && third == 113)
        }
        is Inet6Address -> {
            val (first, second, third, fourth) = bytes
            first in 0x20..0x3f &&
                !(first == 0x20 && second == 0x01 && third in 0..1) &&
                !(first == 0x20 && second == 0x01 && third == 0x0d && fourth == 0xb8) &&
                !(first == 0x20 && second == 0x02) &&
                !(first == 0x3f && second == 0xff && third < 0x10)
        }
        else -> false
    }
}

private class PublicExchangeSocket : Socket(Proxy.NO_PROXY) {
    override fun connect(endpoint: SocketAddress, timeout: Int) {
        val address = (endpoint as? InetSocketAddress)?.address
        if (address?.isPublicExchangeAddress() != true) throw IOException("汇率连接目标必须是公网地址")
        super.connect(endpoint, timeout)
        if (inetAddress?.isPublicExchangeAddress() != true || inetAddress != address) {
            close()
            throw IOException("汇率实际连接地址校验失败")
        }
    }
}

private object PublicExchangeSocketFactory : SocketFactory() {
    override fun createSocket(): Socket = PublicExchangeSocket()
    override fun createSocket(host: String, port: Int): Socket = connect(InetSocketAddress(host, port))
    override fun createSocket(address: InetAddress, port: Int): Socket = connect(InetSocketAddress(address, port))
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        connect(InetSocketAddress(host, port), InetSocketAddress(localHost, localPort))
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        connect(InetSocketAddress(address, port), InetSocketAddress(localAddress, localPort))

    private fun connect(address: InetSocketAddress, local: InetSocketAddress? = null): Socket = PublicExchangeSocket().apply {
        if (local != null) bind(local)
        connect(address, 15_000)
    }
}

private const val EXCHANGE_BODY_LIMIT = 256 * 1024

internal fun readExchangeBody(input: InputStream): String {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        require(output.size() + count <= EXCHANGE_BODY_LIMIT) { "汇率响应超过 256 KiB" }
        output.write(buffer, 0, count)
    }
    return output.toString(Charsets.UTF_8.name())
}

internal object PublicExchangeNetwork {
    private val client = OkHttpClient.Builder()
        .dns { host ->
            Dns.SYSTEM.lookup(host).also { addresses ->
                if (addresses.isEmpty() || addresses.any { !it.isPublicExchangeAddress() }) {
                    throw UnknownHostException("汇率接口域名解析到受限地址")
                }
            }
        }
        .socketFactory(PublicExchangeSocketFactory)
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    fun get(url: String, token: String?): String {
        val address = requireNotNull(url.toHttpUrlOrNull()) { "汇率接口地址无效" }
        require(address.isHttps && address.username.isEmpty() && address.password.isEmpty() && address.fragment == null) { "汇率接口地址无效" }
        require(token == null || token.length <= 4096 && token.matches(Regex("[A-Za-z0-9._~+/-]+=*"))) { "汇率服务令牌格式无效" }
        val request = Request.Builder().url(address).header("Accept", "application/json").apply {
            if (token != null) header("Authorization", "Bearer $token")
        }.build()
        try {
            return client.newCall(request).execute().use { response ->
                val status = response.code
                if (status == 429 || status in 500..599) throw ExchangeTemporaryFailure(status)
                require(status in 200..299) { "汇率接口返回 HTTP $status" }
                val body = response.body
                require(body.contentLength() <= EXCHANGE_BODY_LIMIT) { "汇率响应超过 256 KiB" }
                body.byteStream().use(::readExchangeBody)
            }
        } catch (temporary: ExchangeTemporaryFailure) {
            throw temporary
        } catch (_: IOException) {
            // 原始网络异常可能带有请求 URL，用户可见状态仅保存通用原因。
            throw IOException("汇率安全连接或读取失败，请检查接口与网络")
        }
    }
}

internal class ExchangeTemporaryFailure(status: Int) : IOException("汇率服务暂时不可用（HTTP $status）")
