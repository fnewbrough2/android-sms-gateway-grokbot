package me.capcom.smsgateway.modules.avatars.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import me.capcom.smsgateway.modules.targets.db.WebhookTarget

/**
 * The picture of a bot. It has its own table because the bots are read for every message, and it
 * goes away together with its bot.
 */
@Entity(
    tableName = "bot_avatar",
    foreignKeys = [
        ForeignKey(
            entity = WebhookTarget::class,
            parentColumns = ["id"],
            childColumns = ["botId"],
            onDelete = ForeignKey.CASCADE,
        )
    ]
)
class BotAvatar(
    @PrimaryKey
    val botId: String,
    /** What [me.capcom.smsgateway.modules.avatars.AvatarImages.normalize] returns. */
    val image: ByteArray,
    /** SHA-256 of [image], to notice a new picture without reading it. */
    val digest: String,
)

data class AvatarVersion(val botId: String, val digest: String)
