package me.capcom.smsgateway.modules.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DirectReplyServiceTest {
    private var now = 10_000L
    private val registry = ConversationReplyRegistry(clock = { now })
    private val sms = mutableListOf<Pair<String, String>>()
    private val service = DirectReplyService(registry) { phone, text -> sms += phone to text }

    private fun handle(
        key: String,
        title: String,
        group: Boolean = false,
        send: (String) -> Boolean = { true },
    ) = ConversationReplyRegistry.Handle(
        conversationKey = key,
        conversationTitle = title,
        isGroupConversation = group,
        notificationKey = key,
        cachedAt = now,
        send = send,
    )

    @Test
    fun `an open conversation is answered through its reply action`() {
        registry.put(handle("conv-family", "Family", group = true) { it == "On my way" })

        val result = service.reply("On my way", null, " family ", null)
        assertEquals(200, result.httpStatus)
        assertEquals(DirectReplyService.VIA_REMOTE_INPUT, result.via)
        assertEquals("conv-family", result.conversationKey)
        assertEquals(emptyList<Pair<String, String>>(), sms)
    }

    @Test
    fun `a missing group handle does not invent an sms`() {
        val result = service.reply("hello", null, "Family", null)
        assertEquals(410, result.httpStatus)
        assertEquals(DirectReplyService.STATUS_EXPIRED, result.status)
        assertNull(result.via)
        assertEquals(emptyList<Pair<String, String>>(), sms)
    }

    @Test
    fun `a one to one number is used when the reply handle has expired`() {
        val result = service.reply("hello", "conv-old", null, "+15555550100")
        assertEquals(200, result.httpStatus)
        assertEquals(DirectReplyService.VIA_SMS, result.via)
        assertEquals(listOf("+15555550100" to "hello"), sms)
    }

    @Test
    fun `a failed reply action falls back to sms for a phone number`() {
        registry.put(handle("conv-ada", "Ada") { false })
        val result = service.reply("hello", "conv-ada", null, "555-555-0100")
        assertEquals(DirectReplyService.VIA_SMS, result.via)
        assertEquals("555-555-0100", sms.single().first)
    }

    @Test
    fun `blank text is refused`() {
        val result = service.reply("  ", "conv-family", null, "+15555550100")
        assertEquals(400, result.httpStatus)
        assertEquals(emptyList<Pair<String, String>>(), sms)
    }
}
