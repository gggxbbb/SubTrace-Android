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
internal data class ProtectedDeviceValue(val id: String, val iv: String, val ciphertext: String)

internal class DeviceSecretVault(private val aliasPrefix: String) {
    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun protect(binding: String, secret: String): ProtectedDeviceValue {
        require(secret.isNotEmpty()) { "本机凭据不能为空" }
        val id = newId()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(aliasPrefix + id, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        try {
            cipher.init(Cipher.ENCRYPT_MODE, generator.generateKey())
            cipher.updateAAD("$binding/$id".encodeToByteArray())
            val plain = secret.encodeToByteArray()
            val encrypted = try { cipher.doFinal(plain) } finally { plain.fill(0) }
            return ProtectedDeviceValue(id, Base64.encodeToString(cipher.iv, Base64.NO_WRAP), Base64.encodeToString(encrypted, Base64.NO_WRAP))
        } catch (error: Exception) {
            forget(id)
            throw error
        }
    }

    fun reveal(binding: String, protected: ProtectedDeviceValue): String {
        val key = keyStore().getKey(aliasPrefix + protected.id, null) as? SecretKey ?: error("本机凭据密钥已失效")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.decode(protected.iv, Base64.NO_WRAP)))
        cipher.updateAAD("$binding/${protected.id}".encodeToByteArray())
        val plain = cipher.doFinal(Base64.decode(protected.ciphertext, Base64.NO_WRAP))
        return try { plain.decodeToString() } finally { plain.fill(0) }
    }

    fun forget(id: String) = keyStore().deleteEntry(aliasPrefix + id)
}
