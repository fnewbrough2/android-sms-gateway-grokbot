package me.capcom.smsgateway.modules.filter

import me.capcom.smsgateway.modules.filter.db.WebhookFilterRule

/** Enabled webhook filter rules. A blank value matches nothing. */
object WebhookFilterMatcher {
    fun isBlocked(rules: List<WebhookFilterRule>, facts: MessageFacts): Boolean =
        rules.any { matches(it, facts, WebhookFilterRule.ACTION_BLOCK) }

    fun isAllowed(rules: List<WebhookFilterRule>, facts: MessageFacts): Boolean =
        rules.any { matches(it, facts, WebhookFilterRule.ACTION_ALLOW) }

    private fun matches(rule: WebhookFilterRule, facts: MessageFacts, action: String): Boolean {
        if (!rule.enabled || rule.action != action) return false
        val value = rule.value.trim()
        if (value.isEmpty()) return false
        return when (rule.match) {
            WebhookFilterRule.MATCH_SENDER -> SenderMatcher.matches(value, facts)
            WebhookFilterRule.MATCH_KEYWORD -> TextMatcher.hasKeyword(value, facts.text)
            WebhookFilterRule.MATCH_PREFIX -> TextMatcher.hasPrefix(value, facts.text)
            else -> false
        }
    }
}
