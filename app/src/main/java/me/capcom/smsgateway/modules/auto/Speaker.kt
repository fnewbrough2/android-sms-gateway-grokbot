package me.capcom.smsgateway.modules.auto

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import me.capcom.smsgateway.R
import java.util.Locale
import java.util.MissingResourceException

/**
 * Plays one introduction at a time, and lowers other audio meanwhile. A stored clip is played
 * first. When there is none, or the player cannot start it, the same sentence is read aloud.
 * For the main thread.
 */
class Speaker(private val context: Context, private val listener: Listener) {
    enum class Problem { NoVoice, NoFocus }

    interface Listener {
        fun onSpeaking()

        /** Called once for each [speak] or [play] that was not replaced by another one. */
        fun onFinished(problem: Problem?)
    }

    private sealed class Request {
        abstract val id: String

        data class Speech(override val id: String, val text: String) : Request()
        data class Clip(
            override val id: String,
            val audio: ByteArray,
            val mimeType: String,
            val fallback: String,
        ) : Request()
    }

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
    private var current: Request? = null
    private var player: MediaPlayer? = null
    private var source: ByteArrayMediaDataSource? = null

    /** An engine or a player that crashes says neither that it is ready nor that it is done. */
    private val timeout = Runnable {
        releasePlayer()
        disconnect()
        finish(Problem.NoVoice)
    }

    fun speak(text: String) = begin(Request.Speech("${++count}", text))

    /**
     * Plays [audio]. [mimeType] is `audio/ogg` or `audio/mpeg`. When the player cannot prepare or
     * start it, [fallback] is read aloud instead.
     */
    fun play(audio: ByteArray, mimeType: String, fallback: String) =
        begin(Request.Clip("${++count}", audio, mimeType, fallback))

    fun stop() {
        if (current == null) return
        releasePlayer()
        if (isReady) engine?.stop()
        finish(null)
    }

    /** Ends without a call to the listener. */
    fun close() {
        current = null
        releasePlayer()
        release()
        disconnect()
    }

    private fun begin(request: Request) {
        current = request
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, TIMEOUT_MS)
        // The previous clip or sentence must be gone before the new one starts.
        releasePlayer()
        if (isReady) engine?.stop()

        when (request) {
            is Request.Speech -> if (isReady) startSpeech(request) else if (engine == null) connect()
            is Request.Clip -> startClip(request)
        }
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
            // A clip that is already playing must not be cut off by an engine that failed to start.
            if (current is Request.Speech) finish(Problem.NoVoice)
            return
        }

        connected.setAudioAttributes(attributes)
        connected.setOnUtteranceProgressListener(progress)
        chooseLanguage(connected)
        isReady = true
        (current as? Request.Speech)?.let(::startSpeech)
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

    private fun startSpeech(request: Request.Speech) {
        if (!takeFocus()) return
        val result = engine?.speak(request.text, TextToSpeech.QUEUE_FLUSH, null, request.id)
        if (result == TextToSpeech.SUCCESS) return listener.onSpeaking()

        // The connection to the engine is gone. The next tap makes a new one.
        disconnect()
        finish(Problem.NoVoice)
    }

    private fun startClip(request: Request.Clip) {
        if (!takeFocus()) return
        if (request.mimeType != "audio/ogg" && request.mimeType != "audio/mpeg") {
            fallBack(request)
            return
        }
        val created = MediaPlayer()
        player = created
        val data = ByteArrayMediaDataSource(request.audio)
        source = data
        try {
            created.setAudioAttributes(attributes)
            created.setDataSource(data)
            created.setOnPreparedListener {
                handler.post { if (current === request && player === created) onClipReady(created) }
            }
            created.setOnCompletionListener {
                handler.post { if (current === request) finish(null) }
            }
            created.setOnErrorListener { _, _, _ ->
                handler.post { if (current === request) fallBack(request) }
                true
            }
            created.prepareAsync()
        } catch (_: Exception) {
            releasePlayer()
            fallBack(request)
        }
    }

    private fun onClipReady(created: MediaPlayer) {
        try {
            created.start()
            listener.onSpeaking()
        } catch (_: Exception) {
            (current as? Request.Clip)?.let(::fallBack)
        }
    }

    /** The clip could not be played. The sentence is read instead, with the focus already held. */
    private fun fallBack(request: Request.Clip) {
        if (current !== request) return
        releasePlayer()
        val speech = Request.Speech(request.id, request.fallback)
        current = speech
        if (isReady) startSpeech(speech) else if (engine == null) connect()
    }

    private fun takeFocus(): Boolean {
        if (!hasFocus) {
            hasFocus = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!hasFocus) {
                finish(Problem.NoFocus)
                return false
            }
        }
        return true
    }

    private fun finish(problem: Problem?) {
        current = null
        releasePlayer()
        release()
        listener.onFinished(problem)
    }

    private fun releasePlayer() {
        val playing = player
        player = null
        source = null
        if (playing == null) return
        playing.setOnPreparedListener(null)
        playing.setOnCompletionListener(null)
        playing.setOnErrorListener(null)
        try {
            playing.stop()
        } catch (_: Exception) {
            // It was not prepared, which is fine.
        }
        playing.release()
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
