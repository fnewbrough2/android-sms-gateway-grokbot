package me.capcom.smsgateway.modules.incoming

import android.content.Context
import android.net.Uri
import me.capcom.smsgateway.helpers.SubscriptionsHelper
import me.capcom.smsgateway.modules.filter.DropReason
import me.capcom.smsgateway.modules.filter.MessageFacts
import me.capcom.smsgateway.modules.incoming.db.IncomingMessage
import me.capcom.smsgateway.modules.incoming.db.IncomingMessageType
import me.capcom.smsgateway.modules.incoming.repositories.IncomingMessagesRepository
import me.capcom.smsgateway.modules.incoming.workers.IncomingLogTruncateWorker
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.mms.MmsAttachmentStorage
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import me.capcom.smsgateway.modules.webhooks.payload.RecentMessage

class IncomingMessagesService(
    private val context: Context,
    private val settings: IncomingMessagesSettings,
    private val repository: IncomingMessagesRepository,
    private val attachmentStorage: MmsAttachmentStorage,
    private val logsService: LogsService,
) {
    /**
     * @param preview shown on the phone instead of the message text
     * @param linkedTitle the name of an MMS group in the messaging app, when it is known
     */
    fun save(
        message: InboxMessage,
        preview: String? = null,
        dropReason: DropReason? = null,
        linkedTitle: String? = null,
    ): IncomingMessage {
        val simSlotIndex = message.subscriptionId?.let {
            SubscriptionsHelper.getSimSlotIndex(context, it)
        }
        val simNumber = simSlotIndex?.let { it + 1 }
        val recipient = simSlotIndex?.let {
            SubscriptionsHelper.getPhoneNumber(context, it)
        }

        val type = when (message) {
            is InboxMessage.Text -> IncomingMessageType.SMS
            is InboxMessage.Data -> IncomingMessageType.DATA_SMS
            is InboxMessage.MmsHeaders -> IncomingMessageType.MMS
            is InboxMessage.MMS -> IncomingMessageType.MMS_DOWNLOADED
            is InboxMessage.Notification -> IncomingMessageType.RCS
        }

        return IncomingMessage(
            id = message.id,
            type = type,
            sender = message.address,
            recipient = recipient,
            simNumber = simNumber,
            subscriptionId = message.subscriptionId,
            contentPreview = preview ?: message.toPreview(),
            createdAt = message.date.time,
            conversationKey = when (message) {
                is InboxMessage.Notification -> message.conversationKey
                is InboxMessage.MMS -> message.group?.key
                else -> null
            },
            conversationTitle = when (message) {
                is InboxMessage.Notification -> message.conversationTitle
                is InboxMessage.MMS -> message.group?.let { linkedTitle ?: it.title }
                else -> null
            },
            dropReason = dropReason,
        ).also {
            try {
                repository.insert(it)
                if (message is InboxMessage.MMS) {
                    persistMmsAttachments(it.id, message)
                }
            } catch (e: Exception) {
                logsService.insert(
                    LogEntry.Priority.ERROR,
                    MODULE_NAME,
                    "Failed to save message",
                    mapOf(
                        "type" to type,
                        "exception" to e.stackTraceToString(),
                    )
                )
            }
        }
    }

    /** Remembers for the user what became of the messages. */
    fun setTrace(ids: List<String>, trace: MessageTrace) =
        repository.setTrace(ids, trace.dropReason, trace.routes.map { it.encode() }.ifEmpty { null })

    private fun persistMmsAttachments(messageId: String, message: InboxMessage.MMS) {
        message.attachments.forEach { att ->
            when {
                att.omitted || att.data != null ->
                    persistAttachment(messageId, message.id, att)

                else -> Unit
            }
        }
    }

    /**
     * Stores an attachment by streaming it from the MMS provider, so its bytes
     * are never held in memory as a whole and stay available on the device
     * beyond the lifetime of the provider entry.
     */
    private fun persistAttachment(
        messageId: String,
        mmsId: String,
        attachment: InboxMessage.MMS.Attachment,
    ) {
        val uri = Uri.parse("content://mms/part/${attachment.partId}")
        try {
            val source = context.contentResolver.openInputStream(uri)
            if (source == null) {
                logsService.insert(
                    LogEntry.Priority.WARN,
                    MODULE_NAME,
                    "MMS attachment is no longer available in the provider",
                    mapOf(
                        "messageId" to messageId,
                        "mmsId" to mmsId,
                        "partId" to attachment.partId,
                    )
                )
                return
            }

            attachmentStorage.storeFromStream(
                messageId,
                attachment.partId,
                attachment.name,
                attachment.contentType,
                source,
            )
        } catch (e: Exception) {
            logsService.insert(
                LogEntry.Priority.WARN,
                MODULE_NAME,
                "Failed to persist MMS attachment",
                mapOf(
                    "messageId" to messageId,
                    "mmsId" to mmsId,
                    "partId" to attachment.partId,
                    "error" to (e.message ?: e.toString()),
                )
            )
        }
    }

    suspend fun count(
        type: IncomingMessageType?,
        from: Long,
        to: Long,
        conversationKey: String? = null,
        sender: String? = null,
    ): Int {
        return repository.count(type, from, to, conversationKey, sender)
    }

    suspend fun select(
        type: IncomingMessageType?,
        from: Long,
        to: Long,
        limit: Int,
        offset: Int,
        conversationKey: String? = null,
        sender: String? = null,
    ): List<IncomingMessage> {
        return repository.select(type, from, to, limit, offset, conversationKey, sender)
    }

    fun getById(id: String): IncomingMessage? {
        return repository.selectById(id)
    }

    fun findAttachment(id: String, partId: Long): MmsAttachmentStorage.StoredAttachment? {
        attachmentStorage.find(id, partId)?.let { return it }
        // Legacy alias: pre-unification webhooks carried the bare provider
        // _id while attachments were stored under "mms:<_id.hashCode()>".
        if (id.contains(':')) return null
        return attachmentStorage.find(mmsLegacyId(id), partId)
    }

    fun selectPeriod(from: Long, to: Long): List<IncomingMessage> =
        repository.selectPeriod(from, to)

    /** The messages before the one with this [id] in the same conversation, oldest first. */
    fun recentBefore(id: String, date: Long, facts: MessageFacts): List<RecentMessage> =
        RecentMessages.of(facts, selectPeriod(date - RecentMessages.WINDOW_MS, date).filter { it.id != id })

    fun isMessageProcessed(message: InboxMessage): Boolean {
        if (getById(message.id) != null) return true
        // Legacy MMS rows were stored under "mms:<provider _id.hashCode()>".
        // Probe that id so a refresh over a pre-upgrade row does not duplicate.
        val providerId = (message as? InboxMessage.MMS)?.providerId ?: return false
        return getById(mmsLegacyId(providerId.toString())) != null
    }

    private fun mmsLegacyId(providerId: String): String = "mms:${providerId.hashCode()}"

    fun start(context: Context) {
        settings.lifetimeDays ?: return
        IncomingLogTruncateWorker.start(context)
    }

    fun stop(context: Context) {
        IncomingLogTruncateWorker.stop(context)
    }

    suspend fun truncateLog() {
        val lifetime = settings.lifetimeDays ?: return
        repository.truncate(System.currentTimeMillis() - lifetime * 86400000L)
        attachmentStorage.cleanup(lifetime)
    }

    private fun InboxMessage.toPreview(): String {
        return when (this) {
            is InboxMessage.Text -> text
            is InboxMessage.Notification -> text
            is InboxMessage.Data -> data?.let { bytes ->
                val preview = bytes.take(64).joinToString(separator = "") { "%02x".format(it) }
                if (bytes.size > 64) "$preview..." else preview
            }
                ?: "Empty data"

            is InboxMessage.MmsHeaders -> subject ?: "MMS notification"
            is InboxMessage.MMS -> body ?: subject ?: "MMS content"
        }
    }
}
