package me.capcom.smsgateway.modules.receiver

import android.content.Context
import android.os.Build
import android.provider.Telephony
import android.util.Base64
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.capcom.smsgateway.R
import me.capcom.smsgateway.data.AppDatabase
import me.capcom.smsgateway.domain.WebhookDelivery
import me.capcom.smsgateway.helpers.SubscriptionsHelper
import me.capcom.smsgateway.modules.filter.DropReason
import me.capcom.smsgateway.modules.filter.FilterSettings
import me.capcom.smsgateway.modules.filter.MessageFacts
import me.capcom.smsgateway.modules.filter.MessageFilter
import me.capcom.smsgateway.modules.gateway.GatewayService
import me.capcom.smsgateway.modules.incoming.IncomingMessagesService
import me.capcom.smsgateway.modules.incoming.db.IncomingMessageType
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import me.capcom.smsgateway.modules.receiver.dedup.MessageChannel
import me.capcom.smsgateway.modules.receiver.dedup.MessageDeduplicator
import me.capcom.smsgateway.modules.receiver.dedup.MessageFingerprint
import me.capcom.smsgateway.modules.routing.ConversationReplyRegistry
import me.capcom.smsgateway.modules.routing.LinkedConversation
import me.capcom.smsgateway.modules.routing.MmsThreadLinks
import me.capcom.smsgateway.modules.webhooks.WebHooksService
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.modules.webhooks.payload.MmsBatchDownloadedPayload
import me.capcom.smsgateway.modules.webhooks.payload.MmsBatchReceivedPayload
import me.capcom.smsgateway.modules.webhooks.payload.MmsDownloadedPayload
import me.capcom.smsgateway.modules.webhooks.payload.MmsReceivedPayload
import me.capcom.smsgateway.modules.webhooks.payload.SmsBatchReceivedPayload
import me.capcom.smsgateway.modules.webhooks.payload.SmsDataBatchReceivedPayload
import me.capcom.smsgateway.modules.webhooks.payload.SmsEventPayload
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.Date

class ReceiverService : KoinComponent {
    private val webHooksService: WebHooksService by inject()
    private val logsService: LogsService by inject()
    private val incomingMessagesService: IncomingMessagesService by inject()
    private val receiverSettings: ReceiverSettings by inject()
    private val gatewayService: GatewayService by inject()

    private val filterSettings: FilterSettings by inject()
    private val database: AppDatabase by inject()
    private val threads: MmsThreadLinks by inject()
    private val replies: ConversationReplyRegistry by inject()
    private val mmsInbox: MmsInbox by inject()

    /** Every channel runs on its own thread, and checking and saving have to be one step. */
    private val lock = Mutex()
    private var currentDeduplicator: MessageDeduplicator? = null
    private val deduplicator
        get() = currentDeduplicator ?: createDeduplicator().also { currentDeduplicator = it }

    private val eventsReceiver by lazy { EventsReceiver() }
    private val mmsContentObserver by lazy { MmsContentObserver() }
    private val smsContentObserver by lazy { SmsContentObserver() }

    fun start(context: Context) {
        MessagesReceiver.start(context)
        MmsReceiver.start(context)
        eventsReceiver.start()
        mmsContentObserver.start()
        if (receiverSettings.contentProviderEnabled) {
            smsContentObserver.start()
        }
    }

    /** Messages that arrived while the gateway was stopped are not forwarded later. */
    fun skipStored() {
        mmsContentObserver.skipStored()
        smsContentObserver.skipStored()
    }

    fun stop(context: Context) {
        smsContentObserver.stop()
        mmsContentObserver.stop()
        eventsReceiver.stop()
        MmsReceiver.stop(context)
        MessagesReceiver.stop(context)
    }

    suspend fun export(
        context: Context,
        period: Pair<Date, Date>,
        messageTypes: Set<IncomingMessageType>,
        webhookDelivery: WebhookDelivery,
    ) = withContext(Dispatchers.IO) {
        logsService.insert(
            LogEntry.Priority.DEBUG,
            MODULE_NAME,
            "ReceiverService::export - start",
            mapOf(
                "period" to period,
                "messageTypes" to messageTypes,
                "webhookDelivery" to webhookDelivery.name
            )
        )

        val messages = select(context, period, messageTypes)

        when (webhookDelivery) {
            WebhookDelivery.Batch -> {
                // Short transactions, so that an export doesn't hold up the messages of today.
                messages.groupBy { it.javaClass }.values
                    .flatMap { it.chunked(BATCH_SIZE) }
                    .forEach { chunk ->
                        saveAndQueue(context) {
                            val accepted = chunk.mapNotNull { accept(context, it, channel = null) }
                            emitBatchWebhooks(context, accepted)
                            accepted.isNotEmpty()
                        }
                    }
            }

            WebhookDelivery.Individual -> {
                messages.forEach { process(context, it, channel = null, triggerWebhooks = true) }
            }

            WebhookDelivery.Disabled -> {
                messages.forEach { process(context, it, channel = null, triggerWebhooks = false) }
            }
        }

        logsService.insert(
            LogEntry.Priority.DEBUG,
            MODULE_NAME,
            "ReceiverService::export - end",
            mapOf("period" to period, "messageTypes" to messageTypes)
        )
    }


    /**
     * @param channel how the message arrived, or null for an export. An export goes over old
     * messages, where equal texts are no sign of a duplicate.
     */
    suspend fun process(
        context: Context,
        message: InboxMessage,
        channel: MessageChannel?,
        triggerWebhooks: Boolean = true,
    ) = saveAndQueue(context) {
        logsService.insert(
            LogEntry.Priority.DEBUG,
            MODULE_NAME,
            "ReceiverService::process - message received",
            mapOf(
                "messageType" to message.javaClass.simpleName,
                "date" to message.date,
                "subscriptionId" to message.subscriptionId,
            )
        )

        val accepted = accept(context, message, channel)
        val forward = accepted != null && triggerWebhooks

        if (accepted != null && forward) {
            val facts = message.facts()
            val trace = webHooksService.queue(context, accepted.event, accepted.payload, facts) {
                incomingMessagesService.recentBefore(accepted.id, message.date.time, facts)
            }
            incomingMessagesService.setTrace(listOf(accepted.id), trace)
        }

        if (accepted != null) {
            logsService.insert(
                LogEntry.Priority.DEBUG,
                MODULE_NAME,
                "ReceiverService::process - message processed",
            )
        }
        forward
    }

    /**
     * A saved message counts as handled from then on. Saving it and queueing its webhooks is one
     * transaction, so a process that dies in between leaves neither.
     *
     * @param block returns whether it queued anything
     */
    private suspend fun saveAndQueue(
        context: Context,
        block: suspend () -> Boolean,
    ): Unit = lock.withLock {
        val queued = try {
            database.withTransaction { block() }
        } catch (e: Throwable) {
            // It remembers messages that are not saved after all. The next one is built from the
            // saved messages.
            currentDeduplicator = null
            throw e
        }
        if (queued) webHooksService.sendQueued(context)
    }

    /** @property id of the message in the list of incoming messages */
    private class Accepted(val id: String, val event: WebHookEvent, val payload: Any)

    /** Filters, deduplicates and saves a message. Returns null when it must not be forwarded. */
    private fun accept(
        context: Context,
        message: InboxMessage,
        channel: MessageChannel?,
    ): Accepted? {
        val dropReason = MessageFilter.check(filterSettings.rules, message.facts())

        val simSlotIndex = message.subscriptionId?.let {
            SubscriptionsHelper.getSimSlotIndex(context, it)
        }
        val simNumber = simSlotIndex?.let { it + 1 }
        val recipient = simSlotIndex?.let {
            SubscriptionsHelper.getPhoneNumber(context, it)
        }

        fun upload() {
            if (dropReason == null) uploadToInbox(context, message, recipient, simNumber)
        }

        if (incomingMessagesService.isMessageProcessed(message)) {
            // The broadcast and the inbox observer both deliver one SMS, with the same id.
            // Uploading on that second sight sends it twice. An export (no channel) is the
            // replay of a message that was saved while upload was off or had no passphrase.
            if (channel == null) upload()
            logsService.insert(
                LogEntry.Priority.DEBUG,
                MODULE_NAME,
                "ReceiverService::process - duplicate message, skipping",
                mapOf(
                    "messageType" to message.javaClass.simpleName,
                    "date" to message.date,
                    "subscriptionId" to message.subscriptionId,
                )
            )
            return null
        }

        val verdict = channel?.takeIf { message !is InboxMessage.MmsHeaders }
            ?.let { deduplicator.check(it, message.fingerprint()) }
        val isDuplicate = verdict?.isDuplicate == true
        verdict?.group?.let { linkGroups(message, it) }

        // The cloud inbox takes no notifications, so the SMS or MMS copy of one is still missing.
        if (verdict == null || (verdict.seenOn - MessageChannel.Notification).isEmpty()) upload()

        // The other copy of a duplicate is already in the list. SMS copies are still saved,
        // because the inbox observer uses the list to skip what the broadcast delivered.
        if (isDuplicate && message is InboxMessage.Notification) {
            logDropped(message, "it was already received as SMS or MMS")
            return null
        }

        val incoming = incomingMessagesService.save(
            message,
            linkedTitle = (message as? InboxMessage.MMS)?.group?.let { threads.find(it.key)?.title },
            preview = context.getString(R.string.one_time_code_hidden)
                .takeIf { dropReason == DropReason.OneTimeCode },
            dropReason = dropReason ?: DropReason.Duplicate.takeIf { isDuplicate },
        )

        if (dropReason != null) {
            logDropped(message, dropReason.description)
            return null
        }
        if (isDuplicate) {
            logDropped(message, DropReason.Duplicate.description)
            return null
        }

        val (event, payload) = when (message) {
            is InboxMessage.Text -> WebHookEvent.SmsReceived to SmsEventPayload.SmsReceived(
                messageId = incoming.id,
                message = message.text,
                sender = incoming.sender,
                simNumber = simNumber,
                receivedAt = message.date,
                recipient = recipient,
            )

            is InboxMessage.Notification -> WebHookEvent.SmsReceived to SmsEventPayload.SmsReceived(
                messageId = incoming.id,
                message = message.text,
                sender = incoming.sender,
                simNumber = null,
                receivedAt = message.date,
                recipient = null,
                source = SmsEventPayload.SOURCE_NOTIFICATION,
                senderName = message.senderName,
                isGroup = message.isGroup,
                groupName = message.groupName,
                hasMedia = message.hasMedia.takeIf { it },
                conversationTitle = message.conversationTitle,
                isGroupConversation = message.isGroup,
                conversationKey = message.conversationKey,
                replyCapable = message.replyCapable,
            )

            is InboxMessage.Data -> WebHookEvent.SmsDataReceived to SmsEventPayload.SmsDataReceived(
                messageId = incoming.id,
                data = Base64.encodeToString(message.data, Base64.NO_WRAP),
                simNumber = simNumber,
                receivedAt = message.date,
                sender = incoming.sender,
                recipient = recipient,
            )

            is InboxMessage.MmsHeaders -> WebHookEvent.MmsReceived to MmsReceivedPayload(
                messageId = incoming.id,
                simNumber = simNumber,
                transactionId = message.transactionId,
                subject = message.subject,
                size = message.size,
                contentClass = message.contentClass,
                receivedAt = message.date,
                sender = incoming.sender,
                recipient = recipient,
            )

            is InboxMessage.MMS -> WebHookEvent.MmsDownloaded to MmsDownloadedPayload(
                messageId = incoming.id,
                sender = incoming.sender,
                recipient = recipient,
                simNumber = simNumber,
                body = message.body,
                subject = message.subject,
                attachments = message.attachments.map {
                    MmsDownloadedPayload.Attachment(
                        partId = it.partId,
                        contentType = it.contentType,
                        name = it.name,
                        size = it.size,
                        data = it.data,
                    )
                },
                receivedAt = message.date,
                conversationTitle = incoming.conversationTitle,
                isGroupConversation = message.group?.let { true },
                conversationKey = incoming.conversationKey,
                replyCapable = message.group?.let { canReply(it) },
            )
        }
        return Accepted(incoming.id, event, payload)
    }

    /** Both copies of a message are in the same group, so its two names belong together. */
    private fun linkGroups(message: InboxMessage, other: LinkedConversation) {
        val own = message.group() ?: return
        val (mms, notification) = if (MmsGroup.isKey(own.key)) own to other else other to own
        if (MmsGroup.isKey(mms.key) && !MmsGroup.isKey(notification.key)) threads.link(mms.key, notification)
    }

    private fun canReply(group: MmsGroup): Boolean {
        val key = threads.find(group.key)?.key ?: return false
        return replies.find(key, null) is ConversationReplyRegistry.Match.Found
    }

    private fun uploadToInbox(
        context: Context,
        message: InboxMessage,
        recipient: String?,
        simNumber: Int?,
    ) = try {
        gatewayService.enqueueInboxMessage(
            context,
            message,
            message.address,
            recipient,
            simNumber,
            message.date
        )
    } catch (e: Exception) {
        logsService.insert(
            LogEntry.Priority.ERROR,
            MODULE_NAME,
            "Failed to enqueue inbox message",
            mapOf(
                "error" to (e.message ?: e.toString()),
                "stackTrace" to e.stackTraceToString(),
            )
        )
    }

    private fun logDropped(message: InboxMessage, reason: String) = logsService.insert(
        LogEntry.Priority.INFO,
        MODULE_NAME,
        "Message not forwarded: $reason",
        mapOf("messageType" to message.javaClass.simpleName, "date" to message.date)
    )

    /** A message that arrived just before the process was restarted can still have a second copy. */
    private fun createDeduplicator() = MessageDeduplicator(
        window = { filterSettings.dedupWindowMs }
    ).apply {
        val now = System.currentTimeMillis()
        incomingMessagesService.selectPeriod(now - filterSettings.dedupWindowMs, now).forEach {
            val channels = when (it.type) {
                IncomingMessageType.SMS ->
                    setOf(MessageChannel.SmsBroadcast, MessageChannel.SmsProvider)

                IncomingMessageType.MMS_DOWNLOADED -> setOf(MessageChannel.Mms)
                IncomingMessageType.RCS -> setOf(MessageChannel.Notification)
                IncomingMessageType.DATA_SMS, IncomingMessageType.MMS -> emptySet()
            }
            seed(channels, MessageFingerprint(it.sender, null, it.contentPreview), it.createdAt)
        }
    }

    private fun InboxMessage.facts() = MessageFacts(
        sender = address,
        senderName = (this as? InboxMessage.Notification)?.senderName,
        conversationTitle = when (this) {
            is InboxMessage.Notification -> conversationTitle
            is InboxMessage.MMS -> group?.title
            else -> null
        },
        isGroupConversation = when (this) {
            is InboxMessage.Notification -> isGroup
            is InboxMessage.MMS -> group != null
            else -> false
        },
        conversationKey = when (this) {
            is InboxMessage.Notification -> conversationKey
            is InboxMessage.MMS -> group?.key
            else -> null
        },
        linked = (this as? InboxMessage.MMS)?.group?.let { threads.find(it.key) },
        text = when (this) {
            is InboxMessage.Text -> text
            is InboxMessage.Notification -> text
            is InboxMessage.MMS -> listOfNotNull(subject, body).joinToString("\n")
            is InboxMessage.MmsHeaders -> subject
            is InboxMessage.Data -> null
        },
    )

    private fun InboxMessage.group(): LinkedConversation? = when (this) {
        is InboxMessage.MMS -> group?.let { LinkedConversation(it.key, it.title) }
        is InboxMessage.Notification -> conversationKey?.takeIf { isGroup }
            ?.let { LinkedConversation(it, conversationTitle ?: groupName) }

        else -> null
    }

    private fun InboxMessage.fingerprint() = MessageFingerprint(
        sender = address,
        senderName = (this as? InboxMessage.Notification)?.senderName,
        text = when (this) {
            is InboxMessage.Text -> text
            is InboxMessage.Notification -> text
            is InboxMessage.MMS -> body ?: subject
            is InboxMessage.MmsHeaders -> subject
            is InboxMessage.Data -> data?.contentHashCode()?.toString()
        },
        hasMedia = when (this) {
            is InboxMessage.MMS -> attachments.isNotEmpty()
            is InboxMessage.Notification -> hasMedia
            else -> false
        },
        group = group(),
    )

    private suspend fun emitBatchWebhooks(
        context: Context,
        accepted: List<Accepted>,
    ) {
        val grouped = accepted.groupBy { it.event }

        grouped.forEach { (eventType, items) ->
            items.chunked(BATCH_SIZE).forEach { batch ->
                val chunk = batch.map { it.payload }
                @Suppress("UNCHECKED_CAST")
                val batchPayload = when (eventType) {
                    WebHookEvent.SmsReceived -> SmsBatchReceivedPayload(
                        messages = chunk as List<SmsEventPayload.SmsReceived>,
                    )

                    WebHookEvent.SmsDataReceived -> SmsDataBatchReceivedPayload(
                        messages = chunk as List<SmsEventPayload.SmsDataReceived>,
                    )

                    WebHookEvent.MmsReceived -> MmsBatchReceivedPayload(
                        messages = chunk as List<MmsReceivedPayload>,
                    )

                    WebHookEvent.MmsDownloaded -> MmsBatchDownloadedPayload(
                        messages = chunk as List<MmsDownloadedPayload>,
                    )

                    else -> {
                        logsService.insert(
                            LogEntry.Priority.WARN,
                            MODULE_NAME,
                            "ReceiverService::emitBatchWebhooks - unsupported batch event for payload construction",
                            mapOf("event" to eventType.name)
                        )
                        return@forEach
                    }
                }

                val trace = webHooksService.queue(context, eventType.batchEvent(), batchPayload)
                incomingMessagesService.setTrace(batch.map { it.id }, trace)
            }
        }
    }


    fun select(
        context: Context,
        period: Pair<Date, Date>,
        messageTypes: Set<IncomingMessageType>
    ): List<InboxMessage> {
        logsService.insert(
            LogEntry.Priority.DEBUG,
            MODULE_NAME,
            "ReceiverService::select - start",
            mapOf("period" to period, "messageTypes" to messageTypes)
        )

        val messages = buildList {
            if (IncomingMessageType.SMS in messageTypes) {
                addAll(selectSms(context, period))
            }
            if (IncomingMessageType.MMS in messageTypes) {
                addAll(selectMms(context, period))
            }
        }.sortedBy { it.date.time }

        logsService.insert(
            LogEntry.Priority.DEBUG,
            MODULE_NAME,
            "ReceiverService::select - end",
            mapOf("messages" to messages.size, "messageTypes" to messageTypes)
        )

        return messages
    }

    private fun selectSms(context: Context, period: Pair<Date, Date>): List<InboxMessage> {
        val projection = mutableListOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.DATE_SENT,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            projection += Telephony.Sms.SUBSCRIPTION_ID
        }

        val from = period.first.time.toString()
        val to = period.second.time.toString()
        val selection = "${Telephony.Sms.DATE_SENT} >= ? AND ${Telephony.Sms.DATE_SENT} <= ?" +
                " AND ${Telephony.Sms.DATE_SENT} > 0" +
                " OR ${Telephony.Sms.DATE_SENT} = 0" +
                " AND ${Telephony.Sms.DATE} >= ? AND ${Telephony.Sms.DATE} <= ?"
        val selectionArgs = arrayOf(from, to, from, to)
        val sortOrder = Telephony.Sms.DATE_SENT

        val contentResolver = context.contentResolver
        val cursor = contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            projection.toTypedArray(),
            selection,
            selectionArgs,
            sortOrder
        )

        val messages = mutableListOf<InboxMessage>()

        cursor?.use { cursor ->
            while (cursor.moveToNext()) {
                messages.add(
                    InboxMessage.Text(
                        address = cursor.getString(1),
                        date = Date(
                            SmsContentObserver.messageTime(
                                sentAt = cursor.getLong(2),
                                receivedAt = cursor.getLong(4),
                            )
                        ),
                        text = cursor.getString(3),
                        subscriptionId = when {
                            projection.size > 5 -> cursor.getInt(5).takeIf { it >= 0 }
                            else -> null
                        }
                    )
                )
            }
        }

        return messages
    }

    private fun selectMms(context: Context, period: Pair<Date, Date>): List<InboxMessage> {
        val startSeconds = period.first.time / 1000
        val endSeconds = period.second.time / 1000

        val projection = arrayOf(Telephony.Mms._ID)
        // m_type 132 = retrieve-conf (fully downloaded MMS); date is in seconds
        val selection = "${Telephony.Mms.MESSAGE_TYPE} = 132 AND " +
                "${Telephony.Mms.DATE} >= ? AND ${Telephony.Mms.DATE} <= ?"
        val selectionArgs = arrayOf(startSeconds.toString(), endSeconds.toString())

        val cursor = context.contentResolver.query(
            Telephony.Mms.Inbox.CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            "${Telephony.Mms.DATE} ASC, ${Telephony.Mms._ID} ASC"
        ) ?: return emptyList()

        val messages = mutableListOf<InboxMessage>()
        var inlineBudget = EXPORT_INLINE_BUDGET_BYTES

        cursor.use { c ->
            while (c.moveToNext()) {
                val mmsId = c.getLong(0)
                val message = MmsContentReader.read(
                    context,
                    mmsId,
                    receiverSettings.mmsMaxInlineAttachmentBytes,
                ) ?: continue

                val inboxMessage = mmsInbox.toInboxMessage(message)

                val inlineBytes = inboxMessage.attachments.sumOf { it.data?.length?.toLong() ?: 0L }
                if (inlineBytes > inlineBudget) {
                    logsService.insert(
                        LogEntry.Priority.WARN,
                        MODULE_NAME,
                        "MMS export inline budget exceeded, attachment bytes are not inlined (id=$mmsId)",
                        mapOf(
                            "mmsId" to mmsId,
                            "inlineBytes" to inlineBytes,
                            "budget" to EXPORT_INLINE_BUDGET_BYTES,
                        ),
                    )
                    messages.add(inboxMessage.withoutInlineData())
                } else {
                    messages.add(inboxMessage)
                    inlineBudget -= inlineBytes
                }
            }
        }

        return messages
    }

    /**
     * Drops the inlined attachment bytes, keeping the metadata. The bytes are
     * persisted on the device by the incoming messages service.
     */
    private fun InboxMessage.MMS.withoutInlineData(): InboxMessage.MMS {
        return InboxMessage.MMS(
            messageId = messageId,
            transactionId = transactionId,
            body = body,
            subject = subject,
            attachments = attachments.map {
                InboxMessage.MMS.Attachment(
                    partId = it.partId,
                    contentType = it.contentType,
                    name = it.name,
                    size = it.size,
                    data = null,
                    omitted = true,
                )
            },
            recipients = recipients,
            address = address,
            date = date,
            subscriptionId = subscriptionId,
            providerId = providerId,
            threadId = threadId,
            group = group,
        )
    }

    companion object {
        private const val BATCH_SIZE = 100
        private const val EXPORT_INLINE_BUDGET_BYTES = 16L * 1024 * 1024
    }
}
