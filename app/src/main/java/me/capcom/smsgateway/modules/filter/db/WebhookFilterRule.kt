package me.capcom.smsgateway.modules.filter.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Drops an inbound message, or marks it as meant for a bot, before webhook dispatch.
 * A disabled rule is kept and ignored.
 */
@Entity(tableName = "webhook_filter")
data class WebhookFilterRule(
    @PrimaryKey
    val id: String,
    val enabled: Boolean,
    /** [ACTION_BLOCK] or [ACTION_ALLOW]. */
    val action: String,
    /** [MATCH_SENDER], [MATCH_KEYWORD], or [MATCH_PREFIX]. */
    val match: String,
    /** As the user typed it. Matching ignores case, and phone punctuation. */
    val value: String,
    /** Shown in the list. Matching uses [value], not this. */
    val label: String?,
    val createdAt: Long,
    val updatedAt: Long,
) {
    companion object {
        const val ACTION_BLOCK = "block"
        const val ACTION_ALLOW = "allow"
        const val MATCH_SENDER = "sender"
        const val MATCH_KEYWORD = "keyword"
        const val MATCH_PREFIX = "prefix"

        const val VALUE_MAX = 200
        const val LABEL_MAX = 80

        val ACTIONS = setOf(ACTION_BLOCK, ACTION_ALLOW)
        val MATCHES = setOf(MATCH_SENDER, MATCH_KEYWORD, MATCH_PREFIX)
    }
}
