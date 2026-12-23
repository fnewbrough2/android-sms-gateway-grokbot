package me.capcom.smsgateway.modules.filter

import java.util.ArrayDeque

/**
 * Remembers texts this phone just sent, so a copy that comes back inbound can be ignored.
 *
 * The match needs the same number and the same text, ignoring case and surrounding space.
 * A reply that merely happens to use the same words, from someone else, is kept.
 */
class OutboundEchoGuard {
    private val recent = ArrayDeque<Echo>()

    fun record(phones: List<String>, text: String?, at: Long = System.currentTimeMillis()) {
        val body = normalize(text) ?: return
        synchronized(recent) {
            evict(at)
            phones.forEach { phone ->
                if (phone.isNotBlank()) recent.addLast(Echo(phone.trim(), body, at))
            }
            while (recent.size > MAX_ENTRIES) recent.removeFirst()
        }
    }

    fun isEcho(facts: MessageFacts, now: Long = System.currentTimeMillis()): Boolean {
        val body = normalize(facts.text) ?: return false
        val sender = facts.sender?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        synchronized(recent) {
            return recent.any { echo ->
                now - echo.at in 0..WINDOW_MS &&
                    echo.text == body &&
                    (SenderMatcher.samePhone(echo.phone, sender) ||
                        echo.phone.equals(sender, ignoreCase = true))
            }
        }
    }

    private fun evict(now: Long) {
        val cutoff = now - MAX_WINDOW_MS
        while (recent.isNotEmpty() && recent.first().at < cutoff) recent.removeFirst()
    }

    private fun normalize(text: String?): String? = text?.trim()?.lowercase()?.ifEmpty { null }

    private data class Echo(val phone: String, val text: String, val at: Long)

    companion object {
        const val WINDOW_MS = 120_000L
        private const val MAX_WINDOW_MS = 10 * 60_000L
        private const val MAX_ENTRIES = 50
    }
}
