package me.capcom.smsgateway.modules.routing

/**
 * The reply action of a notification that is on screen now.
 *
 * The [Handle.send] function closes over a [android.app.PendingIntent]. Those cannot be written
 * to disk and must not be: this registry is memory only, bounded, and dropped when the
 * notification goes away or the entry gets old.
 */
class ConversationReplyRegistry(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Handle(
        val conversationKey: String,
        val conversationTitle: String?,
        val isGroupConversation: Boolean,
        /** [android.service.notification.StatusBarNotification.getKey], used when it is removed. */
        val notificationKey: String,
        val cachedAt: Long,
        val send: (String) -> Boolean,
    )

    private val lock = Any()
    private val entries = LinkedHashMap<String, Handle>()

    fun put(handle: Handle) {
        synchronized(lock) {
            evictExpired(clock())
            entries.entries.removeIf { it.value.notificationKey == handle.notificationKey }
            entries.remove(handle.conversationKey)
            entries[handle.conversationKey] = handle
            while (entries.size > maxEntries) {
                val oldest = entries.entries.first()
                entries.remove(oldest.key)
            }
        }
    }

    fun removeByNotificationKey(notificationKey: String) {
        synchronized(lock) {
            entries.entries.removeIf { it.value.notificationKey == notificationKey }
        }
    }

    /**
     * The conversation key wins. Otherwise the newest entry whose title matches, ignoring case
     * and surrounding spaces.
     */
    fun find(conversationKey: String?, conversationTitle: String?): Handle? {
        synchronized(lock) {
            evictExpired(clock())
            val key = conversationKey?.trim().orEmpty()
            if (key.isNotEmpty()) entries[key]?.let { return it }
            val title = GroupNames.key(conversationTitle)
            if (title.isEmpty()) return null
            return entries.values.lastOrNull { GroupNames.same(it.conversationTitle, title) }
        }
    }

    fun size(): Int = synchronized(lock) {
        evictExpired(clock())
        entries.size
    }

    private fun evictExpired(now: Long) {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().value.cachedAt > ttlMillis) iterator.remove()
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 48
        const val DEFAULT_TTL_MILLIS = 30 * 60 * 1000L
    }
}
