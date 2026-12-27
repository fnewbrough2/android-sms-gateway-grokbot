package me.capcom.smsgateway.modules.webhooks.db

import androidx.lifecycle.LiveData
import androidx.room.*
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for webhook queue operations.
 */
@Dao
interface WebhookQueueDao {

    /**
     * Insert a new webhook event into the queue.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertWebhook(webhook: WebhookQueueEntity)

    /**
     * Get webhook by id.
     */
    @Query("SELECT * FROM webhook_queue WHERE id = :id")
    suspend fun getById(id: String): WebhookQueueEntity

    @Query("SELECT * FROM webhook_queue WHERE id = :id")
    suspend fun findById(id: String): WebhookQueueEntity?

    /**
     * Get the minimum next_attempt time for all pending/failed webhooks.
     */
    @Query("SELECT MIN(next_attempt) FROM webhook_queue WHERE status IN ('pending', 'failed')")
    suspend fun getNextAttemptTime(): Long?

    /** The [WebhookQueueEntity.destinationKey] of every destination with something to send now. */
    @Query(
        """
        SELECT DISTINCT COALESCE(target_id, webhook_id, url) FROM webhook_queue
        WHERE status IN ('pending', 'failed') AND next_attempt <= :now
    """
    )
    suspend fun getDueDestinations(now: Long): List<String>

    /**
     * What is due for one destination. Events that failed before come last among those postponed
     * together, so one that the destination can't handle doesn't hold up the others.
     */
    @Query(
        """
        SELECT * FROM webhook_queue
        WHERE COALESCE(target_id, webhook_id, url) = :destination
            AND status IN ('pending', 'failed') AND next_attempt <= :now
        ORDER BY next_attempt, retry_count, created_at
        LIMIT 1
    """
    )
    suspend fun getNextDue(destination: String, now: Long): WebhookQueueEntity?

    /**
     * Messages of a bot that were never sent, oldest first. A row with an attempt or an error may
     * have reached the bot already, and has to keep its id.
     */
    @Query(
        """
        SELECT * FROM webhook_queue
        WHERE target_id = :targetId AND event = 'sms:received'
            AND status = 'pending' AND last_attempt_at IS NULL AND last_error IS NULL
        ORDER BY created_at, rowid
        LIMIT :limit
    """
    )
    suspend fun getUnsentMessages(targetId: String, limit: Int): List<WebhookQueueEntity>

    /** When the next message that is held back becomes due. */
    @Query(
        """
        SELECT MIN(next_attempt) FROM webhook_queue
        WHERE target_id IS NOT NULL AND event = 'sms:received'
            AND status = 'pending' AND last_attempt_at IS NULL AND last_error IS NULL
    """
    )
    suspend fun getNextUnsentMessageTime(): Long?

    @Query("DELETE FROM webhook_queue WHERE id IN (:ids) AND status = 'pending'")
    suspend fun deletePending(ids: List<String>): Int

    @Transaction
    suspend fun replaceWithBatch(ids: List<String>, batch: WebhookQueueEntity) {
        check(deletePending(ids) == ids.size) { "The messages are not waiting any more" }
        insertWebhook(batch)
    }

    @Query(
        """
        SELECT last_attempt_at FROM webhook_queue
        WHERE COALESCE(target_id, webhook_id, url) = :destination AND last_attempt_at > :since
        ORDER BY last_attempt_at
    """
    )
    suspend fun getAttemptsSince(destination: String, since: Long): List<Long>

    /**
     * Claim a due webhook. Returns 0 when it is no longer waiting to be sent.
     */
    @Query(
        """
        UPDATE webhook_queue 
        SET status = 'processing' 
        WHERE id = :id AND status IN ('pending', 'failed')
    """
    )
    suspend fun markAsProcessing(id: String): Int

    /**
     * Record a failed attempt and set the next one.
     */
    @Query(
        """
        UPDATE webhook_queue 
        SET status = 'failed', 
            retry_count = retry_count + 1, 
            next_attempt = :nextAttempt,
            last_error = :error,
            http_code = :httpCode,
            latency_ms = :latencyMs,
            last_attempt_at = :attemptedAt
        WHERE id = :id
    """
    )
    suspend fun markAsFailed(
        id: String,
        nextAttempt: Long,
        error: String?,
        httpCode: Int?,
        latencyMs: Long,
        attemptedAt: Long,
    )

    @Query(
        """
        UPDATE webhook_queue 
        SET status = 'completed',
            last_error = NULL,
            http_code = :httpCode,
            latency_ms = :latencyMs,
            last_attempt_at = :attemptedAt
        WHERE id = :id
    """
    )
    suspend fun markAsCompleted(id: String, httpCode: Int?, latencyMs: Long, attemptedAt: Long)

    @Query(
        """
        UPDATE webhook_queue 
        SET status = 'permanently_failed',
            retry_count = retry_count + 1,
            last_error = :error,
            http_code = :httpCode,
            latency_ms = :latencyMs,
            last_attempt_at = :attemptedAt
        WHERE id = :id
    """
    )
    suspend fun markAsPermanentlyFailed(
        id: String,
        error: String?,
        httpCode: Int?,
        latencyMs: Long,
        attemptedAt: Long,
    )

    /**
     * Delay everything that waits for a destination without counting it as an attempt.
     */
    @Query(
        """
        UPDATE webhook_queue
        SET next_attempt = :until
        WHERE COALESCE(target_id, webhook_id, url) = :destination
            AND status IN ('pending', 'failed') AND next_attempt < :until
    """
    )
    suspend fun postpone(destination: String, until: Long)

    /**
     * Send a failed webhook again right away with a fresh retry budget. Test pings are logged
     * without their payload and can't be sent again.
     */
    @Query(
        """
        UPDATE webhook_queue 
        SET status = 'pending', retry_count = 0, next_attempt = :now 
        WHERE id = :id AND payload != '' AND status IN ('pending', 'failed', 'permanently_failed')
    """
    )
    suspend fun requeue(id: String, now: Long): Int

    @Query(
        """
        UPDATE webhook_queue 
        SET status = 'pending', retry_count = 0, next_attempt = :now 
        WHERE payload != '' AND status IN ('failed', 'permanently_failed')
    """
    )
    suspend fun requeueAllFailed(now: Long): Int

    /**
     * Get the most recent webhook queue entries for a single status (or all when null),
     * bounded by limit. Filtering happens at the SQL level; no unbounded query.
     */
    @Query(
        "SELECT * FROM webhook_queue WHERE (:status IS NULL OR status = :status) " +
            "ORDER BY created_at DESC LIMIT :limit"
    )
    fun selectLastFiltered(limit: Int, status: String? = null): LiveData<List<WebhookQueueEntity>>

    /** The last attempt of every bot. SQLite takes the other columns from the row with the maximum. */
    @Query(
        """
        SELECT target_id, event, status, http_code, latency_ms, last_error,
            MAX(last_attempt_at) AS last_attempt_at
        FROM webhook_queue
        WHERE target_id IS NOT NULL AND last_attempt_at IS NOT NULL
        GROUP BY target_id
    """
    )
    fun observeLastDeliveries(): Flow<List<LastDelivery>>

    /** Successful requests of every bot that had one. Test pings count as activity only. */
    @Query(
        """
        SELECT target_id,
            SUM(event IS NOT 'system:ping' AND last_attempt_at >= :since) AS delivered,
            MAX(last_attempt_at) AS last_active_at
        FROM webhook_queue
        WHERE target_id IS NOT NULL AND last_attempt_at IS NOT NULL AND status = 'completed'
        GROUP BY target_id
    """
    )
    suspend fun getBotActivity(since: Long): List<BotActivity>

    /**
     * Get queue statistics.
     */
    @Query(
        """
        SELECT 
            COUNT(*) as total,
            SUM(CASE WHEN status = 'pending' THEN 1 ELSE 0 END) as pending,
            SUM(CASE WHEN status = 'processing' THEN 1 ELSE 0 END) as processing,
            SUM(CASE WHEN status = 'failed' THEN 1 ELSE 0 END) as failed,
            SUM(CASE WHEN status = 'permanently_failed' THEN 1 ELSE 0 END) as permanentlyFailed,
            SUM(CASE WHEN status = 'completed' THEN 1 ELSE 0 END) as completed
        FROM webhook_queue
    """
    )
    suspend fun getQueueStatistics(): WebhookQueueStatistics

    /** @param since only later attempts count as given up */
    @Query(
        """
        SELECT
            COALESCE(SUM(status IN ('pending', 'processing')), 0) AS waiting,
            COALESCE(SUM(status = 'failed'), 0) AS retrying,
            COALESCE(SUM(status = 'permanently_failed' AND last_attempt_at >= :since), 0) AS givenUp
        FROM webhook_queue
    """
    )
    suspend fun getDepth(since: Long): WebhookQueueDepth

    /**
     * Get IDs of old completed/permanently failed webhook entries
     */
    @Query("SELECT id FROM webhook_queue WHERE status IN ('completed', 'permanently_failed') AND created_at < :cutoffTime")
    suspend fun getOldEntryIds(cutoffTime: Long): List<String>

    /**
     * Clean up old completed webhook events.
     */
    @Query(
        """
        DELETE FROM webhook_queue 
        WHERE id IN (:ids)
    """
    )
    suspend fun cleanupOldEntries(ids: List<String>)

    /**
     * Put webhooks back that a killed worker left behind. They may have been sent.
     */
    @Query(
        """
        UPDATE webhook_queue
        SET status = 'pending', last_error = COALESCE(last_error, 'Interrupted, sending again')
        WHERE status = 'processing'
    """
    )
    suspend fun recoverInterrupted()
}

@TypeConverters(WebhookConverters::class)
data class LastDelivery(
    @ColumnInfo(name = "target_id") val targetId: String,
    val event: String?,
    val status: WebhookStatus,
    @ColumnInfo(name = "http_code") val httpCode: Int?,
    @ColumnInfo(name = "latency_ms") val latencyMs: Long?,
    @ColumnInfo(name = "last_error") val error: String?,
    @ColumnInfo(name = "last_attempt_at") val attemptedAt: Long,
)

data class BotActivity(
    @ColumnInfo(name = "target_id") val targetId: String,
    val delivered: Int,
    @ColumnInfo(name = "last_active_at") val lastActiveAt: Long,
)

data class WebhookQueueDepth(val waiting: Int, val retrying: Int, val givenUp: Int)

/**
 * Data class for queue statistics.
 */
data class WebhookQueueStatistics(
    val total: Int,
    val pending: Int,
    val processing: Int,
    val failed: Int,
    val permanentlyFailed: Int,
    val completed: Int
)
