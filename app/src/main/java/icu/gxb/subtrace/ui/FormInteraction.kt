package icu.gxb.subtrace.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.Base64

internal val LocalFormBack = compositionLocalOf<FormBack?>(defaultFactory = { null })

internal class FormBack {
    var intercept: (() -> Boolean)? = null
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
    val guard = LocalFormBack.current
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
    private val requesters = mutableMapOf<String, BringIntoViewRequester>()
    private var pending by mutableStateOf<String?>(null)

    fun field(key: String): Modifier =
        Modifier.bringIntoViewRequester(requesters.getOrPut(key) { BringIntoViewRequester() })

    fun reveal(key: String) {
        pending = key
    }

    @Composable
    fun ScrollToError() {
        val target = pending
        LaunchedEffect(target) {
            if (target != null) {
                withFrameNanos { }
                requesters[target]?.bringIntoView()
                pending = null
            }
        }
    }
}

@Composable
internal fun rememberFormErrors(id: String): FormErrors = remember(id) { FormErrors() }
