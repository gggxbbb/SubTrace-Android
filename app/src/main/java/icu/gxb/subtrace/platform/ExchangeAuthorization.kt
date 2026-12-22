package icu.gxb.subtrace.platform

import android.content.Context
import icu.gxb.subtrace.data.CurrencyRequest
import icu.gxb.subtrace.data.eventlog.CompiledLedger
import icu.gxb.subtrace.data.eventlog.SettingSet
import icu.gxb.subtrace.data.eventlog.sha256
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class ExchangeSourceIdentity(val ledgerId: String, val version: String?, val fingerprint: String) {
    val binding: String get() = "$ledgerId/${version.orEmpty()}/$fingerprint"
}

internal fun CurrencyRequest.sourceIdentity() = ExchangeSourceIdentity(requireNotNull(datasetId), settingVersions["fx.source"],
    settings.apiTemplate.encodeToByteArray().sha256())

internal fun CompiledLedger.exchangeSourceIdentity(template: String): ExchangeSourceIdentity {
    val version = facts.activeFacts.lastOrNull { (it.payload as? SettingSet)?.key == "fx.source" }?.version?.value
    return ExchangeSourceIdentity(facts.ledgerId.value, version, template.encodeToByteArray().sha256())
}

@Serializable
internal data class ExchangeGrant(val source: ExchangeSourceIdentity, val id: String, val token: ProtectedDeviceValue? = null)

/** 联网授权和令牌只保存在当前安装中，按账本和来源版本校验。 */
internal object ExchangeAuthorization {
    private const val PREFS = "exchange-network-authorization"
    private const val GRANT = "grant"
    private val vault = DeviceSecretVault("subtrace-exchange-token-v1-")
    private val lock = Mutex()
    private var device: MutableStateFlow<ExchangeGrant?>? = null

    @Synchronized
    fun state(context: Context): StateFlow<ExchangeGrant?> = flow(context.applicationContext)

    @Synchronized
    private fun flow(context: Context): MutableStateFlow<ExchangeGrant?> {
        device?.let { return it }
        val value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(GRANT, null)
        return MutableStateFlow(value?.let { Json.decodeFromString<ExchangeGrant>(it) }).also { device = it }
    }

    private fun save(context: Context, grant: ExchangeGrant?) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        check(prefs.edit().putString(GRANT, grant?.let { Json.encodeToString(it) }).commit()) { "无法保存本机联网授权" }
        flow(context).value = grant
    }

    suspend fun authorize(context: Context, request: CurrencyRequest, token: String?) = withContext(Dispatchers.IO) {
        request.settings.validateNetworkSource()
        require(token == null || token.length <= 4096 && token.matches(Regex("[A-Za-z0-9._~+/-]+=*"))) { "汇率服务令牌格式无效" }
        require("{token}" !in request.settings.apiTemplate || !token.isNullOrEmpty()) { "请填写当前汇率接口所需的令牌" }
        val app = context.applicationContext
        lock.withLock {
            val source = request.sourceIdentity()
            val previous = flow(app).value
            val protected = try { token?.let { vault.protect(source.binding, it) } }
            catch (_: GeneralSecurityException) { throw IOException("无法在本机安全保存汇率令牌") }
            catch (_: ProviderException) { throw IOException("无法在本机安全保存汇率令牌") }
            val grant = ExchangeGrant(source, newId(), protected)
            try { save(app, grant) }
            catch (error: Exception) { protected?.let { vault.forget(it.id) }; throw error }
            previous?.token?.let { forget(it) }
        }
    }

    suspend fun revoke(context: Context) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        lock.withLock {
            val previous = flow(app).value
            save(app, null)
            previous?.token?.let { forget(it) }
        }
    }

    fun grantFor(context: Context, request: CurrencyRequest): ExchangeGrant? = state(context).value?.takeIf { it.source == request.sourceIdentity() }

    suspend fun token(context: Context, grant: ExchangeGrant): String? = withContext(Dispatchers.IO) {
        lock.withLock {
            require(flow(context.applicationContext).value == grant) { "汇率联网授权已变更" }
            grant.token?.let {
                try { vault.reveal(grant.source.binding, it) }
                catch (_: GeneralSecurityException) { throw IOException("本机汇率令牌已失效，请重新授权") }
                catch (_: IllegalStateException) { throw IOException("本机汇率令牌已失效，请重新授权") }
                catch (_: ProviderException) { throw IOException("本机汇率令牌已失效，请重新授权") }
            }
        }
    }

    suspend fun <T> whileGranted(context: Context, grant: ExchangeGrant, action: suspend () -> T): T? = lock.withLock {
        if (flow(context.applicationContext).value == grant) action() else null
    }

    private fun forget(token: ProtectedDeviceValue) {
        try { vault.forget(token.id) }
        catch (_: GeneralSecurityException) { throw IOException("本机旧汇率令牌密钥无法清理") }
        catch (_: ProviderException) { throw IOException("本机旧汇率令牌密钥无法清理") }
    }
}
