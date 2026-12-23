package me.capcom.smsgateway.ui.grokbot.configimport

import android.content.Context
import android.net.Uri
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.gbconfig.ConfigImporter
import me.capcom.smsgateway.modules.gbconfig.ConfigPayload
import me.capcom.smsgateway.modules.gbconfig.GbConfig
import me.capcom.smsgateway.modules.gbconfig.GbConfigEnvelope
import me.capcom.smsgateway.modules.gbconfig.GbConfigException
import me.capcom.smsgateway.modules.gbconfig.GbConfigReader
import me.capcom.smsgateway.modules.gbconfig.ImportPlan
import me.capcom.smsgateway.modules.gbconfig.PlannedBot
import me.capcom.smsgateway.modules.gbconfig.WrongPassphraseException
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigSource
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigSyncSettings
import me.capcom.smsgateway.modules.gbconfig.sync.SyncedConfig
import java.io.FileNotFoundException

/**
 * One import from the file or QR code to the result. Secrets only live here between the preview
 * and the decision, and are wiped after it.
 */
class ConfigImportViewModel(
    private val context: Context,
    private val importer: ConfigImporter,
    private val history: ConfigSyncSettings,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    sealed class State {
        object Idle : State()
        object Working : State()
        data class Locked(val isWrong: Boolean) : State()
        data class Preview(val plan: ImportPlan, val hasReadableSecrets: Boolean) : State()
        data class Done(val bots: Int, val missingSecrets: Int) : State()
        data class Failed(val message: String) : State()
    }

    private val _state = MutableLiveData<State>(State.Idle)
    val state: LiveData<State> = _state

    private var job: Job? = null
    private var envelope: GbConfigEnvelope? = null

    /** Where the config comes from and its hash, to recognize it the next time. */
    private var origin: Pair<ConfigSource, String>? = null

    fun load(uri: Uri) = work {
        val bytes = context.contentResolver.openInputStream(uri)?.use(GbConfigReader::readLimited)
            ?: throw FileNotFoundException()
        open(bytes)
    }

    /** @param content what a QR code contains */
    fun load(content: String) = work { open(content.toByteArray()) }

    fun load(config: SyncedConfig) {
        val content = config.copyContent()
        work { open(content, config.source) }
    }

    /** @param passphrase is wiped */
    fun unlock(passphrase: CharArray) {
        val envelope = envelope ?: return passphrase.fill('\u0000')
        work(onCancel = { passphrase.fill('\u0000') }) {
            var plain: ByteArray? = null
            try {
                plain = envelope.decrypt(passphrase)
                preview(GbConfigReader.readPlain(plain), hasReadableSecrets = false)
            } catch (e: WrongPassphraseException) {
                State.Locked(isWrong = true)
            } finally {
                plain?.fill(0)
                passphrase.fill('\u0000')
            }
        }
    }

    fun apply() {
        val plan = (state.value as? State.Preview)?.plan ?: return
        work {
            importer.apply(plan)
            origin?.let { (source, sha256) -> history.setImported(source, sha256) }
            envelope = null
            State.Done(plan.bots.size, plan.bots.count { it.key == PlannedBot.Key.Missing })
        }
    }

    fun reset() {
        job?.cancel()
        wipe()
        _state.value = State.Idle
    }

    private fun open(bytes: ByteArray, source: ConfigSource = ConfigSource.Other): State = try {
        origin = source to SyncedConfig.sha256(bytes)
        when (val payload = GbConfigReader.read(bytes)) {
            is ConfigPayload.Plain ->
                preview(payload.config, payload.config.bots.any { it.secret != null })

            is ConfigPayload.Encrypted -> {
                envelope = payload.envelope
                State.Locked(isWrong = false)
            }
        }
    } finally {
        bytes.fill(0)
    }

    private fun preview(config: GbConfig, hasReadableSecrets: Boolean) =
        State.Preview(importer.plan(config), hasReadableSecrets)

    private fun work(onCancel: () -> Unit = {}, block: () -> State) {
        job?.cancel()
        _state.value = State.Working
        var result: State = State.Idle
        job = viewModelScope.launch {
            withContext(io) {
                result = try {
                    block()
                } catch (e: GbConfigException) {
                    State.Failed(e.message.orEmpty())
                } catch (e: Exception) {
                    // Whatever went wrong here, its message could quote the file.
                    State.Failed(context.getString(R.string.import_unreadable))
                }
            }
            _state.value = result
        }.also {
            it.invokeOnCompletion { cancelled ->
                onCancel()
                // Nobody will see this preview, so nobody else will wipe it.
                if (cancelled != null) (result as? State.Preview)?.plan?.wipe()
            }
        }
    }

    private fun wipe() {
        (state.value as? State.Preview)?.plan?.wipe()
        envelope = null
    }

    override fun onCleared() = wipe()
}
