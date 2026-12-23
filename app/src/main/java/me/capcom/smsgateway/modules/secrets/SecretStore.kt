package me.capcom.smsgateway.modules.secrets

import android.content.SharedPreferences
import android.util.Base64
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry

/**
 * Webhook secrets, encrypted with an Android Keystore key.
 *
 * Google deprecated `EncryptedSharedPreferences`, so this uses the Keystore directly. Values live
 * in their own preferences file: nothing that dumps or exports the app settings can reach them.
 */
class SecretStore(
    private val preferences: SharedPreferences,
    private val cipher: SecretCipher,
    private val logs: LogsService? = null,
) {
    private val _changes = MutableStateFlow(0)

    /** Emits when a secret was added or removed. The value has no meaning. */
    val changes: StateFlow<Int> = _changes

    fun get(name: String): String? {
        val stored = preferences.getString(name, null) ?: return null
        return try {
            String(
                cipher.decrypt(Base64.decode(stored, Base64.NO_WRAP), name.toByteArray()),
                Charsets.UTF_8
            )
        } catch (e: Exception) {
            // The Keystore key is gone or the entry was damaged. The secret can't be recovered.
            logs?.insert(
                LogEntry.Priority.ERROR,
                "secrets",
                "A stored secret can't be decrypted, enter it again",
                mapOf("name" to name, "error" to e.javaClass.simpleName)
            )
            null
        }
    }

    fun set(name: String, value: String?) {
        if (value.isNullOrEmpty()) {
            remove(name)
            return
        }
        setAll(mapOf(name to value.toByteArray(Charsets.UTF_8)))
    }

    /** Stores all or none. The caller has to wipe the values. */
    fun setAll(values: Map<String, ByteArray>) {
        if (values.isEmpty()) return
        val encrypted = values.mapValues { (name, value) ->
            Base64.encodeToString(cipher.encrypt(value, name.toByteArray()), Base64.NO_WRAP)
        }
        preferences.edit(commit = true) {
            encrypted.forEach { (name, value) -> putString(name, value) }
        }
        changed()
    }

    fun has(name: String): Boolean = preferences.contains(name)

    fun remove(name: String) {
        preferences.edit(commit = true) { remove(name) }
        changed()
    }

    fun retainWithPrefix(prefix: String, names: Set<String>) {
        val stale = preferences.all.keys.filter { it.startsWith(prefix) && it !in names }
        if (stale.isEmpty()) return
        preferences.edit(commit = true) { stale.forEach(::remove) }
        changed()
    }

    private fun changed() = _changes.update { it + 1 }

    companion object {
        const val PREFERENCES_FILE = "secrets"

        const val DEFAULT_WEBHOOK = "webhook.default"
        const val CONFIG_SYNC_URL = "config.sync_url"
        const val WEBHOOK_PREFIX = "webhook.id."
        const val TARGET_PREFIX = "target."

        fun webhook(id: String) = WEBHOOK_PREFIX + id
        fun target(id: String) = TARGET_PREFIX + id
    }
}
