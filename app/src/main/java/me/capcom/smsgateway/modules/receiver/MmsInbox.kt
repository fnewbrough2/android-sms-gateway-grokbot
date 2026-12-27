package me.capcom.smsgateway.modules.receiver

import android.content.Context
import me.capcom.smsgateway.helpers.SubscriptionsHelper
import me.capcom.smsgateway.modules.rcs.SenderResolver
import me.capcom.smsgateway.modules.receiver.data.InboxMessage

/** Turns a downloaded MMS from the message store into an [InboxMessage]. */
class MmsInbox(
    private val context: Context,
    private val contacts: SenderResolver,
) {
    fun toInboxMessage(message: MmsContentReader.MmsMessage): InboxMessage.MMS {
        val group = MmsGroup.of(
            sender = message.sender,
            recipients = message.recipients,
            threadId = message.threadId,
            ownNumbers = SubscriptionsHelper.getActiveSimCards(context).mapNotNull { it.phoneNumber },
            nameOf = contacts::nameOf,
        )
        return InboxMessage.MMS(
            messageId = message.id.toString(),
            body = message.body,
            subject = message.subject,
            attachments = message.attachments.map {
                InboxMessage.MMS.Attachment(
                    partId = it.partId,
                    contentType = it.contentType,
                    name = it.name,
                    size = it.size,
                    data = it.data,
                    omitted = it.omitted,
                )
            },
            address = message.sender,
            date = message.date,
            subscriptionId = message.subscriptionId,
            group = group,
        )
    }
}
