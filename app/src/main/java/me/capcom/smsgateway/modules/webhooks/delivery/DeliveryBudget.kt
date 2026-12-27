package me.capcom.smsgateway.modules.webhooks.delivery

import me.capcom.smsgateway.modules.webhooks.db.WebhookQueueEntity
import me.capcom.smsgateway.modules.webhooks.db.WebhookQueueRepository
import java.util.concurrent.ConcurrentHashMap

/**
 * Counts the requests to each destination in the last 60 minutes.
 *
 * Every attempt counts, because the receiver counts it too. The times are kept in memory, and after
 * a restart they come from the delivery log, which has the last attempt of each event.
 */
class DeliveryBudget(private val repository: WebhookQueueRepository) {
    /** By [WebhookQueueEntity.destinationKey], oldest first. */
    private val attempts = ConcurrentHashMap<String, ArrayDeque<Long>>()

    /** @return when the next request is allowed, or null when it is allowed now */
    suspend fun blockedUntil(destination: String, maxPerHour: Int): Long? {
        if (maxPerHour <= 0) return null
        val now = repository.now()
        val times = timesOf(destination)
        synchronized(times) {
            evict(times, now)
            // After a change to a smaller limit, more than one has to expire.
            return if (times.size < maxPerHour) null else times[times.size - maxPerHour] + WINDOW_MS
        }
    }

    suspend fun record(destination: String) {
        val now = repository.now()
        val times = timesOf(destination)
        synchronized(times) {
            evict(times, now)
            times.addLast(now)
        }
    }

    private suspend fun timesOf(destination: String): ArrayDeque<Long> {
        attempts[destination]?.let { return it }
        val logged = repository.getAttemptsSince(destination, repository.now() - WINDOW_MS)
        return attempts.putIfAbsent(destination, ArrayDeque(logged)) ?: attempts.getValue(destination)
    }

    /** A time in the future is from before the clock was set back, and would never expire. */
    private fun evict(times: ArrayDeque<Long>, now: Long) {
        times.removeAll { it <= now - WINDOW_MS || it > now }
    }

    companion object {
        const val WINDOW_MS = 60 * 60 * 1000L
    }
}
