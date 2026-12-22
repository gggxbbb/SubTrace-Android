package icu.gxb.subtrace.data

import icu.gxb.subtrace.crypto.backupage.Backupage
import icu.gxb.subtrace.data.eventlog.JournalLimits
import icu.gxb.subtrace.platform.newId
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

internal class BackupPassphraseRequired : IllegalArgumentException("请输入加密备份口令")

/** 使用 age 标准实现处理口令加密文件，所有明文与密文临时文件保存在应用私有目录。 */
internal object AgeBackupFiles {
    const val MEDIA_TYPE = "application/octet-stream"
    private val header = "age-encryption.org/v1\n".encodeToByteArray()
    private const val ciphertextLimit = JournalLimits.FILE_BYTES + 1024 * 1024

    fun isEncrypted(input: BufferedInputStream): Boolean {
        input.mark(header.size)
        return try { header.all { input.read() == (it.toInt() and 0xff) } }
        finally { input.reset() }
    }

    fun encrypt(source: File, passphrase: String, scratch: File): File {
        require(passphrase.isNotEmpty()) { "备份口令不能为空" }
        val encrypted = File(scratch, "${newId()}.age")
        val verification = File(scratch, "${newId()}.jsonl")
        try {
            Backupage.encryptFile(source.absolutePath, encrypted.absolutePath, passphrase, JournalLimits.FILE_BYTES)
            Backupage.decryptFile(encrypted.absolutePath, verification.absolutePath, passphrase, JournalLimits.FILE_BYTES)
            if (BackupDocuments.proof(source) != BackupDocuments.proof(verification)) throw BackupVerificationException()
            return encrypted
        } catch (error: Exception) {
            encrypted.delete()
            if (error is BackupVerificationException) throw error
            throw IOException("无法生成加密备份", error)
        } finally {
            verification.delete()
        }
    }

    fun decrypt(input: BufferedInputStream, passphrase: String?, scratch: File): File {
        if (passphrase.isNullOrEmpty()) throw BackupPassphraseRequired()
        require(scratch.isDirectory || scratch.mkdirs()) { "无法创建备份验证目录" }
        val encrypted = File(scratch, "${newId()}.age")
        val output = File(scratch, "${newId()}.jsonl")
        try {
            FileOutputStream(encrypted).use { sink ->
                val buffer = ByteArray(64 * 1024)
                var size = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    size += count
                    require(size <= ciphertextLimit) { "加密备份超出容量限制" }
                    sink.write(buffer, 0, count)
                }
                sink.fd.sync()
            }
            try {
                Backupage.decryptFile(encrypted.absolutePath, output.absolutePath, passphrase, JournalLimits.FILE_BYTES)
            } catch (error: Exception) {
                output.delete()
                throw IOException("无法解密备份，请检查口令与文件完整性", error)
            }
            return output
        } finally {
            encrypted.delete()
        }
    }
}
