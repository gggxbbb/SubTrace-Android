package icu.gxb.subtrace.domain

private const val credentialLabel =
    "(?:api[ _.-]*key|app[ _.-]*key|access[ _.-]*key|subscription[ _.-]*key|client[ _.-]*secret|access[ _.-]*token|refresh[ _.-]*token|" +
        "auth[ _.-]*token|auth[ _.-]*key|secret[ _.-]*key|private[ _.-]*key|password|passwd|token|" +
        "密钥|私钥|密码|口令|令牌|访问令牌|恢复码|助记词)"

private val markedCredential = Regex(
    """(?i)(?<![\p{L}\p{N}_])$credentialLabel["']?\s*[:=：]\s*["']?([^\s'"<>{}&]+)""",
)
private val sensitiveFieldName = Regex("(?i)(?<![\\p{L}\\p{N}_])$credentialLabel(?![\\p{L}\\p{N}_])")
private val privateKey = Regex("-----BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY-----")
private val credentialUrl = Regex("""(?i)\b(?:https?://[^\s/?#@]+@|[a-z][a-z0-9+.-]*://[^\s/?#@:]+:[^\s/?#@]+@)""")
private val webUrl = Regex("""(?i)\bhttps?://[^\s<>'"]+""")
private val urlSensitiveParameter = Regex("""(?i)(?:^|&)(?:key|app[_.-]*id|auth|authorization|secret|signature|sig|x-amz-signature|credential)=([^&]+)""")
private val authorizationHeader = Regex("""(?i)\bauthorization\h*:\h*(?:bearer|basic)\h+([A-Za-z0-9._~+/=-]+)""")
private val knownCredential = Regex(
    """(?<![\w-])(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{50,}|xox[baprs]-[\w-]{15,}|""" +
        """sk_(?:test|live)_[A-Za-z0-9]{16,}|sk-(?:proj-)?[\w-]{24,}|eyJ[\w-]+\.eyJ[\w-]+\.[\w-]{8,})(?![\w-])""",
)
private val placeholders = setOf("none", "null", "example", "placeholder", "redacted", "无", "已隐藏")

internal fun containsSuspectedCredential(text: String, fieldName: String = ""): Boolean {
    val value = text.trim()
    if (value.isEmpty()) return false
    if (privateKey.containsMatchIn(value) || credentialUrl.containsMatchIn(value) || knownCredential.containsMatchIn(value)) return true
    if (markedCredential.findAll(value).any { looksLikeCredentialValue(it.groupValues[1]) } ||
        authorizationHeader.findAll(value).any { looksLikeCredentialValue(it.groupValues[1]) }) return true
    if (webUrl.findAll(value).any { url ->
            val query = url.value.substringBefore('#').substringAfter('?', "")
            urlSensitiveParameter.findAll(query).any { looksLikeCredentialValue(it.groupValues[1]) }
        }) return true
    return isSensitiveFieldName(fieldName) && looksLikeCredentialValue(value)
}

internal fun isSensitiveFieldName(name: String): Boolean = sensitiveFieldName.containsMatchIn(name)

internal fun looksLikeCredentialValue(value: String): Boolean =
    value.any(Char::isLetterOrDigit) && value.lowercase() !in placeholders &&
        !value.startsWith('<') && !value.startsWith('{')
