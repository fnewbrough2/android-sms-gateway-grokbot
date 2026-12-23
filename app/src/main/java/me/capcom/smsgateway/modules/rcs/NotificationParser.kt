package me.capcom.smsgateway.modules.rcs

import android.app.Notification
import android.content.res.Resources
import androidx.core.app.NotificationCompat
import androidx.core.app.Person

data class NotificationMessage(
    /** `tel:` or contact URI from the notification, when Google Messages provides one. */
    val senderUri: String?,
    val senderName: String,
    val text: String,
    val timestamp: Long,
    val isGroup: Boolean,
    val groupName: String?,
    val hasMedia: Boolean,
    /** Title of the thread, including a direct chat when Messages sets one. */
    val conversationTitle: String? = null,
    /** [android.app.Notification.getShortcutId] when Messages set one. */
    val conversationKey: String? = null,
    /** True when the notification has a [android.app.RemoteInput] reply action. */
    val replyCapable: Boolean = false,
)

sealed class ParseResult {
    data class Messages(val messages: List<NotificationMessage>) : ParseResult()

    /** Android hides the text of notifications that contain one-time codes from listeners. */
    data object Redacted : ParseResult()

    data object NotAMessage : ParseResult()
}

/** Turns a Google Messages notification into the incoming messages it shows. */
object NotificationParser {
    /** The English text of `redacted_notification_message`, for devices without that resource. */
    private const val REDACTED_TEXT = "Sensitive notification content hidden"

    fun parse(
        notification: Notification,
        postTime: Long,
        redactedTexts: Set<String> = redactedTexts(),
    ): ParseResult {
        val ignoredFlags = Notification.FLAG_GROUP_SUMMARY or
                Notification.FLAG_ONGOING_EVENT or
                Notification.FLAG_FOREGROUND_SERVICE
        if (notification.flags and ignoredFlags != 0) return ParseResult.NotAMessage

        val style = NotificationCompat.MessagingStyle
            .extractMessagingStyleFromNotification(notification)

        val conversationKey = notification.shortcutId?.takeIf { it.isNotBlank() }
        val replyCapable = NotificationReplies.hasReply(notification)
        val messages = when {
            style != null -> parseStyle(style, postTime, conversationKey, replyCapable)
            notification.category == Notification.CATEGORY_MESSAGE ->
                listOfNotNull(parsePlain(notification, postTime, conversationKey, replyCapable))

            else -> return ParseResult.NotAMessage
        }

        val visible = messages.filter { it.text.trim() !in redactedTexts }
        return when {
            visible.isNotEmpty() -> ParseResult.Messages(visible)
            messages.isNotEmpty() -> ParseResult.Redacted
            else -> ParseResult.NotAMessage
        }
    }

    private fun parseStyle(
        style: NotificationCompat.MessagingStyle,
        postTime: Long,
        conversationKey: String?,
        replyCapable: Boolean,
    ): List<NotificationMessage> {
        val title = style.conversationTitle?.toString()?.trim()?.ifEmpty { null }

        return style.messages.mapNotNull { message ->
            // Replies typed into the notification have no sender, or the phone's owner.
            val person = message.person ?: return@mapNotNull null
            if (isOwner(person, style.user)) return@mapNotNull null

            val hasMedia = message.dataMimeType != null
            val text = message.text?.toString().orEmpty()
            if (text.isBlank() && !hasMedia) return@mapNotNull null

            NotificationMessage(
                senderUri = person.uri,
                senderName = person.name?.toString()?.trim()?.ifEmpty { null }
                    ?: title
                    ?: return@mapNotNull null,
                text = text,
                timestamp = message.timestamp.takeIf { it > 0 } ?: postTime,
                isGroup = style.isGroupConversation,
                groupName = title.takeIf { style.isGroupConversation },
                hasMedia = hasMedia,
                conversationTitle = title,
                conversationKey = conversationKey,
                replyCapable = replyCapable,
            )
        }
    }

    private fun isOwner(person: Person, owner: Person): Boolean = when {
        person.key != null && owner.key != null -> person.key == owner.key
        person.uri != null && owner.uri != null -> person.uri == owner.uri
        // A URI means a contact, who may well have the same name as the owner.
        person.uri != null -> false
        else -> !owner.name.isNullOrBlank() && person.name?.toString() == owner.name?.toString()
    }

    private fun parsePlain(
        notification: Notification,
        postTime: Long,
        conversationKey: String?,
        replyCapable: Boolean,
    ): NotificationMessage? {
        val extras = notification.extras ?: return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()
        if (title.isNullOrEmpty() || text.isNullOrBlank()) return null

        return NotificationMessage(
            senderUri = null,
            senderName = title,
            text = text,
            timestamp = notification.`when`.takeIf { it > 0 } ?: postTime,
            isGroup = false,
            groupName = null,
            hasMedia = false,
            conversationTitle = null,
            conversationKey = conversationKey,
            replyCapable = replyCapable,
        )
    }

    private fun redactedTexts(): Set<String> {
        val resources = Resources.getSystem()
        val id = resources.getIdentifier("redacted_notification_message", "string", "android")
        val localized = if (id != 0) runCatching { resources.getString(id) }.getOrNull() else null
        return setOfNotNull(REDACTED_TEXT, localized)
    }
}
