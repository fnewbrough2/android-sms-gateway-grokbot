package me.capcom.smsgateway.modules.encryption

import me.capcom.smsgateway.modules.secrets.MovedSecret
import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.settings.Importer
import me.capcom.smsgateway.modules.settings.KeyValueStorage

class EncryptionSettings(
    storage: KeyValueStorage,
    secrets: SecretStore,
) : Importer {
    private val storedPassphrase =
        MovedSecret(secrets, SecretStore.ENCRYPTION_PASSPHRASE, storage, PASSPHRASE)

    var passphrase: String? by storedPassphrase::value

    init {
        storedPassphrase.move()
    }

    companion object {
        const val PASSPHRASE = "passphrase"
    }

    override fun import(data: Map<String, *>): Boolean {
        return data.map {
            when (it.key) {
                PASSPHRASE -> {
                    val newValue = it.value?.toString()?.ifEmpty { null }
                    val changed = passphrase != newValue
                    passphrase = newValue
                    changed
                }

                else -> false
            }
        }.any { it }
    }
}
