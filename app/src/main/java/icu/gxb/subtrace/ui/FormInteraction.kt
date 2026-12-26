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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import icu.gxb.subtrace.domain.containsSuspectedCredential
import icu.gxb.subtrace.platform.newId
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.first
import java.security.MessageDigest
import java.util.Base64

internal val LocalFormActions = compositionLocalOf<FormActions?>(defaultFactory = { null })
internal val LocalEditorDraft = compositionLocalOf<EditorDraft?> { null }
internal val LocalCredentialNotice = compositionLocalOf<() -> Unit> { {} }
internal const val CREDENTIAL_NOTICE = "账本和导出备份均未额外加密。请勿保存密码、私钥、API 密钥或恢复码。"

internal fun credentialFieldWarning(value: String, label: String): String? =
    "疑似含有敏感信息".takeIf { containsSuspectedCredential(value, label) }

/** 跟随当前编辑页留在内存中。系统保存的页面状态仅包含公开字段和字段标识。 */
internal class EditorDraft {
    private val privateValues = mutableMapOf<Pair<String, String>, String>()

    fun forSavedState(key: Pair<String, String>, value: String?, label: String = ""): String? {
        if (value != null && containsSuspectedCredential(value, label)) {
            privateValues[key] = value
            return null
        }
        privateValues.remove(key)
        return value
    }

    fun privateValue(key: Pair<String, String>): String? = privateValues[key]
}

@Composable
internal fun rememberEditorDraft(): EditorDraft = LocalEditorDraft.current ?: remember { EditorDraft() }

@Composable
internal fun Modifier.initialEditorFocus(enabled: Boolean): Modifier {
    if (!enabled) return this
    val requester = remember { FocusRequester() }
    var requested by rememberSaveable { mutableStateOf(false) }
    val active = LocalFormActions.current != null
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    LaunchedEffect(active, lifecycle) {
        if (!active || requested) return@LaunchedEffect
        lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
        withFrameNanos { }
        requested = true
        val accessibility = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        if (accessibility?.isTouchExplorationEnabled != true) requester.requestFocus()
    }
    return focusRequester(requester)
}

@Composable
internal fun rememberLedgerText(vararg keys: Any?, label: String = "", initial: () -> String): MutableState<String> {
    val draft = rememberEditorDraft()
    val field = "" to rememberSaveable(*keys) { newId() }
    val saver = remember(label, draft, field) {
        Saver<String, String>(save = { draft.forSavedState(field, it, label) }, restore = { it })
    }
    return rememberSaveable(*keys, stateSaver = saver) { mutableStateOf(draft.privateValue(field) ?: initial()) }
}

@Composable
internal fun rememberOptionalLedgerText(key: Any?, initial: () -> String?): MutableState<String?> {
    val draft = rememberEditorDraft()
    val field = "" to rememberSaveable(key) { newId() }
    val saver = remember(draft, field) {
        Saver<String?, List<String>>(save = { value ->
            listOfNotNull(draft.forSavedState(field, value))
        }, restore = { it.singleOrNull() ?: draft.privateValue(field) })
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
