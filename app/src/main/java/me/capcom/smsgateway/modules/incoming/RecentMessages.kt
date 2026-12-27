package me.capcom.smsgateway.modules.incoming

import me.capcom.smsgateway.modules.filter.MessageFacts
import me.capcom.smsgateway.modules.filter.SenderMatcher
import me.capcom.smsgateway.modules.incoming.db.IncomingMessage
import me.capcom.smsgateway.modules.incoming.db.IncomingMessageType
import me.capcom.smsgateway.modules.webhooks.payload.RecentMessage
import java.util.Date

/** The messages that came before one in the same conversation. */
object RecentMessages {
    const val MAX_MESSAGES = 5
    const val MAX_TEXT = 300
    const val WINDOW_MS = 24 * 60 * 60 * 1000L

    private val WITH_TEXT =
        setOf(IncomingMessageType.SMS, IncomingMessageType.RCS, IncomingMessageType.MMS_DOWNLOADED)

    /**
     * @param earlier of the time before the message, in any order
     * @return at most [MAX_MESSAGES], oldest first
     */
    fun of(facts: MessageFacts, earlier: List<IncomingMessage>): List<RecentMessage> = earlier
        .filter { it.type in WITH_TEXT && wasForwarded(it) && isSameConversation(it, facts) }
        .sortedBy { it.createdAt }
        .takeLast(MAX_MESSAGES)
        .map { RecentMessage(it.sender, shorten(it.contentPreview), Date(it.createdAt)) }

    /** What the user's filters kept on the phone stays there. */
    private fun wasForwarded(message: IncomingMessage) = message.dropReason == null && message.forwardedTo != null

    /**
     * An SMS has no conversation key, and its sender may also write in groups. Only messages that
     * are certain to be from the same conversation count.
     */
    private fun isSameConversation(message: IncomingMessage, facts: MessageFacts): Boolean {
        if (message.conversationKey != null) return message.conversationKey == facts.conversationKey
        if (facts.isGroupConversation || message.conversationTitle != null) return false
        val sender = facts.sender ?: return false
        return SenderMatcher.samePhone(message.sender, sender) || message.sender.equals(sender, ignoreCase = true)
    }

    private fun shorten(text: String): String {
        if (text.length <= MAX_TEXT) return text
        // Half of an emoji is not a character.
        val end = if (text[MAX_TEXT - 1].isHighSurrogate()) MAX_TEXT - 1 else MAX_TEXT
        return text.take(end) + "…"
    }
}
