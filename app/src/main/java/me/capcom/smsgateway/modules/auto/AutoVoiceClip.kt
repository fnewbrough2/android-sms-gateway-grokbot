package me.capcom.smsgateway.modules.auto

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import java.util.Base64

/**
 * A short Ogg clip attached to a relay reply. Larger or other audio is ignored.
 * Playback is only used when the reply has no text, so it does not talk over Android Auto.
 */
object AutoVoiceClip {
    const val MAX_BYTES = 64 * 1024

    fun decode(audioBase64: String?, mime: String?): ByteArray? {
        if (audioBase64.isNullOrBlank() || mime == null) return null
        val type = mime.substringBefore(';').trim().lowercase()
        if (type != "audio/ogg" && type != "audio/opus") return null
        val bytes = try {
            Base64.getMimeDecoder().decode(audioBase64)
        } catch (e: IllegalArgumentException) {
            return null
        }
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) return null
        if (bytes.size < 4 || bytes[0] != 'O'.code.toByte() || bytes[1] != 'g'.code.toByte() ||
            bytes[2] != 'g'.code.toByte() || bytes[3] != 'S'.code.toByte()
        ) {
            return null
        }
        return bytes
    }
}

internal object AutoVoiceClipPlayer {
    fun play(context: Context, audio: ByteArray) {
        val player = MediaPlayer()
        val source = ByteArrayMediaDataSource(audio)
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            player.setDataSource(source)
            player.setOnCompletionListener {
                it.release()
                source.close()
            }
            player.setOnErrorListener { mp, _, _ ->
                mp.release()
                source.close()
                true
            }
            player.prepare()
            player.start()
        } catch (e: Exception) {
            player.release()
            source.close()
        }
    }
}
