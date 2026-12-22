package icu.gxb.subtrace.platform

import kotlinx.serialization.Serializable

@Serializable
internal data class ProtectedBackupPassphrase(val ledgerId: String, val id: String, val iv: String, val ciphertext: String)

/** 密钥为当前安装的 Android Keystore 密钥，口令密文绑定账本身份。 */
internal object BackupPassphrases {
    private val vault = DeviceSecretVault("subtrace-automatic-backup-passphrase-v1-")

    fun protect(ledgerId: String, passphrase: String): ProtectedBackupPassphrase {
        require(passphrase.isNotEmpty()) { "备份口令不能为空" }
        val protected = vault.protect(ledgerId, passphrase)
        return ProtectedBackupPassphrase(ledgerId, protected.id, protected.iv, protected.ciphertext)
    }

    fun reveal(protected: ProtectedBackupPassphrase, ledgerId: String): String {
        require(protected.ledgerId == ledgerId) { "请为当前账本设置备份口令" }
        return vault.reveal(ledgerId, ProtectedDeviceValue(protected.id, protected.iv, protected.ciphertext))
    }

    fun forget(protected: ProtectedBackupPassphrase) = vault.forget(protected.id)
}
