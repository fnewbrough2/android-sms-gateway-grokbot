package me.capcom.smsgateway.modules.gbconfig.sync

import android.net.Uri
import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.settings.KeyValueStorage
import me.capcom.smsgateway.modules.settings.get

class ConfigSyncSettings(
    private val storage: KeyValueStorage,
    private val secrets: SecretStore,
) {
    var folder: Uri?
        get() = storage.get<String>(FOLDER)?.let(Uri::parse)
        set(value) = storage.set(FOLDER, value?.toString())

    /** Encrypted, because private download links often contain a token. */
    var url: String?
        get() = secrets.get(SecretStore.CONFIG_SYNC_URL)
        set(value) = secrets.set(SecretStore.CONFIG_SYNC_URL, value)

    val hasUrl: Boolean
        get() = secrets.has(SecretStore.CONFIG_SYNC_URL)

    /** Per source, so that a folder that goes back to an older config counts as changed. */
    fun isImported(config: SyncedConfig): Boolean =
        ConfigSource.entries.any { storage.get<String>(IMPORTED + it.name) == config.sha256 }

    fun setImported(source: ConfigSource, sha256: String) = storage.set(IMPORTED + source.name, sha256)

    /** The config in the folder that the user doesn't want to be reminded of. */
    var dismissed: String?
        get() = storage.get<String>(DISMISSED)
        set(value) = storage.set(DISMISSED, value)

    /** [StandardFolder] has done its work. */
    var isFolderPrepared: Boolean
        get() = storage.get<Boolean>(FOLDER_PREPARED) ?: false
        set(value) = storage.set(FOLDER_PREPARED, value)

    companion object {
        private const val FOLDER_PREPARED = "folder_prepared"
        private const val FOLDER = "folder"
        private const val IMPORTED = "imported_"
        private const val DISMISSED = "dismissed"
    }
}
