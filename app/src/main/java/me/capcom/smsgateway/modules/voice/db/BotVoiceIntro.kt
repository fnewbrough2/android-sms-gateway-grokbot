package me.capcom.smsgateway.modules.voice.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import me.capcom.smsgateway.modules.targets.db.WebhookTarget

/**
 * The spoken introduction of a bot. It has its own table because the bots are read for every
 * message, and it goes away together with its bot.
 */
@Entity(
    tableName = "bot_voice_intro",
    foreignKeys = [
        ForeignKey(
            entity = WebhookTarget::class,
            parentColumns = ["id"],
            childColumns = ["botId"],
            onDelete = ForeignKey.CASCADE,
        )
    ]
)
class BotVoiceIntro(
    @PrimaryKey
    val botId: String,
    val audio: ByteArray,
    /** `audio/ogg` or `audio/mpeg`. */
    val mimeType: String,
    /** SHA-256 of [audio], to notice a new clip without playing it. */
    val digest: String,
)
