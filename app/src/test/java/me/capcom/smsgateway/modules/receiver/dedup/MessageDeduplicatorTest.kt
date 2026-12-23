package me.capcom.smsgateway.modules.receiver.dedup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageDeduplicatorTest {
    private var now = 1_000_000L
    private val deduplicator = MessageDeduplicator(clock = { now })

    private fun duplicate(
        channel: MessageChannel,
        sender: String = "+15551234567",
        text: String? = "Atlas: on my way",
        senderName: String? = null,
        hasMedia: Boolean = false,
    ) = deduplicator.isDuplicate(channel, MessageFingerprint(sender, senderName, text, hasMedia))

    @Test
    fun `sms and its notification count once in either order`() {
        assertFalse(duplicate(MessageChannel.SmsBroadcast))
        assertTrue(duplicate(MessageChannel.Notification))

        assertFalse(duplicate(MessageChannel.Notification, text = "second"))
        assertTrue(duplicate(MessageChannel.SmsBroadcast, text = "second"))
    }

    @Test
    fun `the window ends after 30 seconds`() {
        assertFalse(duplicate(MessageChannel.SmsBroadcast))
        now += 30_000
        assertTrue(duplicate(MessageChannel.Notification))

        assertFalse(duplicate(MessageChannel.SmsBroadcast, text = "later"))
        now += 30_001
        assertFalse(duplicate(MessageChannel.Notification, text = "later"))
    }

    @Test
    fun `the window can change while it runs`() {
        var windowMs = 30_000L
        val changing = MessageDeduplicator(window = { windowMs }, clock = { now })
        val message = MessageFingerprint("+15551234567", null, "hi")

        assertFalse(changing.isDuplicate(MessageChannel.SmsBroadcast, message))
        now += 45_000
        windowMs = 60_000
        assertTrue(changing.isDuplicate(MessageChannel.Notification, message))
    }

    @Test
    fun `a message on three channels counts once`() {
        assertFalse(duplicate(MessageChannel.SmsBroadcast))
        assertTrue(duplicate(MessageChannel.SmsProvider))
        assertTrue(duplicate(MessageChannel.Notification))
    }

    @Test
    fun `the same text sent twice counts twice`() {
        assertFalse(duplicate(MessageChannel.SmsBroadcast, text = "ok"))
        assertFalse(duplicate(MessageChannel.SmsBroadcast, text = "ok"))
        assertTrue(duplicate(MessageChannel.Notification, text = "ok"))
        assertTrue(duplicate(MessageChannel.Notification, text = "ok"))
        assertFalse(duplicate(MessageChannel.Notification, text = "ok"))
    }

    @Test
    fun `number formatting and country code don't matter`() {
        assertFalse(duplicate(MessageChannel.SmsBroadcast, sender = "+1 (555) 123-4567"))
        assertTrue(duplicate(MessageChannel.Notification, sender = "5551234567"))
    }

    @Test
    fun `whitespace, unicode form and invisible characters don't matter`() {
        assertFalse(duplicate(MessageChannel.SmsBroadcast, text = "Cafe\u0301  at\n5 \u2764\uFE0F "))
        assertTrue(duplicate(MessageChannel.Notification, text = "\u200ECafé at 5 \u2764"))
    }

    @Test
    fun `other senders and other texts are other messages`() {
        assertFalse(duplicate(MessageChannel.SmsBroadcast))
        assertFalse(duplicate(MessageChannel.Notification, sender = "+15559999999"))
        assertFalse(duplicate(MessageChannel.Notification, text = "Atlas: almost there"))
    }

    @Test
    fun `a contact name matches the number of the sms`() {
        assertFalse(duplicate(MessageChannel.SmsBroadcast))
        assertTrue(duplicate(MessageChannel.Notification, sender = "Atlas"))
    }

    @Test
    fun `two people with the same name stay apart`() {
        assertFalse(duplicate(MessageChannel.SmsBroadcast, sender = "+15551111111", senderName = "Mum"))
        assertFalse(duplicate(MessageChannel.Notification, sender = "+15552222222", senderName = "Mum"))
    }

    @Test
    fun `a notification that Android cut short still matches`() {
        val text = "word ".repeat(400).trim()
        assertFalse(duplicate(MessageChannel.SmsBroadcast, text = text))
        assertTrue(duplicate(MessageChannel.Notification, text = text.take(1000) + "…"))
    }

    @Test
    fun `an mms after its notification still delivers the photo`() {
        assertFalse(duplicate(MessageChannel.Notification, text = "Photo", hasMedia = true))
        assertFalse(duplicate(MessageChannel.Mms, text = null, hasMedia = true))
    }

    @Test
    fun `a notification after its mms is dropped`() {
        assertFalse(duplicate(MessageChannel.Mms, text = null, hasMedia = true))
        assertTrue(duplicate(MessageChannel.Notification, text = "Photo", hasMedia = true))
    }

    @Test
    fun `the buffer drops the oldest message when it is full`() {
        val small = MessageDeduplicator(capacity = 2, clock = { now })
        fun check(channel: MessageChannel, text: String) =
            small.isDuplicate(channel, MessageFingerprint("+15551234567", null, text))

        listOf("a", "b", "c").forEach { check(MessageChannel.SmsBroadcast, it) }

        assertTrue(check(MessageChannel.Notification, "b"))
        assertTrue(check(MessageChannel.Notification, "c"))
        assertFalse(check(MessageChannel.Notification, "a"))
    }

    @Test
    fun `messages from before a restart are remembered`() {
        deduplicator.seed(
            setOf(MessageChannel.SmsBroadcast, MessageChannel.SmsProvider),
            MessageFingerprint("+15551234567", null, "Atlas: on my way"),
            seenAt = now - 10_000
        )
        assertTrue(duplicate(MessageChannel.Notification))
    }
}
