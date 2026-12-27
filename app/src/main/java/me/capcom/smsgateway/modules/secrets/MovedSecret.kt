package me.capcom.smsgateway.modules.secrets

import me.capcom.smsgateway.modules.settings.KeyValueStorage
import me.capcom.smsgateway.modules.settings.get

/**
 * A secret in the [SecretStore] that older versions kept as plain text under [oldKey] in the app
 * settings. It is moved when it is first used, and the plain text is only removed once the
 * encrypted copy was read back.
 *
 * On a phone with a broken Keystore the plain text stays in use, because losing a passphrase or a
 * login would be worse. Every read tries again.
 */
class MovedSecret(
    private val secrets: SecretStore,
    private val name: String,
    private val settings: KeyValueStorage,
    private val oldKey: String,
) {
    var value: String?
        get() = synchronized(secrets) {
            val plaintext = settings.get<String>(oldKey) ?: return secrets.get(name)
            if (plaintext.isEmpty() || store(plaintext)) settings.remove(oldKey)
            plaintext.ifEmpty { null }
        }
        set(value) = synchronized(secrets) {
            when {
                value.isNullOrEmpty() -> {
                    secrets.remove(name)
                    settings.remove(oldKey)
                }

                store(value) -> settings.remove(oldKey)
                else -> settings.set(oldKey, value)
            }
        }

    fun getOrCreate(create: () -> String): String = synchronized(secrets) {
        value ?: create().also { value = it }
    }

    fun move() {
        value
    }

    private fun store(value: String): Boolean = try {
        secrets.set(name, value)
        secrets.get(name) == value
    } catch (e: Exception) {
        secrets.logFailure("A secret can't be encrypted, it stays in the app settings", name, e)
        false
    }
}
