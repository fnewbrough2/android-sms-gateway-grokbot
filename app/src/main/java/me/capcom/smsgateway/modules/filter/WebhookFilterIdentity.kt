package me.capcom.smsgateway.modules.filter

import me.capcom.smsgateway.modules.filter.db.WebhookFilterRule
import me.capcom.smsgateway.modules.routing.PhoneNumbers

/** Two rules are the same when they would match the same thing for the same action. */
object WebhookFilterIdentity {
    fun key(action: String, match: String, value: String): String {
        val trimmed = value.trim()
        val normalized = when {
            match == WebhookFilterRule.MATCH_SENDER && SenderMatcher.isPhone(trimmed) ->
                PhoneNumbers.matchKey(trimmed)

            else -> trimmed.lowercase()
        }
        return "$action\u0000$match\u0000$normalized"
    }
}
