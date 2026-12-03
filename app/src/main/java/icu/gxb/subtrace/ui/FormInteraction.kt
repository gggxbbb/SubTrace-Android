package icu.gxb.subtrace.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import icu.gxb.subtrace.domain.containsSuspectedCredential
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.Base64

internal val LocalFormActions = compositionLocalOf<FormActions?>(defaultFactory = { null })
internal val LocalCredentialNotice = compositionLocalOf<() -> Unit> { {} }
internal const val CREDENTIAL_NOTICE = "账本和导出备份均未额外加密。请勿保存密码、私钥、API 密钥或恢复码。"

internal fun credentialFieldWarning(value: String, label: String): String? =
    "疑似含有敏感信息".takeIf { containsSuspectedCredential(value, label) }

@Composable
internal fun rememberLedgerText(vararg keys: Any?, label: String = "", initial: () -> String): MutableState<String> {
    val saver = remember(label) {
        Saver<String, String>(save = { it.takeUnless { value -> containsSuspectedCredential(value, label) } }, restore = { it })
    }
    return rememberSaveable(*keys, stateSaver = saver) { mutableStateOf(initial()) }
}

@Composable
internal fun rememberOptionalLedgerText(key: Any?, initial: () -> String?): MutableState<String?> {
    val saver = remember {
        Saver<String?, List<String>>(save = { value ->
            listOfNotNull(value).takeUnless { value != null && containsSuspectedCredential(value) }
        }, restore = { it.singleOrNull() })
    }
    return rememberSaveable(key, stateSaver = saver) { mutableStateOf(initial()) }
}

internal class FormActions {
    var intercept: (() -> Boolean)? = null
    var save by mutableStateOf<(() -> Unit)?>(null)
}

@Composable
internal fun BindFormSave(onSave: () -> Unit) {
    val actions = LocalFormActions.current
    val currentSave by rememberUpdatedState(onSave)
    DisposableEffect(actions) {
        val save = { currentSave() }
        actions?.save = save
        onDispose { if (actions?.save === save) actions.save = null }
    }
}

internal fun fingerprint(text: String): String =
    Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

@Composable
internal fun GuardFormBack(id: String, busy: Boolean, back: () -> Unit, vararg values: Any?) {
    val fields = values.toList()
    val current = remember(fields) { fingerprint(Json.encodeToString(fields.map { it?.toString() })) }
    val initial = rememberSaveable(id) { current }
    val enabled = current != initial && !busy
    var confirmingDiscard by rememberSaveable(id) { mutableStateOf(false) }
    val guard = LocalFormActions.current
    val canIntercept by rememberUpdatedState(enabled)
    DisposableEffect(guard) {
        val handler = {
            if (canIntercept) confirmingDiscard = true
            canIntercept
        }
        guard?.intercept = handler
        onDispose { if (guard?.intercept === handler) guard.intercept = null }
    }
    BackHandler(enabled = enabled && guard != null) { confirmingDiscard = true }
    if (confirmingDiscard) {
        ConfirmDialog(
            "放弃未保存的更改？", "当前表单有尚未保存的内容，离开后将不会保留。", "放弃",
            dismiss = { confirmingDiscard = false }, destructive = true, dismissLabel = "继续编辑",
        ) {
            confirmingDiscard = false
            back()
        }
    }
}

internal class FormErrors {
    private class Reveal(val key: String)

    private var pending by mutableStateOf<Reveal?>(null)

    fun reveal(key: String) {
        pending = Reveal(key)
    }

    @Composable
    fun field(key: String, ready: Boolean = true): Modifier {
        val requester = remember(this, key) { BringIntoViewRequester() }
        val target = pending
        if (target?.key == key && ready) {
            LaunchedEffect(target) {
                withFrameNanos { }
                requester.bringIntoView()
                if (pending === target) pending = null
            }
        }
        return Modifier.bringIntoViewRequester(requester)
    }
}

@Composable
internal fun rememberFormErrors(id: String): FormErrors = remember(id) { FormErrors() }
