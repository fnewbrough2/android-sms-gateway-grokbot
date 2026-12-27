package me.capcom.smsgateway.modules.webhooks.db

import androidx.lifecycle.LiveData
import androidx.lifecycle.distinctUntilChanged
import com.aventrix.jnanoid.jnanoid.NanoIdUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.capcom.smsgateway.modules.webhooks.WebhookPayloadStorage
import me.capcom.smsgateway.modules.webhooks.delivery.DeliveryResult
import me.capcom.smsgateway.modules.webhooks.delivery.SmsBatch
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDestination
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import kotlin.random.Random

/**
 * Repository for webhook queue operations.
 * Provides business logic and a clean API for the rest of the application.
 */
class WebhookQueueRepository(
    private val dao: WebhookQueueDao,
    private val payloadStorage: WebhookPayloadStorage,
    /** Added to a delay, so that phones that failed together don't all come back together. */
    private val jitter: (Long) -> Long = { Random.nextLong(it / JITTER_DIVISOR + 1) },
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /**
     * The most recent webhook queue entries, optionally filtered by status at the SQL level.
     * Bounded by limit; distinct repeated emissions.
     */
    fun selectLast(limit: Int, status: WebhookStatus? = null) =
        dao.selectLastFiltered(limit, status?.value).distinctUntilChanged()

    fun observeLastDeliveries() = dao.observeLastDeliveries()

    /**
     * Get queue statistics summary. Full-table aggregate, runs off the main thread.
     */
    suspend fun getQueueStatistics(): WebhookQueueStatistics {
        return withContext(Dispatchers.IO) {
            dao.getQueueStatistics()
        }
    }

    fun now(): Long = clock()

    suspend fun getDepth(since: Long): WebhookQueueDepth = dao.getDepth(since)

    suspend fun getBotActivity(since: Long): List<BotActivity> = dao.getBotActivity(since)

    /**
     * Enqueue a new webhook event for processing.
     *
     * @param delayMs how long it is held back, so that others can join it
     */
    suspend fun enqueueWebhook(
        destination: WebhookDestination,
        event: String,
        payload: String,
        delayMs: Long = 0,
    ): String {
        val id = NanoIdUtils.randomNanoId()
        val payloadRef = payloadStorage.save(id, payload)
        val now = clock()

        try {
            dao.insertWebhook(
                WebhookQueueEntity(
                    id = id,
                    url = destination.url,
                    payload = payloadRef,
                    status = WebhookStatus.PENDING,
                    createdAt = now,
                    nextAttempt = now + delayMs,
                    targetId = destination.targetId,
                    webhookId = destination.webhookId,
                    targetName = destination.name,
                    event = event,
                )
            )
        } catch (e: Exception) {
            payloadStorage.delete(id)
            throw e
        }

        return id
    }

    /**
     * Log a delivery that was sent directly and must not be retried, like a test ping.
     */
    suspend fun recordImmediate(
        id: String,
        destination: WebhookDestination,
        event: String,
        result: DeliveryResult,
    ) {
        val now = clock()
        dao.insertWebhook(
            WebhookQueueEntity(
                id = id,
                url = destination.url,
                payload = "",
                status = if (result.isSuccess) {
                    WebhookStatus.COMPLETED
                } else {
                    WebhookStatus.PERMANENTLY_FAILED
                },
                createdAt = now,
                nextAttempt = now,
                lastError = result.error,
                targetId = destination.targetId,
                webhookId = destination.webhookId,
                targetName = destination.name,
                event = event,
                httpCode = result.httpCode,
                latencyMs = result.latencyMs,
                lastAttemptAt = now,
            )
        )
    }

    suspend fun getById(id: String): WebhookQueueEntity? = dao.findById(id)

    /**
     * Get the minimum next_attempt time for all pending/failed webhooks.
     */
    suspend fun getNextAttemptTime(): Long? = dao.getNextAttemptTime()

    suspend fun getDueDestinations(): List<String> = dao.getDueDestinations(clock())

    suspend fun getNextDue(destination: String): WebhookQueueEntity? =
        dao.getNextDue(destination, clock())

    suspend fun getUnsentMessages(targetId: String): List<WebhookQueueEntity> =
        dao.getUnsentMessages(targetId, SmsBatch.MAX_MESSAGES)

    suspend fun getNextUnsentMessageTime(): Long? = dao.getNextUnsentMessageTime()

    suspend fun getAttemptsSince(destination: String, since: Long): List<Long> =
        dao.getAttemptsSince(destination, since)

    /** Puts one new row in the place of [items]. Its retries keep its id and body. */
    suspend fun replaceWithBatch(items: List<WebhookQueueEntity>, payload: String): WebhookQueueEntity {
        val id = NanoIdUtils.randomNanoId()
        val batch = items.first().copy(
            id = id,
            payload = payloadStorage.save(id, payload),
            event = WebHookEvent.SmsBatchReceived.value,
            nextAttempt = clock(),
        )
        try {
            dao.replaceWithBatch(items.map { it.id }, batch)
        } catch (e: Exception) {
            payloadStorage.delete(id)
            throw e
        }
        items.forEach { payloadStorage.delete(it.id) }
        return batch
    }

    /**
     * Claim a webhook. False means that it is no longer waiting to be sent.
     */
    suspend fun startProcessing(webhookId: String): Boolean = dao.markAsProcessing(webhookId) > 0

    /**
     * Store the outcome of an attempt.
     *
     * @return when the next attempt is due, or null when there won't be one
     */
    suspend fun recordResult(webhookId: String, result: DeliveryResult, maxRetries: Int): Long? {
        val now = clock()

        if (result.isSuccess) {
            dao.markAsCompleted(webhookId, result.httpCode, result.latencyMs, now)
            payloadStorage.delete(webhookId)
            return null
        }

        val webhook = dao.getById(webhookId)
        if (!result.retryable || !webhook.canRetry(maxRetries)) {
            // The payload stays until cleanup, so that the user can still retry by hand.
            dao.markAsPermanentlyFailed(
                webhookId, result.error, result.httpCode, result.latencyMs, now
            )
            return null
        }

        val nextAttempt = now + delayMs(webhook.retryCount + 1, result.retryAfterMs)
        dao.markAsFailed(
            webhookId, nextAttempt, result.error, result.httpCode, result.latencyMs, now
        )
        return nextAttempt
    }

    /**
     * Leaves a destination alone after [failures] failed deliveries in a row.
     *
     * @return until when
     */
    suspend fun pause(destination: String, failures: Int, retryAfterMs: Long?): Long {
        val until = clock() + delayMs(failures, retryAfterMs)
        dao.postpone(destination, until)
        return until
    }

    /** @return false when that time is over */
    suspend fun keepPaused(destination: String, until: Long): Boolean {
        if (until <= clock()) return false
        dao.postpone(destination, until)
        return true
    }

    /** Holds everything for a destination back without counting it as a failure. */
    suspend fun postpone(destination: String, until: Long) = dao.postpone(destination, until)

    private fun delayMs(attempt: Int, retryAfterMs: Long?): Long {
        val delay = maxOf(
            backoffDelayMs(attempt),
            (retryAfterMs ?: 0).coerceAtMost(MAX_BACKOFF_MS)
        )
        return delay + jitter(delay)
    }

    suspend fun requeue(id: String): Boolean = dao.requeue(id, clock()) > 0

    suspend fun requeueAllFailed(): Int = dao.requeueAllFailed(clock())

    /**
     * Clean up old webhook entries to prevent database bloat.
     */
    suspend fun cleanupOldEntries(retentionDays: Int = 7) {
        val cutoffTime = clock() - (retentionDays * 24 * 60 * 60 * 1000L)
        // SQLite limits the number of query parameters.
        dao.getOldEntryIds(cutoffTime).chunked(500).forEach { ids ->
            ids.forEach { payloadStorage.delete(it) }
            dao.cleanupOldEntries(ids)
        }
    }

    suspend fun recoverInterrupted() = dao.recoverInterrupted()

    companion object {
        private const val BASE_BACKOFF_MS = 5_000L
        private const val MAX_BACKOFF_MS = 6 * 60 * 60 * 1000L
        private const val JITTER_DIVISOR = 5

        /** 5 s, 10 s, 20 s, ... up to 6 h. */
        fun backoffDelayMs(attempt: Int): Long =
            (BASE_BACKOFF_MS shl (attempt - 1).coerceIn(0, 20)).coerceAtMost(MAX_BACKOFF_MS)
    }
}

/**
 * Extension function to check if webhook can be retried.
 */
fun WebhookQueueEntity.canRetry(maxRetries: Int = 3): Boolean {
    return retryCount < maxRetries && status != WebhookStatus.PERMANENTLY_FAILED
}
