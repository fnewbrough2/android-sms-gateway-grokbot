package me.capcom.smsgateway.modules.rcs

import android.app.Notification
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.capcom.smsgateway.modules.filter.FilterSettings
import me.capcom.smsgateway.modules.incoming.IncomingMessagesService
import me.capcom.smsgateway.modules.incoming.db.IncomingMessageType
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.orchestrator.OrchestratorService
import me.capcom.smsgateway.modules.receiver.ReceiverService
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import me.capcom.smsgateway.modules.receiver.dedup.MessageChannel
import me.capcom.smsgateway.modules.receiver.dedup.MessageDeduplicator
import me.capcom.smsgateway.modules.receiver.dedup.MessageFingerprint
import java.security.MessageDigest
import java.util.Date

/** Feeds messages from Google Messages notifications into the same pipeline as SMS and MMS. */
class RcsMessagesService(
    private val context: Context,
    private val settings: RcsSettings,
    private val filters: FilterSettings,
    private val senders: SenderResolver,
    private val receiver: ReceiverService,
    private val incoming: IncomingMessagesService,
    private val orchestrator: OrchestratorService,
    private val logs: LogsService,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val inProgress = mutableSetOf<String>()

    val isActive: Boolean
        get() = settings.enabled && orchestrator.isRunning

    /**
     * Google Messages posts the whole visible conversation again with every new message, so most
     * of what comes in here was handled before.
     */
    fun onNotification(notification: Notification, postTime: Long) {
        if (!isActive) return

        val messages = when (val result = NotificationParser.parse(notification, postTime)) {
            is ParseResult.Messages -> result.messages
            ParseResult.NotAMessage -> return
            ParseResult.Redacted -> {
                logs.insert(
                    LogEntry.Priority.INFO,
                    MODULE_NAME,
                    "Message not forwarded: Android hid it because it looks like a one-time code"
                )
                return
            }
        }

        messages
            .filter { it.timestamp >= settings.ignoreBefore }
            .forEach { message ->
                val key = fingerprint(message)
                if (claim(key)) scope.launch { handle(key, message) }
            }
    }

    private suspend fun handle(key: String, message: NotificationMessage) {
        try {
            // SMS and MMS contain more than the notification does, so give them time to be first.
            delay(holdMs(message))

            val sender = senders.resolve(message)
            if (wasReceivedEarlier(sender, message)) return

            receiver.process(
                context,
                InboxMessage.Notification(
                    text = message.text,
                    senderName = message.senderName.takeIf { it != sender },
                    isGroup = message.isGroup,
                    groupName = message.groupName,
                    hasMedia = message.hasMedia,
                    address = sender,
                    date = Date(message.timestamp),
                ),
                MessageChannel.Notification,
            )
        } catch (e: Exception) {
            logs.insert(
                LogEntry.Priority.ERROR,
                MODULE_NAME,
                "Failed to process a message notification",
                mapOf("error" to e.toString())
            )
        } finally {
            markProcessed(key)
        }
    }

    /**
     * After a restart the listener gets notifications that may be hours old. Their SMS copy is no
     * longer in the deduplication window, but it is in the list of incoming messages. An SMS that
     * was sent while the phone was offline has an older date than its notification.
     */
    private fun wasReceivedEarlier(sender: String, message: NotificationMessage): Boolean {
        if (clock() - message.timestamp <= filters.dedupWindowMs) return false

        val fingerprint =
            MessageFingerprint(sender, message.senderName, message.text, message.hasMedia)
        return incoming
            .selectPeriod(message.timestamp - DAY_MS, message.timestamp + 2 * 60_000)
            .filter { it.type == IncomingMessageType.SMS || it.type == IncomingMessageType.MMS_DOWNLOADED }
            .any {
                MessageDeduplicator.isSame(
                    MessageFingerprint(it.sender, null, it.contentPreview),
                    fingerprint
                )
            }
    }

    private fun holdMs(message: NotificationMessage): Long = when {
        message.hasMedia -> HOLD_MEDIA_MS
        message.isGroup -> HOLD_GROUP_MS
        else -> HOLD_MS
    }

    @Synchronized
    private fun claim(key: String): Boolean =
        key !in settings.processed && inProgress.add(key)

    @Synchronized
    private fun markProcessed(key: String) {
        settings.processed = (settings.processed + key).takeLast(MAX_PROCESSED)
        inProgress -= key
    }

    private fun fingerprint(message: NotificationMessage): String =
        MessageDigest.getInstance("SHA-256")
            .digest(
                listOf(
                    message.groupName.orEmpty(),
                    message.senderUri ?: message.senderName,
                    message.timestamp.toString(),
                    message.text,
                ).joinToString("\u0000").toByteArray()
            )
            .take(16)
            .joinToString("") { "%02x".format(it) }

    companion object {
        const val GOOGLE_MESSAGES = "com.google.android.apps.messaging"

        private const val MODULE_NAME = "rcs"
        private const val HOLD_MS = 3_000L

        /** Group texts on SMS are MMS, which are stored a little later than their notification. */
        private const val HOLD_GROUP_MS = 5_000L
        private const val HOLD_MEDIA_MS = 8_000L
        private const val MAX_PROCESSED = 300
        private const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}
