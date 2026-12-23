package me.capcom.smsgateway.ui.grokbot.configsync

import android.content.Context
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.gbconfig.sync.SyncStatus

/** @return null when no folder is set */
fun ConfigSyncViewModel.State.folderText(context: Context): String? {
    val name = folderName ?: return null
    val status = when (folder) {
        null -> context.getString(R.string.sync_checking)
        is SyncStatus.Failed -> context.getString(R.string.sync_folder_unreadable)
        else -> folder.text(context)
    }
    return context.getString(R.string.sync_source, name, status)
}

/** @return null when no address is set */
fun ConfigSyncViewModel.State.urlText(context: Context): String? {
    if (!hasUrl) return null
    val status = when {
        url != null -> url.text(context)
        isSyncing -> context.getString(R.string.sync_checking)
        else -> context.getString(R.string.sync_url_waiting)
    }
    return context.getString(R.string.sync_source, context.getString(R.string.sync_url), status)
}

private fun SyncStatus.text(context: Context): String = when (this) {
    SyncStatus.NoFile -> context.getString(R.string.sync_no_file)
    SyncStatus.Imported -> context.getString(R.string.sync_imported)
    is SyncStatus.New -> context.getString(if (isDismissed) R.string.sync_dismissed else R.string.sync_new)
    is SyncStatus.Failed -> message.orEmpty()
}
