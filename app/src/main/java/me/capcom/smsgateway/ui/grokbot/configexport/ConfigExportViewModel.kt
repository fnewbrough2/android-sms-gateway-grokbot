package me.capcom.smsgateway.ui.grokbot.configexport

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.gbconfig.GbConfigException
import me.capcom.smsgateway.modules.gbconfig.GbConfigWriter
import java.io.FileNotFoundException

/**
 * Makes a config, then writes it where the user says. Only the finished file waits here while the
 * user picks a place, so the keys and the passphrase are gone by then.
 */
class ConfigExportViewModel(
    private val context: Context,
    private val writer: GbConfigWriter,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    sealed class Event {
        data class PickPlace(val fileName: String) : Event()
        data class Saved(val isEncrypted: Boolean) : Event()
        data class Failed(val message: String) : Event()
    }

    private class Export(val content: ByteArray, val isEncrypted: Boolean)

    private val _isWorking = MutableLiveData(false)
    val isWorking: LiveData<Boolean> = _isWorking

    private val _events = Channel<Event>(Channel.UNLIMITED)
    val events: Flow<Event> = _events.receiveAsFlow()

    private var export: Export? = null

    /** @param passphrase is wiped. Null writes a readable file without keys. */
    fun prepare(passphrase: CharArray?) {
        if (_isWorking.value == true) {
            passphrase?.fill('\u0000')
            return
        }
        work(onEnd = { passphrase?.fill('\u0000') }) {
            val content = if (passphrase == null) writer.writePlain() else writer.writeEncrypted(passphrase)
            export = Export(content, passphrase != null)
            Event.PickPlace(if (passphrase == null) PLAIN_NAME else ENCRYPTED_NAME)
        }
    }

    /** @param uri null when the user went back */
    fun save(uri: Uri?) {
        val export = export
        this.export = null
        if (uri == null) return
        work {
            try {
                // Android stopped the app while the user was picking, and the content is gone.
                if (export == null) throw GbConfigException(context.getString(R.string.export_again))
                context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(export.content) }
                    ?: throw FileNotFoundException()
                Event.Saved(export.isEncrypted)
            } catch (e: Exception) {
                // An empty or half written file looks like a backup.
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                throw e
            }
        }
    }

    private fun work(onEnd: () -> Unit = {}, block: () -> Event) {
        _isWorking.value = true
        viewModelScope.launch {
            val event = withContext(io) {
                try {
                    block()
                } catch (e: GbConfigException) {
                    Event.Failed(e.message.orEmpty())
                } catch (e: Exception) {
                    Event.Failed(context.getString(R.string.export_failed))
                }
            }
            _isWorking.value = false
            _events.send(event)
        }.invokeOnCompletion { onEnd() }
    }

    companion object {
        const val PLAIN_NAME = "grok-bots.gbconfig"
        const val ENCRYPTED_NAME = "grok-bots.gbconfig.enc"
    }
}
