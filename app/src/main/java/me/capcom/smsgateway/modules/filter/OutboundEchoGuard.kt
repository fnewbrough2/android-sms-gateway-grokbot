package me.capcom.smsgateway.modules.filter

import java.util.ArrayDeque

/**
 * Remembers texts this phone just sent, so a copy that comes back inbound can be ignored.
 *
 * The match needs the same text, ignoring case and surrounding space, and the same number or
 * conversation. The time counts from when the text was really sent.
 * A reply that merely happens to use the same words, from someone else, is kept.
 */
class OutboundEchoGuard {
    private val recent = ArrayDeque<Echo>()

    fun record(phones: List<String>, text: String?, at: Long = System.currentTimeMillis()) {
        val body = normalize(text) ?: return
        add(phones.filter { it.isNotBlank() }.map { Echo(it.trim(), null, body, at) }, at)
    }

    /**
     * Remembers a reply typed into a notification.
     *
     * @param title names the other person in a chat with one person. An SMS copy has no key.
     */
    fun recordReply(
        conversationKey: String,
        title: String?,
        text: String?,
        at: Long = System.currentTimeMillis(),
    ) {
        val body = normalize(text) ?: return
        add(listOf(Echo(title?.trim()?.ifEmpty { null }, conversationKey, body, at)), at)
    }

    fun isEcho(facts: MessageFacts, now: Long = System.currentTimeMillis()): Boolean {
        val body = normalize(facts.text) ?: return false
        synchronized(recent) {
            return recent.any { echo ->
                now - echo.at in 0..WINDOW_MS && echo.text == body && isSameParty(echo, facts)
            }
        }
    }

    private fun isSameParty(echo: Echo, facts: MessageFacts): Boolean {
        val keys = listOfNotNull(facts.conversationKey, facts.linked?.key).map(String::trim).filter(String::isNotEmpty)
        if (echo.conversationKey != null && keys.isNotEmpty()) return echo.conversationKey in keys

        val party = echo.party ?: return false
        val sender = facts.sender?.trim()?.ifEmpty { null } ?: return false
        return SenderMatcher.samePhone(party, sender) || party.equals(sender, ignoreCase = true)
    }

    private fun add(echoes: List<Echo>, at: Long) = synchronized(recent) {
        evict(at)
        echoes.forEach(recent::addLast)
        while (recent.size > MAX_ENTRIES) recent.removeFirst()
    }

    private fun evict(now: Long) {
        val cutoff = now - MAX_WINDOW_MS
        while (recent.isNotEmpty() && recent.first().at < cutoff) recent.removeFirst()
    }

    private fun normalize(text: String?): String? = text?.trim()?.lowercase()?.ifEmpty { null }

    private data class Echo(
        /** Number or name of the other side. */
        val party: String?,
        val conversationKey: String?,
        val text: String,
        val at: Long,
    )

    companion object {
        const val WINDOW_MS = 120_000L
        private const val MAX_WINDOW_MS = 10 * 60_000L
        private const val MAX_ENTRIES = 50
    }
}
