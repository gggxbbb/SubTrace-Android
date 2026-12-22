package icu.gxb.subtrace.ui

import android.content.Context
import android.content.SharedPreferences

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import icu.gxb.subtrace.data.eventlog.RepositoryState
import icu.gxb.subtrace.domain.DEFAULT_EXCHANGE_SOURCE
import icu.gxb.subtrace.domain.LedgerState
import icu.gxb.subtrace.domain.Rate
import icu.gxb.subtrace.domain.currencyCode
import icu.gxb.subtrace.domain.originalCurrencyCode
import icu.gxb.subtrace.domain.plain
import icu.gxb.subtrace.domain.positiveExchange
import icu.gxb.subtrace.domain.switchBase
import icu.gxb.subtrace.platform.ExchangeUpdates
import icu.gxb.subtrace.platform.ExchangeAuthorization
import icu.gxb.subtrace.platform.ExchangeSourceIdentity
import icu.gxb.subtrace.platform.exchangeSourceIdentity
import icu.gxb.subtrace.platform.sourceIdentity
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun ExchangeSettings(state: LedgerState, actions: LedgerActions) {
    val context = LocalContext.current
    var page by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var authorizingRate by rememberSaveable { mutableStateOf(false) }
    val rates = remember(state.rates) { state.rates.values.sortedBy(Rate::currency) }
    val hasAutomatic = rates.any(Rate::automatic)
    val usesDefaultSource = state.fx.apiTemplate == DEFAULT_EXCHANGE_SOURCE
    val repository by actions.store.repositoryStatus.collectAsStateWithLifecycle()
    val source = (repository as? RepositoryState.Ready)?.ledger?.exchangeSourceIdentity(state.fx.apiTemplate)
    val grant by ExchangeAuthorization.state(context).collectAsStateWithLifecycle()
    val authorized = source != null && grant?.source == source
    PreferenceSection("币种与汇率") {
        val count = rates.size + 4
        SettingsAction("账本主币种", 0, count, value = state.fx.baseCurrency) { page = "base" }
        SettingsAction("汇率接口", 1, count, value = if (usesDefaultSource) "默认" else "自定义") { page = "source" }
        SettingsAction("联网授权", 2, count, value = if (authorized) "已授权" else "未授权") { page = "authorization" }
        rates.forEachIndexed { index, rate ->
            val method = if (rate.automatic) "自动" else "手动"
            val quote = state.fx.display(rate.toBase.toBigDecimal()).plain()
            SettingsAction(rate.currency, index + 3, count, summary = "1 ${rate.currency} = $quote ${state.fx.baseCurrency} · $method") {
                code = rate.currency
                page = "rate"
            }
        }
        SettingsAction("添加汇率", count - 1, count) { code = ""; page = "rate" }
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hasAutomatic && authorized) TextButton(enabled = !actions.busy, onClick = {
                actions.run { actions.tell(ExchangeUpdates.refresh(actions.store, context).message) }
            }) { Text("立即刷新自动汇率") }
            if (usesDefaultSource) {
                val uriHandler = LocalUriHandler.current
                TextButton(onClick = { uriHandler.openUri("https://www.exchangerate-api.com") }) { Text("汇率来源 · ExchangeRate-API") }
            }
        }
        if (hasAutomatic && authorized) LastExchangeUpdate(state, source)
    }
    when (page) {
        "base" -> BaseCurrencyDialog(state, actions) { page = "" }
        "source" -> SourceDialog(state, actions) { page = "" }
        "authorization" -> if (source != null) ExchangeAuthorizationDialog(state, source, authorized, grant != null, grant?.token != null, actions) { page = "" }
        "rate" -> {
            QuoteDialog(state, state.rates[code], actions, authorized, dismiss = { page = "" }, delete = { page = "delete" },
                openAuthorization = { authorizingRate = true })
            if (authorizingRate && source != null) ExchangeAuthorizationDialog(state, source, authorized, grant != null, grant?.token != null, actions) {
                authorizingRate = false
            }
        }
        "delete" -> ConfirmDialog("删除汇率", "删除 $code 的录入汇率。已登记的金额会保留。", "删除", { page = "" }, destructive = true) {
            actions.update("删除 $code 汇率", done = { page = "" }) { it.copy(rates = it.rates - code) }
        }
    }
}

@Composable
private fun LastExchangeUpdate(state: LedgerState, source: ExchangeSourceIdentity) {
    val prefs = LocalContext.current.getSharedPreferences(ExchangeUpdates.STATUS, Context.MODE_PRIVATE)
    val fx = state.fx
    fun message(): String? {
        if (prefs.getString("source", null) != source.binding || prefs.getString("base", null) != fx.baseCurrency) return null
        val last = prefs.getString("message", null) ?: return null
        val time = Instant.ofEpochMilli(prefs.getLong("time", 0)).atZone(state.businessSettings.zone)
        return "${time.format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))} · $last"
    }
    var last by remember(prefs, source, fx, state.businessSettings) { mutableStateOf(message()) }
    DisposableEffect(prefs, source, fx, state.businessSettings) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> last = message() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    last?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
private fun FxInput(label: String, value: String, edit: (String) -> Unit, error: String? = null,
                    type: KeyboardType = KeyboardType.Text, enabled: Boolean = true) {
    TextField(label, value, edit, keyboard = type, enabled = enabled, error = error)
}

@Composable
private fun BaseCurrencyDialog(state: LedgerState, actions: LedgerActions, dismiss: () -> Unit) {
    val openedFx = rememberDialogValue(state.fx)
    var code by rememberSaveable { mutableStateOf("") }
    var rate by rememberSaveable { mutableStateOf("") }
    var confirming by rememberSaveable { mutableStateOf(false) }
    val old = openedFx.baseCurrency
    val codeError = when {
        code == old -> "请选择其他主币种"
        code.isNotEmpty() && runCatching { currencyCode(code) }.isFailure -> "请输入有效的三位币种代码"
        else -> null
    }
    val input = rate.toBigDecimalOrNull()
    val rateError = if (rate.isNotBlank() && runCatching { positiveExchange(rate) }.isFailure) "请输入有效的正汇率" else null
    val valid = code.isNotBlank() && rate.isNotBlank() && codeError == null && rateError == null
    val example = state.payments.values.firstNotNullOfOrNull { it.amount } ?: state.bundles.values.firstOrNull()?.total
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (confirming) "确认切换主币种" else "切换主币种") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (confirming) {
                    Text("1 $code = $rate $old")
                    if (example != null) {
                        val before = openedFx.display(example.base.toBigDecimal())
                        val after = before.divide(requireNotNull(input), icu.gxb.subtrace.domain.currencyFractionDigits(code), java.math.RoundingMode.HALF_UP)
                        Text("这笔记录在报表中将从 ${before.plain()} $old 换算为 ${after.plain()} $code。")
                    }
                    Text("历史报表按此汇率换算，每笔记录保留原币和录入时的折算金额。")
                } else {
                    FxInput("新主币种", code, {
                        code = it.trim().uppercase(Locale.ROOT)
                        rate = state.rates[code]?.let { quote -> state.fx.display(quote.toBase.toBigDecimal()).plain() }.orEmpty()
                    }, codeError)
                    FxInput("1 ${code.ifBlank { "新币" }} 折合多少 $old", rate, { rate = it }, rateError, KeyboardType.Decimal)
                }
            }
        }, confirmButton = { TextButton(enabled = valid && !actions.busy, onClick = {
            if (!confirming) confirming = true
            else actions.update("主币种从 $old 切换为 $code", done = dismiss) { current ->
                require(current.fx == openedFx) { "主币设置已经变更，请重新预览" }
                current.switchBase(code, rate)
            }
        }) { Text(if (confirming) "确认切换" else "预览") } },
        dismissButton = { TextButton(onClick = { if (confirming) confirming = false else dismiss() }) { Text(if (confirming) "返回" else "取消") } })
}

@Composable
private fun SourceDialog(state: LedgerState, actions: LedgerActions, dismiss: () -> Unit) {
    var url by rememberLedgerText { state.fx.apiTemplate }
    val next = state.fx.copy(apiTemplate = url.trim())
    val error = runCatching { next.validateNetworkSource() }.exceptionOrNull()?.message
    AlertDialog(onDismissRequest = dismiss, title = { Text("汇率接口") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FxInput("接口地址", url, { url = it }, error, KeyboardType.Uri)
            Text("{base} 会替换为主币种代码；如接口需要在地址中提供密钥，可使用 {token}。接口需返回 base 或 base_code 和 rates 对象。")
        }
    }, confirmButton = { TextButton(enabled = error == null && !actions.busy, onClick = {
        actions.update("设置汇率接口", done = dismiss) { current -> current.copy(fx = current.fx.copy(apiTemplate = url.trim())) }
    }) { Text("保存") } }, dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}

@Composable
private fun ExchangeAuthorizationDialog(state: LedgerState, source: ExchangeSourceIdentity, authorized: Boolean, hasGrant: Boolean, hasToken: Boolean,
    actions: LedgerActions, dismiss: () -> Unit) {
    val context = LocalContext.current
    var token by remember { mutableStateOf("") }
    val tokenInUrl = "{token}" in state.fx.apiTemplate
    val address = remember(state.fx) { runCatching {
        state.fx.validateNetworkSource()
        state.fx.networkHost()
    }.getOrNull() }
    AlertDialog(onDismissRequest = { if (!actions.busy) dismiss() }, title = { Text("汇率联网授权") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (address == null) Text("请先设置不含凭据的有效 HTTPS 汇率接口。")
            else {
                Text("授权向 $address 发送主币种代码以获取汇率，自动刷新时每日发送请求。")
                if (authorized && hasToken) Text("已保存本机令牌。重新授权时可以更换或清除令牌。")
                OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), label = { Text(if (tokenInUrl) "接口令牌" else "Bearer 令牌（可留空）") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(), enabled = !actions.busy)
            }
            if (hasGrant) TextButton(enabled = !actions.busy, onClick = {
                actions.run { ExchangeAuthorization.revoke(context); dismiss() }
            }) { Text("撤销授权") }
        }
    }, confirmButton = { TextButton(enabled = address != null && !actions.busy && (!tokenInUrl || token.isNotBlank()), onClick = {
        val value = token.takeIf(String::isNotEmpty)
        token = ""
        actions.run {
            val request = actions.store.currencyRequest()
            require(request.sourceIdentity() == source) { "汇率接口已变更，请重新授权" }
            ExchangeAuthorization.authorize(context, request, value)
            dismiss()
        }
    }) { Text(if (authorized) "重新授权" else "授权联网") } }, dismissButton = { TextButton(enabled = !actions.busy, onClick = dismiss) { Text("取消") } })
}

@Composable
private fun QuoteDialog(state: LedgerState, existing: Rate?, actions: LedgerActions, authorized: Boolean, dismiss: () -> Unit, delete: () -> Unit,
    openAuthorization: () -> Unit) {
    val context = LocalContext.current
    val openedFx = rememberDialogValue(state.fx)
    val openedRate = rememberDialogValue(existing)
    var code by rememberSaveable { mutableStateOf(existing?.currency.orEmpty()) }
    var input by rememberSaveable { mutableStateOf(existing?.let { state.fx.display(it.toBase.toBigDecimal()).plain() }.orEmpty()) }
    var automatic by rememberSaveable { mutableStateOf(existing?.automatic ?: false) }
    var requestError by rememberSaveable { mutableStateOf<String?>(null) }
    val codeError = when {
        code == state.fx.baseCurrency -> "主币种无需添加汇率"
        existing == null && code in state.rates -> "此币种已有汇率"
        code.isNotBlank() && runCatching { originalCurrencyCode(code) }.isFailure -> "原币代码须为三个英文字母"
        else -> null
    }
    val rateError = if (input.isNotBlank() && runCatching { positiveExchange(input) }.isFailure) "请输入有效的正汇率" else null
    val valid = code.isNotBlank() && codeError == null && rateError == null && (input.isNotBlank() || automatic && authorized)
    AlertDialog(onDismissRequest = { if (!actions.busy) dismiss() }, title = { Text(if (existing == null) "添加汇率" else "编辑汇率") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FxInput("外币代码", code, { code = it.trim().uppercase(Locale.ROOT); requestError = null }, codeError, enabled = existing == null)
            ListItem(headlineContent = { Text("每日自动刷新") }, trailingContent = { Switch(checked = automatic, onCheckedChange = null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.toggleable(automatic, role = Role.Switch) { automatic = it })
            FxInput("1 ${code.ifBlank { "外币" }} 折合多少 ${state.fx.baseCurrency}", input, { input = it; requestError = null },
                rateError ?: requestError, KeyboardType.Decimal)
            if (automatic && input.isBlank() && authorized) Text("保存时从汇率接口获取首次报价。")
            if (automatic && !authorized) TextButton(onClick = openAuthorization) { Text("授权汇率接口联网") }
            if (existing != null) TextButton(onClick = delete, enabled = !actions.busy) { Text("删除汇率") }
        }
    }, confirmButton = { TextButton(enabled = valid && !actions.busy, onClick = {
        actions.run {
            val fromMarket = input.isBlank()
            val proof = if (fromMarket) {
                try {
                    ExchangeUpdates.firstQuote(actions.store, context, code)
                } catch (error: java.io.IOException) {
                    requestError = error.message ?: "获取汇率失败"
                    return@run
                } catch (error: IllegalArgumentException) {
                    requestError = error.message ?: "汇率接口响应无效"
                    return@run
                }
            } else null
            if (proof != null) {
                require(proof.request.settings == openedFx) { "汇率设置已变更，请重新打开编辑" }
                val quote = openedFx.rate(code, proof.value, automatic, inverse = true, evidence = proof.evidence)
                val saved = ExchangeAuthorization.whileGranted(context, proof.grant) {
                    val prepared = actions.store.prepareCurrencyQuote(proof.request, code, openedRate, quote)
                    if (prepared != null) actions.store.commitPrepared(prepared) { actions.confirmCredentials(it) }
                    true
                }
                require(saved == true) { "汇率联网授权已变更，请重新获取报价" }
            } else {
                actions.commit("保存 $code 汇率") { current ->
                    require(current.fx == openedFx && current.rates[code] == openedRate) { "汇率设置已变更，请重新打开编辑" }
                    val quote = current.fx.rate(code, positiveExchange(input), automatic)
                    current.copy(rates = current.rates + (code to quote))
                }
            }
            actions.changed()
            dismiss()
        }
    }) { Text("保存") } }, dismissButton = { TextButton(enabled = !actions.busy, onClick = dismiss) { Text("取消") } })
}

@Composable
private inline fun <reified T> rememberDialogValue(value: T): T {
    val initial = rememberSaveable { Json.encodeToString(value) }
    return remember(initial) { Json.decodeFromString<T>(initial) }
}
