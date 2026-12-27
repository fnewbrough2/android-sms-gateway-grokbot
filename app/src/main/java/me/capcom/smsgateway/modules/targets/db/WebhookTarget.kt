package me.capcom.smsgateway.modules.targets.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDestination

/** A named webhook the user set up on the phone, usually one Grok Bot routine. */
@Entity(tableName = "webhook_target")
data class WebhookTarget(
    @PrimaryKey
    val id: String,
    val name: String,
    val url: String,
    val authMode: WebhookAuthMode,
    val enabled: Boolean,
    /** Also gets the messages that no other target wants. */
    val isDefault: Boolean,
    val senders: List<String>,
    val prefixes: List<String>,
    val keywords: List<String>,
    /** Values of `WebHookEvent`, for example `sms:received`. */
    val events: List<String>,
    /** Larger requests are sent without the biggest attachments. */
    @ColumnInfo(defaultValue = "$DEFAULT_MAX_BODY_BYTES")
    val maxBodyBytes: Int = DEFAULT_MAX_BODY_BYTES,
    val createdAt: Long,
    /** Id of the bot in the config file it was imported from, so the next import finds it again. */
    val configId: String? = null,
    /** A reply in the bot's 2xx answer is typed into the conversation. Off until the user turns it on. */
    @ColumnInfo(defaultValue = "0")
    val autoReplyEnabled: Boolean = false,
    /** Requests in any 60 minutes. 0 is no limit. */
    @ColumnInfo(defaultValue = "0")
    val maxDeliveriesPerHour: Int = 0,
    /** Text messages that arrive within this time go out as one `sms:batch:received`. 0 is off. */
    @ColumnInfo(defaultValue = "0")
    val coalesceWindowSeconds: Int = 0,
    /** Adds the last few messages of the conversation to each text message. */
    @ColumnInfo(defaultValue = "0")
    val includeRecent: Boolean = false,
) {
    /** A bot without rules only gets messages when it is the default. */
    val hasRules: Boolean
        get() = senders.isNotEmpty() || prefixes.isNotEmpty() || keywords.isNotEmpty()

    val destination: WebhookDestination
        get() = WebhookDestination(targetId = id, webhookId = null, name = name, url = url)

    companion object {
        const val DEFAULT_MAX_BODY_BYTES = 1024 * 1024
        val DELIVERIES_PER_HOUR_RANGE = 0..3600
        val MAX_BODY_BYTES_RANGE = 16 * 1024..50 * 1024 * 1024
        val COALESCE_WINDOW_RANGE = 0..60
    }
}
