package me.capcom.smsgateway.modules.gbconfig

import java.util.Base64

/**
 * The spoken introduction of a bot in a config.
 *
 * A clip that is too large or not the audio it claims is left out: [parse] returns null, and the
 * bot is imported without changing the introduction already on the phone. An empty string removes it.
 *
 * @property audio null when the bot has to have none
 * @property mimeType `audio/ogg` or `audio/mpeg`, null when [audio] is null
 */
class ConfigVoiceIntro(val audio: ByteArray?, val mimeType: String?) {
    fun toDataUri(): String = when {
        audio == null || mimeType == null -> ""
        else -> "data:$mimeType;base64," + Base64.getEncoder().encodeToString(audio)
    }

    override fun toString() = if (audio == null) "none" else "${audio.size} bytes"

    companion object {
        const val MAX_BYTES = 64 * 1024
        private val HEADER = Regex("data:audio/(ogg|mpeg);base64,")

        /**
         * @return null when [uri] cannot be used, so the caller leaves the phone's clip as it is.
         * An empty [uri] is a clip that has to be removed.
         */
        fun parse(uri: String): ConfigVoiceIntro? {
            if (uri.isEmpty()) return ConfigVoiceIntro(null, null)
            val header = HEADER.matchAt(uri, 0) ?: return null
            val kind = header.groupValues[1]
            val encoded = uri.substring(header.range.last + 1)
            if (encoded.length > (MAX_BYTES + 2) / 3 * 4 || encoded.length % 4 != 0) return null
            val audio = try {
                Base64.getDecoder().decode(encoded)
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (audio.size > MAX_BYTES || !isType(audio, kind)) return null
            return ConfigVoiceIntro(audio, if (kind == "ogg") "audio/ogg" else "audio/mpeg")
        }

        /** Ogg starts with `OggS`. MPEG is an ID3 tag or a frame whose first eleven bits are set. */
        fun isType(audio: ByteArray, kind: String): Boolean = when (kind) {
            "ogg" -> audio.size >= 4 && audio.copyOfRange(0, 4).toString(Charsets.ISO_8859_1) == "OggS"
            else -> isId3(audio) || isMpegFrame(audio)
        }

        private fun isId3(audio: ByteArray) =
            audio.size >= 3 && audio.copyOfRange(0, 3).toString(Charsets.ISO_8859_1) == "ID3"

        private fun isMpegFrame(audio: ByteArray): Boolean {
            if (audio.size < 2) return false
            val first = audio[0].toInt() and 0xFF
            val second = audio[1].toInt() and 0xFF
            return first == 0xFF && (second and 0xE0) == 0xE0
        }
    }
}
