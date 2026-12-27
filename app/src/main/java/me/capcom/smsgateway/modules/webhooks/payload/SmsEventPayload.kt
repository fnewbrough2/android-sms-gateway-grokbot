package me.capcom.smsgateway.modules.webhooks.payload

import me.capcom.smsgateway.modules.targets.RoutedBy
import java.util.Date

/** A message that was forwarded before. [text] is shortened. */
class RecentMessage(val sender: String, val text: String, val receivedAt: Date)

sealed class SmsEventPayload(
    messageId: String,
    sender: String?,
    recipient: String?,
    simNumber: Int?,

    phoneNumber: String,
) : MessageEventPayload(messageId, sender, recipient, simNumber, phoneNumber) {

    class SmsSent(
        messageId: String,
        sender: String?,
        recipient: String,
        simNumber: Int?,
        val partsCount: Int,
        val sentAt: Date,
    ) : SmsEventPayload(messageId, sender, recipient, simNumber, recipient)

    class SmsDelivered(
        messageId: String,
        sender: String?,
        recipient: String,
        simNumber: Int?,
        val deliveredAt: Date,
    ) : SmsEventPayload(messageId, sender, recipient, simNumber, recipient)

    class SmsFailed(
        messageId: String,
        sender: String?,
        recipient: String,
        simNumber: Int?,
        val failedAt: Date,
        val reason: String,
    ) : SmsEventPayload(messageId, sender, recipient, simNumber, recipient)

    class SmsReceived(
        messageId: String,
        sender: String,
        recipient: String?,
        simNumber: Int?,
        val message: String,
        val receivedAt: Date,
        /** [SOURCE_SMS] or [SOURCE_NOTIFICATION]. */
        val source: String = SOURCE_SMS,
        val senderName: String? = null,
        val isGroup: Boolean? = null,
        val groupName: String? = null,
        /** True when the message has a photo or file, which a notification doesn't contain. */
        val hasMedia: Boolean? = null,
        /** Thread title from a Messages notification. Omitted when the message has none. */
        val conversationTitle: String? = null,
        val isGroupConversation: Boolean? = null,
        /** Key to pass to `POST /messages/reply` while the notification is still on screen. */
        val conversationKey: String? = null,
        /** True when a direct reply into that notification is cached. */
        val replyCapable: Boolean? = null,
        /** [RoutedBy.id]. Only bots get it, a registered webhook gets every message. */
        val routedBy: String? = null,
        /** Earlier messages of the conversation, oldest first. Only for bots that asked for it. */
        val recent: List<RecentMessage>? = null,
    ) : SmsEventPayload(messageId, sender, recipient, simNumber, sender) {
        fun forBot(routedBy: RoutedBy?, recent: List<RecentMessage>) =
            copy(routedBy = routedBy?.id, recent = recent.ifEmpty { null })

        fun withoutOldestRecent() = copy(routedBy, recent?.drop(1)?.ifEmpty { null })

        private fun copy(routedBy: String?, recent: List<RecentMessage>?) = SmsReceived(
            messageId = messageId,
            sender = sender.orEmpty(),
            recipient = recipient,
            simNumber = simNumber,
            message = message,
            receivedAt = receivedAt,
            source = source,
            senderName = senderName,
            isGroup = isGroup,
            groupName = groupName,
            hasMedia = hasMedia,
            conversationTitle = conversationTitle,
            isGroupConversation = isGroupConversation,
            conversationKey = conversationKey,
            replyCapable = replyCapable,
            routedBy = routedBy,
            recent = recent,
        )
    }

    class SmsDataReceived(
        messageId: String,
        sender: String,
        recipient: String?,
        simNumber: Int?,
        val data: String,
        val receivedAt: Date,
    ) : SmsEventPayload(messageId, sender, recipient, simNumber, sender)

    class SmsCancelled(
        messageId: String,
        sender: String?,
        recipient: String,
        simNumber: Int?,
        val cancelledAt: Date,
    ) : SmsEventPayload(messageId, sender, recipient, simNumber, recipient)

    companion object {
        const val SOURCE_SMS = "sms_received"
        const val SOURCE_NOTIFICATION = "rcs_notification"
    }
}
