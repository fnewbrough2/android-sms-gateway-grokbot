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

    private fun find(key: String?, title: String?) =
        (registry.find(key, title) as? ConversationReplyRegistry.Match.Found)?.handle

    @Test
    fun `a key that is gone never falls back to the title`() {
        registry.put(handle("conv-other", "Family"))

        assertNull(find("conv-family", "Family"))
        assertEquals("conv-other", find(null, "Family")?.conversationKey)
    }

    @Test
    fun `a title that two conversations share is ambiguous`() {
        registry.put(handle("conv-1", "Family"))
        registry.put(handle("conv-2", " family"))

        assertEquals(ConversationReplyRegistry.Match.Ambiguous, registry.find(null, "Family"))
        assertEquals("conv-1", find("conv-1", "Family")?.conversationKey)
    }

    @Test
    fun `removing a dead handle keeps the one that replaced it`() {
        val dead = handle("conv-family", "Family")
        registry.put(dead)
        registry.put(handle("conv-family", "Family"))

        registry.remove(dead)

        assertEquals(1, registry.size())
    }

    @Test
    fun `a key finds the handle and a title matches ignoring case`() {
        registry.put(handle("conv-family", " Family "))
        assertEquals("conv-family", find("conv-family", null)?.conversationKey)
        assertEquals("conv-family", find(null, "family")?.conversationKey)
        assertEquals("conv-family", find("  conv-family  ", "Other")?.conversationKey)
        assertNull(find(null, "other"))
    }

    @Test
    fun `a removed notification and an expired handle are dropped`() {
        registry.put(handle("conv-family", "Family", notificationKey = "n-1"))
        registry.removeByNotificationKey("n-1")
        assertNull(find("conv-family", "Family"))
        assertEquals(0, registry.size())

        registry.put(handle("conv-trip", "Trip"))
        now += 1_001
        assertNull(find("conv-trip", "Trip"))
        assertEquals(0, registry.size())
    }

    @Test
    fun `the oldest handle is evicted when the registry is full`() {
        registry.put(handle("a", "One"))
        now += 10
        registry.put(handle("b", "Two"))
        now += 10
        registry.put(handle("c", "Three"))
        assertNull(find("a", "One"))
        assertEquals("b", find("b", null)?.conversationKey)
        assertEquals("c", find(null, "three")?.conversationKey)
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
        val found = find(null, "Family renamed")
        assertTrue(found!!.send("On my way"))
        assertEquals("On my way", sent)
        assertEquals(1, registry.size())
    }
}
