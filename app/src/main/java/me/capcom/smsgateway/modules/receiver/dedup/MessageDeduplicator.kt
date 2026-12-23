package me.capcom.smsgateway.modules.receiver.dedup

import me.capcom.smsgateway.modules.filter.SenderMatcher
import java.text.Normalizer

/** The ways one and the same message can reach the app. */
enum class MessageChannel {
    SmsBroadcast,
    SmsProvider,
    Mms,
    Notification,
}

data class MessageFingerprint(
    val sender: String,
    val senderName: String?,
    val text: String?,
    val hasMedia: Boolean = false,
)

/**
 * Remembers the messages of the last [window] milliseconds and recognizes one that comes in a second time
 * through another channel.
 *
 * A channel reports each message once, so the same text twice on the same channel is two messages
 * that happen to be equal ("ok", "ok") and both are kept.
 *
 * Not thread-safe, callers must hold a lock.
 */
class MessageDeduplicator(
    private val window: () -> Long = { DEFAULT_WINDOW_MS },
    private val capacity: Int = CAPACITY,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry(
        val sender: String,
        val senderName: String?,
        val text: String,
        val hasMedia: Boolean,
        val firstChannel: MessageChannel,
        val seenAt: Long,
    ) {
        val channels = mutableSetOf(firstChannel)
    }

    private val entries = ArrayDeque<Entry>()

    /** @property seenOn the channels that delivered the same message before */
    data class Verdict(val isDuplicate: Boolean, val seenOn: Set<MessageChannel>)

    /** @return true when the message was already seen on another channel */
    fun isDuplicate(channel: MessageChannel, message: MessageFingerprint): Boolean =
        check(channel, message).isDuplicate

    fun check(channel: MessageChannel, message: MessageFingerprint): Verdict {
        val now = clock()
        prune(now)

        val text = normalize(message.text)
        val candidates = entries.filter { channel !in it.channels }
        val match = candidates.find { senderMatches(it, message) && contentMatches(it, channel, message, text) }
            ?: candidates.find { senderIsUnclear(it, message) && textMatches(it.text, text) }

        if (match != null) {
            val seenOn = match.channels.toSet()
            match.channels += channel
            // The notification only showed that there is a photo, the MMS has the photo itself.
            val addsMedia = channel == MessageChannel.Mms && message.hasMedia &&
                    match.firstChannel == MessageChannel.Notification
            return Verdict(!addsMedia, seenOn)
        }

        remember(channel, message, now)
        return Verdict(false, emptySet())
    }

    /** Adds a message that was handled before this process started. */
    fun seed(channels: Set<MessageChannel>, message: MessageFingerprint, seenAt: Long) {
        if (channels.isEmpty() || clock() - seenAt > window()) return
        remember(channels.first(), message, seenAt)
        entries.last().channels += channels
    }

    private fun remember(channel: MessageChannel, message: MessageFingerprint, seenAt: Long) {
        if (entries.size >= capacity) entries.removeFirst()
        entries += Entry(
            message.sender,
            message.senderName,
            normalize(message.text),
            message.hasMedia,
            channel,
            seenAt
        )
    }

    private fun prune(now: Long) {
        val windowMs = window()
        entries.removeAll { now - it.seenAt > windowMs || it.seenAt > now + windowMs }
    }

    private fun contentMatches(
        entry: Entry,
        channel: MessageChannel,
        message: MessageFingerprint,
        text: String,
    ): Boolean {
        // A photo shows up as "Photo" or similar in the notification, so its text can't match.
        val isMediaPair = entry.hasMedia && message.hasMedia &&
                (channel == MessageChannel.Mms || channel == MessageChannel.Notification)
        return isMediaPair || textMatches(entry.text, text)
    }

    companion object {
        private const val DEFAULT_WINDOW_MS = 30_000L
        private const val CAPACITY = 200

        /** Android cuts long texts in notifications. */
        private const val TRUNCATED_LENGTH = 900

        private val INVISIBLE = Regex("[\\p{Cf}\\uFE0E\\uFE0F]")
        private val WHITESPACE = Regex("[\\s\\p{Z}]+")

        fun normalize(text: String?): String =
            Normalizer.normalize(text.orEmpty(), Normalizer.Form.NFKC)
                .replace(INVISIBLE, "")
                .replace(WHITESPACE, " ")
                .trim()

        /** Whether two messages could be the same one, for lookups outside of the time window. */
        fun isSame(a: MessageFingerprint, b: MessageFingerprint): Boolean {
            val entry = Entry(a.sender, a.senderName, normalize(a.text), a.hasMedia, MessageChannel.SmsProvider, 0)
            return (senderMatches(entry, b) || senderIsUnclear(entry, b)) &&
                    textMatches(entry.text, normalize(b.text))
        }

        private fun textMatches(a: String, b: String): Boolean {
            if (a == b) return a.isNotEmpty()
            val (short, long) = if (a.length < b.length) a to b else b to a
            return short.length >= TRUNCATED_LENGTH &&
                    long.startsWith(short.trimEnd('…', '.').trimEnd())
        }

        private fun senderMatches(entry: Entry, message: MessageFingerprint): Boolean {
            if (SenderMatcher.samePhone(entry.sender, message.sender)) return true
            if (entry.sender.equals(message.sender, ignoreCase = true)) return true
            // Two different numbers are two people, even when they have the same name.
            if (SenderMatcher.isPhone(entry.sender) && SenderMatcher.isPhone(message.sender)) return false
            return entry.senderName != null &&
                    entry.senderName.equals(message.senderName, ignoreCase = true)
        }

        /** One side only has a number and the other only a name, so they can't be compared. */
        private fun senderIsUnclear(entry: Entry, message: MessageFingerprint): Boolean =
            SenderMatcher.isPhone(entry.sender) != SenderMatcher.isPhone(message.sender)
    }
}
