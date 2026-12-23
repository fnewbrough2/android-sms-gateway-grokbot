package me.capcom.smsgateway.modules.filter

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboundEchoGuardTest {
    private val at = 1_000_000L

    @Test
    fun `the same number and text within the window is an echo`() {
        val guard = OutboundEchoGuard()
        guard.record(listOf("+1 (555) 555-0100"), "On my way", at)

        assertTrue(guard.isEcho(MessageFacts("555-555-0100", text = " on my way "), at + 1_000))
        assertFalse(guard.isEcho(MessageFacts("+15555550199", text = "On my way"), at + 1_000))
        assertFalse(guard.isEcho(MessageFacts("555-555-0100", text = "Something else"), at + 1_000))
        assertFalse(guard.isEcho(MessageFacts("555-555-0100", text = "On my way"), at + OutboundEchoGuard.WINDOW_MS + 1))
        assertFalse(guard.isEcho(MessageFacts("555-555-0100", text = null), at + 1_000))
    }

    @Test
    fun `a blank outbound is not remembered`() {
        val guard = OutboundEchoGuard()
        guard.record(listOf("+15555550100"), "   ", at)
        assertFalse(guard.isEcho(MessageFacts("+15555550100", text = ""), at + 1))
    }
}
