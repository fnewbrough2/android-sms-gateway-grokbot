package me.capcom.smsgateway.modules.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationReplyRegistryTest {
    private var now = 1_000L
    private val registry = ConversationReplyRegistry(maxEntries = 2, ttlMillis = 1_000, clock = { now })

    private fun handle(
        key: String,
        title: String?,
        notificationKey: String = key,
        group: Boolean = true,
        send: (String) -> Boolean = { true },
    ) = ConversationReplyRegistry.Handle(
        conversationKey = key,
        conversationTitle = title,
        isGroupConversation = group,
        notificationKey = notificationKey,
        cachedAt = now,
        send = send,
    )

    @Test
    fun `a key finds the handle and a title matches ignoring case`() {
        registry.put(handle("conv-family", " Family "))
        assertEquals("conv-family", registry.find("conv-family", null)?.conversationKey)
        assertEquals("conv-family", registry.find(null, "family")?.conversationKey)
        assertEquals("conv-family", registry.find("  conv-family  ", "Other")?.conversationKey)
        assertNull(registry.find(null, "other"))
    }

    @Test
    fun `a removed notification and an expired handle are dropped`() {
        registry.put(handle("conv-family", "Family", notificationKey = "n-1"))
        registry.removeByNotificationKey("n-1")
        assertNull(registry.find("conv-family", "Family"))
        assertEquals(0, registry.size())

        registry.put(handle("conv-trip", "Trip"))
        now += 1_001
        assertNull(registry.find("conv-trip", "Trip"))
        assertEquals(0, registry.size())
    }

    @Test
    fun `the oldest handle is evicted when the registry is full`() {
        registry.put(handle("a", "One"))
        now += 10
        registry.put(handle("b", "Two"))
        now += 10
        registry.put(handle("c", "Three"))
        assertNull(registry.find("a", "One"))
        assertEquals("b", registry.find("b", null)?.conversationKey)
        assertEquals("c", registry.find(null, "three")?.conversationKey)
        assertEquals(2, registry.size())
    }

    @Test
    fun `replacing a conversation refreshes it and keeps one entry`() {
        var sent: String? = null
        registry.put(handle("conv-family", "Family") { false })
        registry.put(handle("conv-family", "Family renamed") { text ->
            sent = text
            true
        })
        val found = registry.find(null, "Family renamed")
        assertTrue(found!!.send("On my way"))
        assertEquals("On my way", sent)
        assertEquals(1, registry.size())
    }
}
