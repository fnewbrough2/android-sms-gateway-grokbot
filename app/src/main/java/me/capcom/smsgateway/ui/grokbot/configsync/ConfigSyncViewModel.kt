package me.capcom.smsgateway.ui.grokbot.configsync

import android.net.Uri
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigDownloader
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigFolder
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigSync
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigSyncSettings
import me.capcom.smsgateway.modules.gbconfig.sync.SyncStatus
import me.capcom.smsgateway.modules.gbconfig.sync.SyncedConfig

/** Finds configs for the Bot Directory. The review and the import are up to the import sheet. */
class ConfigSyncViewModel(
    private val folder: ConfigFolder,
    private val sync: ConfigSync,
    private val settings: ConfigSyncSettings,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    /**
     * @param folderName null when no folder is set
     * @param folder null until it was read
     * @param url null until it was fetched, which only [syncNow] does
     */
    data class State(
        val folderName: String?,
        val folder: SyncStatus? = null,
        val hasUrl: Boolean,
        val url: SyncStatus? = null,
        val isSyncing: Boolean = false,
    ) {
        val isSetUp: Boolean get() = folderName != null || hasUrl

        /** What the banner offers. */
        val news: SyncedConfig?
            get() = (folder as? SyncStatus.New)?.takeUnless { it.isDismissed }?.config

        /** After a sync, also what was dismissed before, but last. */
        val toReview: SyncedConfig?
            get() = listOfNotNull(folder as? SyncStatus.New, url as? SyncStatus.New)
                .minByOrNull { it.isDismissed }?.config
    }

    enum class SyncResult { Found, AlreadyImported, NoFile, Failed }

    private val _state = MutableLiveData(State(folder.name, hasUrl = settings.hasUrl))
    val state: LiveData<State> = _state
    private val current get() = requireNotNull(_state.value)

    private val results = Channel<SyncResult>(Channel.CONFLATED)
    val syncResults: Flow<SyncResult> = results.receiveAsFlow()

    private var job: Job? = null

    /** The address behind [State.url], another screen can change it. */
    private var fetchedUrl: String? = null

    val folderSuggestion: Uri get() = folder.suggestion()

    val url: String? get() = settings.url

    /** Reads the folder again. Doesn't use the network. */
    fun refresh() {
        if (current.isSyncing) return
        job?.cancel()
        job = viewModelScope.launch {
            val next = withContext(io) {
                State(
                    folderName = folder.name,
                    folder = sync.checkFolder(),
                    hasUrl = settings.hasUrl,
                    url = current.url.takeIf { settings.url == fetchedUrl }?.let(sync::update),
                )
            }
            show(next)
        }
    }

    fun syncNow() {
        if (current.isSyncing) return
        job?.cancel()
        show(current.copy(folder = null, url = null, isSyncing = true))
        job = viewModelScope.launch {
            val (folderStatus, urlStatus) = withContext(io) {
                fetchedUrl = settings.url
                sync.checkFolder() to sync.checkUrl()
            }
            show(State(folder.name, folderStatus, settings.hasUrl, urlStatus))
            results.send(
                when {
                    current.toReview != null -> SyncResult.Found
                    folderStatus is SyncStatus.Failed || urlStatus is SyncStatus.Failed -> SyncResult.Failed
                    folderStatus is SyncStatus.Imported || urlStatus is SyncStatus.Imported ->
                        SyncResult.AlreadyImported
                    else -> SyncResult.NoFile
                }
            )
        }
    }

    /** Hides the banner until the file changes. */
    fun dismissNews() {
        settings.dismissed = current.news?.sha256 ?: return
        show(current.copy(folder = sync.update(current.folder)))
    }

    /** @throws SecurityException when the storage app doesn't give lasting access */
    fun selectFolder(tree: Uri) {
        folder.select(tree)
        refresh()
    }

    fun forgetFolder() {
        folder.forget()
        refresh()
    }

    /**
     * @param raw blank removes the address
     * @return what is wrong with it, for the user
     */
    fun saveUrl(raw: String): String? = try {
        settings.url = raw.takeIf { it.isNotBlank() }?.let(ConfigDownloader::requireValid)
        refresh()
        null
    } catch (e: Exception) {
        // Also when the Keystore refuses.
        e.message ?: e.toString()
    }

    private fun show(next: State) {
        val kept = listOf(next.folder, next.url).mapNotNull { (it as? SyncStatus.New)?.config }
        listOf(current.folder, current.url).mapNotNull { (it as? SyncStatus.New)?.config }
            .filter { old -> kept.none { it === old } }
            .forEach { it.wipe() }
        _state.value = next
    }

    override fun onCleared() = show(State(null, hasUrl = false))
}
