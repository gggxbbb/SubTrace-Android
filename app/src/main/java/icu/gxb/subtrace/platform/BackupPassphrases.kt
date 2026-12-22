package icu.gxb.subtrace.platform

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable

@Serializable
internal data class ProtectedBackupPassphrase(val ledgerId: String, val id: String, val iv: String, val ciphertext: String)

/** 密钥为当前安装的 Android Keystore 密钥，口令密文绑定账本身份。 */
internal object BackupPassphrases {
    private const val aliasPrefix = "subtrace-automatic-backup-passphrase-v1-"
    private const val algorithm = "AES/GCM/NoPadding"

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun newKey(id: String): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val specification = KeyGenParameterSpec.Builder(aliasPrefix + id, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(specification)
        return generator.generateKey()
    }

    fun protect(ledgerId: String, passphrase: String): ProtectedBackupPassphrase {
        require(passphrase.isNotEmpty()) { "备份口令不能为空" }
        val id = newId()
        val cipher = Cipher.getInstance(algorithm)
        try {
            cipher.init(Cipher.ENCRYPT_MODE, newKey(id))
            cipher.updateAAD("$ledgerId/$id".encodeToByteArray())
            val plain = passphrase.encodeToByteArray()
            val encoded = try { cipher.doFinal(plain) } finally { plain.fill(0) }
            return ProtectedBackupPassphrase(ledgerId, id, Base64.encodeToString(cipher.iv, Base64.NO_WRAP), Base64.encodeToString(encoded, Base64.NO_WRAP))
        } catch (error: Exception) {
            keyStore().deleteEntry(aliasPrefix + id)
            throw error
        }
    }

    fun reveal(protected: ProtectedBackupPassphrase, ledgerId: String): String {
        require(protected.ledgerId == ledgerId) { "请为当前账本设置备份口令" }
        val cipher = Cipher.getInstance(algorithm)
        val key = keyStore().getKey(aliasPrefix + protected.id, null) as? SecretKey ?: error("本机备份口令密钥已失效")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.decode(protected.iv, Base64.NO_WRAP)))
        cipher.updateAAD("$ledgerId/${protected.id}".encodeToByteArray())
        val plain = cipher.doFinal(Base64.decode(protected.ciphertext, Base64.NO_WRAP))
        return try { plain.decodeToString() } finally { plain.fill(0) }
    }

    fun forget(protected: ProtectedBackupPassphrase) = keyStore().deleteEntry(aliasPrefix + protected.id)
}
