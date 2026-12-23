package me.capcom.smsgateway.modules.gbconfig.sync

import me.capcom.smsgateway.modules.gbconfig.GbConfigException

sealed class SyncStatus {
    object NoFile : SyncStatus()
    object Imported : SyncStatus()

    /** @param isDismissed the user has seen it and doesn't want to import it */
    class New(val config: SyncedConfig, val isDismissed: Boolean) : SyncStatus()

    /** @param message null when the folder can't be read */
    class Failed(val message: String?) : SyncStatus()
}

/** Looks for a config that isn't on this phone yet. Never imports one, that is up to the user. */
class ConfigSync(
    private val folder: ConfigFolder,
    private val downloader: ConfigDownloader,
    private val settings: ConfigSyncSettings,
) {
    /** @return null when no folder is set */
    fun checkFolder(): SyncStatus? {
        if (settings.folder == null) return null
        return try {
            folder.read()?.let(::compare) ?: SyncStatus.NoFile
        } catch (e: Exception) {
            // Every storage app throws something else when the folder or the access is gone.
            SyncStatus.Failed(null)
        }
    }

    /** @return null when no address is set */
    fun checkUrl(): SyncStatus? {
        if (!settings.hasUrl) return null
        return try {
            val url = settings.url ?: throw GbConfigException("The address was lost, enter it again")
            compare(downloader.download(url))
        } catch (e: GbConfigException) {
            SyncStatus.Failed(e.message)
        }
    }

    /** For the time after an import. */
    fun update(status: SyncStatus?): SyncStatus? =
        if (status is SyncStatus.New) compare(status.config) else status

    private fun compare(config: SyncedConfig): SyncStatus =
        if (settings.isImported(config)) SyncStatus.Imported.also { config.wipe() }
        else SyncStatus.New(config, isDismissed = settings.dismissed == config.sha256)
}
