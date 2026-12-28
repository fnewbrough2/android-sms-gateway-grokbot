package me.capcom.smsgateway.modules.voice

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import me.capcom.smsgateway.modules.voice.db.BotVoiceIntro
import me.capcom.smsgateway.modules.voice.db.BotVoiceIntroDao
import java.security.MessageDigest

/** The spoken introductions of the bots, by the id of the bot. Bots without one have no entry. */
class BotVoiceIntros(private val dao: BotVoiceIntroDao) {
    fun observeIds(): Flow<Set<String>> = dao.observeIds().map { it.toSet() }

    fun get(botId: String): BotVoiceIntro? = dao.get(botId)

    /** @param audio null removes the introduction. [mimeType] is `audio/ogg` or `audio/mpeg`. */
    fun set(botId: String, audio: ByteArray?, mimeType: String?) {
        if (audio == null || mimeType == null) dao.delete(botId)
        else dao.upsert(BotVoiceIntro(botId, audio, mimeType, digest(audio)))
    }

    private fun digest(audio: ByteArray) = MessageDigest.getInstance("SHA-256").digest(audio)
        .joinToString("") { "%02x".format(it) }
}
