package me.capcom.smsgateway.modules.routing.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Sends messages from one contact, or from one group thread, to one bot.
 * A disabled rule is kept and ignored.
 */
@Entity(tableName = "routing_rule")
data class RoutingRule(
    @PrimaryKey
    val id: String,
    /** [KIND_CONTACT] or [KIND_GROUP]. */
    val kind: String,
    val enabled: Boolean,
    /** Shown in the list. The match uses [phone] or [conversationTitle], not this. */
    val label: String?,
    /** As the user typed it. Contact rules only. */
    val phone: String?,
    /** Group rules. Compared trimmed, ignoring case. */
    val conversationTitle: String?,
    /** Optional stable id of the thread. Group rules only. */
    val conversationKey: String?,
    val targetBotId: String,
    val createdAt: Long,
    val updatedAt: Long,
) {
    companion object {
        const val KIND_CONTACT = "contact"
        const val KIND_GROUP = "group"
    }
}
