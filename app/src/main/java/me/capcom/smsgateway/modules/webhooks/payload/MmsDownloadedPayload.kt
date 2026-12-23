package me.capcom.smsgateway.modules.webhooks.payload

import java.util.Date

class MmsDownloadedPayload(
    messageId: String,
    sender: String,
    recipient: String?,
    simNumber: Int?,
    val body: String?,
    val subject: String?,
    val attachments: List<Attachment>,
    val receivedAt: Date,
    val conversationTitle: String? = null,
    val isGroupConversation: Boolean? = null,
    val conversationKey: String? = null,
    val replyCapable: Boolean? = null,
) : MessageEventPayload(messageId, sender, recipient, simNumber, sender) {
    class Attachment(
        val partId: Long,
        val contentType: String,
        val name: String?,
        val size: Long?,
        val data: String?,
        /** True when the bytes were left out to keep the request within the target's limit. */
        val dataOmitted: Boolean? = null,
    )

    fun withAttachments(attachments: List<Attachment>) = MmsDownloadedPayload(
        messageId = messageId,
        sender = requireNotNull(sender),
        recipient = recipient,
        simNumber = simNumber,
        body = body,
        subject = subject,
        attachments = attachments,
        receivedAt = receivedAt,
        conversationTitle = conversationTitle,
        isGroupConversation = isGroupConversation,
        conversationKey = conversationKey,
        replyCapable = replyCapable,
    )
}
