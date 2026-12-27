package me.capcom.smsgateway.modules.routing

import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import me.capcom.smsgateway.modules.settings.KeyValueStorage
import me.capcom.smsgateway.modules.settings.get

/** A conversation as its notification names it. */
data class LinkedConversation(val key: String, val title: String?)

/**
 * Which conversation of the messaging app an MMS group is.
 *
 * Android stores the MMS with its own thread id. The group's name, and the way to reply into it,
 * are only in the notification. When both report the same message, the two belong together. The
 * link is stored, because an MMS comes before its notification and needs the link of earlier ones.
 *
 * A bot's reply goes to the linked conversation, so one message is not enough: the same person could
 * have written the same words in two groups. The link counts after [NEEDED] messages in a row.
 */
class MmsThreadLinks(private val storage: KeyValueStorage) {
    private val gson = Gson()

    private data class Link(val thread: String, val key: String, val title: String?, val count: Int)

    @Synchronized
    fun find(threadKey: String?): LinkedConversation? =
        read().find { it.thread == threadKey && it.count >= NEEDED }?.let { LinkedConversation(it.key, it.title) }

    @Synchronized
    fun link(threadKey: String, conversation: LinkedConversation) {
        val saved = read()
        val current = saved.find { it.thread == threadKey }
        val count = if (current?.key == conversation.key) (current.count + 1).coerceAtMost(NEEDED) else 1
        val link = Link(threadKey, conversation.key, conversation.title, count)
        if (link == current) return
        val others = saved.filter { it.thread != threadKey && it.key != conversation.key }
        val links = (others + link).takeLast(MAX_LINKS)
        storage.set(LINKS, gson.toJson(links))
    }

    private fun read(): List<Link> = try {
        gson.fromJson(storage.get<String>(LINKS), Array<Link>::class.java)?.toList().orEmpty()
    } catch (e: JsonSyntaxException) {
        emptyList()
    }

    companion object {
        private const val LINKS = "mms_threads"
        const val NEEDED = 2
        private const val MAX_LINKS = 200
    }
}
