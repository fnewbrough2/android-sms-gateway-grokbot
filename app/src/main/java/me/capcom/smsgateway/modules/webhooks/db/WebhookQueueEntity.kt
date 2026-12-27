package me.capcom.smsgateway.modules.webhooks.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.TypeConverters

/**
 * Entity representing a webhook event in the processing queue.
 * This is used for queue-based webhook processing with retry logic.
 */
@Entity(
    tableName = "webhook_queue",
    indices = [
        androidx.room.Index(value = ["status", "next_attempt"]),
        androidx.room.Index(value = ["status", "created_at"]),
    ]
)
@TypeConverters(WebhookConverters::class)
data class WebhookQueueEntity(
    @PrimaryKey
    val id: String,

    @ColumnInfo(name = "url")
    val url: String,

    @ColumnInfo(typeAffinity = ColumnInfo.TEXT)
    val payload: String,

    @ColumnInfo(name = "retry_count", defaultValue = "0")
    val retryCount: Int = 0,

    @ColumnInfo(defaultValue = "pending")
    val status: WebhookStatus = WebhookStatus.PENDING,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "next_attempt")
    val nextAttempt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "last_error")
    val lastError: String? = null,

    /** Set for deliveries to a bot target. */
    @ColumnInfo(name = "target_id")
    val targetId: String? = null,

    /** Set for deliveries to a webhook registered through the cloud or local server API. */
    @ColumnInfo(name = "webhook_id")
    val webhookId: String? = null,

    /** The name at the time of the event, so the log stays readable after a rename or delete. */
    @ColumnInfo(name = "target_name")
    val targetName: String? = null,

    @ColumnInfo(name = "event")
    val event: String? = null,

    /** Result of the last attempt. Null when there was no HTTP response. */
    @ColumnInfo(name = "http_code")
    val httpCode: Int? = null,

    @ColumnInfo(name = "latency_ms")
    val latencyMs: Long? = null,

    @ColumnInfo(name = "last_attempt_at")
    val lastAttemptAt: Long? = null,
) {
    /** Deliveries with the same key go to the same place. */
    val destinationKey: String
        get() = targetId ?: webhookId ?: url
}
