package icu.gxb.subtrace.data

import android.content.ContentResolver
import android.net.Uri
import icu.gxb.subtrace.data.eventlog.EventBackup
import icu.gxb.subtrace.platform.newId
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.Serializable

@Serializable
internal data class DocumentProof(val bytes: Long, val sha256: String)

@Serializable
internal data class BackupVersion(val ledgerId: String, val head: String, val commitHash: String, val proof: DocumentProof, val encrypted: Boolean = false) {
    fun filename(automatic: Boolean = false): String {
        val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val mode = if (automatic) "auto" else "backup"
        return "SubTrace-$mode-$time-${ledgerId.take(8)}-${head.take(8)}-${newId().takeLast(8)}.jsonl" + if (encrypted) ".age" else ""
    }
}

internal data class StagedBackup(val snapshot: EventBackup, val version: BackupVersion, val content: File = snapshot.file)

internal class BackupVerificationException : IOException("备份文件读回校验失败")

internal object BackupDocuments {
    fun proof(file: File): DocumentProof = file.inputStream().use { digest(it, file.length()) }

    fun verify(resolver: ContentResolver, uri: Uri, expected: DocumentProof) {
        val actual = resolver.openInputStream(uri)?.use { digest(it, expected.bytes) } ?: throw BackupVerificationException()
        if (actual != expected) throw BackupVerificationException()
    }

    fun write(resolver: ContentResolver, uri: Uri, source: File, expected: DocumentProof = proof(source)) {
        val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("无法打开所选文件")
        output.use { sink -> source.inputStream().use { it.copyTo(sink) } }
        verify(resolver, uri, expected)
    }

    private fun digest(input: InputStream, expectedSize: Long): DocumentProof {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var size = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            size += count
            if (size > expectedSize) throw BackupVerificationException()
            digest.update(buffer, 0, count)
        }
        if (size != expectedSize) throw BackupVerificationException()
        return DocumentProof(size, digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) })
    }
}
