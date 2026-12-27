package me.capcom.smsgateway.modules.auto

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import me.capcom.smsgateway.R
import java.util.Locale
import java.util.MissingResourceException

/** Reads one sentence at a time aloud, and lowers other audio meanwhile. For the main thread. */
class Speaker(private val context: Context, private val listener: Listener) {
    enum class Problem { NoVoice, NoFocus }

    interface Listener {
        fun onSpeaking()

        /** Called once for each [speak] that was not replaced by another one. */
        fun onFinished(problem: Problem?)
    }

    private class Utterance(val id: String, val text: String)

    private val handler = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        // Speech that is only turned down for a navigation prompt can't be understood.
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ if (it < 0) stop() }, handler)
        .build()

    private var engine: TextToSpeech? = null
    private var isReady = false
    private var hasFocus = false
    private var count = 0
    private var current: Utterance? = null

    /** An engine that crashes says neither that it is ready nor that it is done. */
    private val timeout = Runnable {
        disconnect()
        finish(Problem.NoVoice)
    }

    fun speak(text: String) {
        val utterance = Utterance("${++count}", text)
        current = utterance
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, TIMEOUT_MS)

        if (isReady) start(utterance)
        else if (engine == null) connect()
    }

    fun stop() {
        if (current == null) return
        if (isReady) engine?.stop()
        finish(null)
    }

    /** Ends without a call to the listener. */
    fun close() {
        current = null
        release()
        disconnect()
    }

    private fun connect() {
        lateinit var created: TextToSpeech
        // The call can come before the constructor returns.
        created = TextToSpeech(context) { status -> handler.post { onConnected(created, status) } }
        engine = created
    }

    private fun onConnected(connected: TextToSpeech, status: Int) {
        if (connected !== engine) return
        if (status != TextToSpeech.SUCCESS) {
            disconnect()
            if (current != null) finish(Problem.NoVoice)
            return
        }

        connected.setAudioAttributes(attributes)
        connected.setOnUtteranceProgressListener(progress)
        chooseLanguage(connected)
        isReady = true
        current?.let(::start)
    }

    private fun disconnect() {
        engine?.shutdown()
        engine = null
        isReady = false
    }

    /** Keeps the voice that the user chose when it speaks the language of the texts. */
    private fun chooseLanguage(engine: TextToSpeech) {
        val wanted = Locale.forLanguageTag(context.getString(R.string.auto_speech_language))
        val isSame = try {
            engine.voice?.locale?.isO3Language == wanted.isO3Language
        } catch (e: MissingResourceException) {
            false
        }
        if (!isSame) engine.language = wanted
    }

    private fun start(utterance: Utterance) {
        if (!hasFocus) {
            hasFocus = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!hasFocus) return finish(Problem.NoFocus)
        }
        val result = engine?.speak(utterance.text, TextToSpeech.QUEUE_FLUSH, null, utterance.id)
        if (result == TextToSpeech.SUCCESS) return listener.onSpeaking()

        // The connection to the engine is gone. The next tap makes a new one.
        disconnect()
        finish(Problem.NoVoice)
    }

    private fun finish(problem: Problem?) {
        current = null
        release()
        listener.onFinished(problem)
    }

    private fun release() {
        handler.removeCallbacks(timeout)
        if (hasFocus) audio.abandonAudioFocusRequest(focus)
        hasFocus = false
    }

    /** Called on a thread of the engine, and also for an utterance that was replaced. */
    private val progress = object : UtteranceProgressListener() {
        override fun onStart(id: String) = Unit
        override fun onDone(id: String) = end(id, null)
        override fun onStop(id: String, interrupted: Boolean) = end(id, null)

        @Deprecated("Replaced by the one with an error code, but still abstract")
        override fun onError(id: String) = end(id, Problem.NoVoice)
        override fun onError(id: String, errorCode: Int) = end(id, Problem.NoVoice)

        private fun end(id: String, problem: Problem?) {
            handler.post { if (current?.id == id) finish(problem) }
        }
    }

    companion object {
        const val TIMEOUT_MS = 30_000L
    }
}
