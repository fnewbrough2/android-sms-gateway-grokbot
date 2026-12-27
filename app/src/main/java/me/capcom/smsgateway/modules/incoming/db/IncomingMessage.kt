package me.capcom.smsgateway.modules.incoming.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import me.capcom.smsgateway.modules.filter.DropReason
import me.capcom.smsgateway.modules.targets.RoutedBy

enum class IncomingMessageType {
    SMS,
    DATA_SMS,
    MMS,
    MMS_DOWNLOADED,

    /** Read from a Google Messages notification. */
    RCS,
}

@Entity(
    tableName = "incoming_messages",
    indices = [
        Index(value = ["createdAt"]),
        Index(value = ["type"]),
    ]
)
data class IncomingMessage(
    @PrimaryKey val id: String,
    val type: IncomingMessageType,
    val sender: String,
    val recipient: String?,
    val simNumber: Int?,
    val subscriptionId: Int?,
    val contentPreview: String,
    val createdAt: Long = System.currentTimeMillis(),
    /** Null for a plain SMS, which has no conversation of its own. */
    val conversationKey: String? = null,
    val conversationTitle: String? = null,
    /** Null when it was forwarded, and for messages that were never meant to be. */
    val dropReason: DropReason? = null,
    /** [MessageRoute.encode] of everything that got it, as it was called then. */
    val forwardedTo: List<String>? = null,
) {
    val routes: List<MessageRoute>
        get() = forwardedTo.orEmpty().map(MessageRoute::decode)
}

/** Where a message came from and went to, for places that must not see its content. */
data class IncomingTrace(
    val sender: String,
    val createdAt: Long,
    val dropReason: DropReason?,
    val forwardedTo: List<String>?,
) {
    val routes: List<MessageRoute>
        get() = forwardedTo.orEmpty().map(MessageRoute::decode)
}

/**
 * @property bot null for a webhook that was registered through the API
 * @property by null when the event is not routed by its text or sender
 */
data class MessageRoute(val bot: String?, val by: RoutedBy?) {
    fun encode(): String = "${by?.id.orEmpty()}:${bot.orEmpty()}"

    companion object {
        fun decode(value: String): MessageRoute {
            val by = value.substringBefore(':')
            return MessageRoute(
                bot = value.substringAfter(':').ifEmpty { null },
                by = RoutedBy.entries.find { it.id == by },
            )
        }
    }
}
