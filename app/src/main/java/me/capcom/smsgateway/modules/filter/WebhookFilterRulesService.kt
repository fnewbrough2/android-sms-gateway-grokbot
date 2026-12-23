package me.capcom.smsgateway.modules.filter

import com.aventrix.jnanoid.jnanoid.NanoIdUtils
import me.capcom.smsgateway.modules.filter.db.WebhookFilterRule
import me.capcom.smsgateway.modules.filter.db.WebhookFilterRulesDao

class WebhookFilterRulesService(
    private val dao: WebhookFilterRulesDao,
) {
    fun getAll(): List<WebhookFilterRule> = dao.getAll()

    fun get(id: String): WebhookFilterRule? = dao.get(id)

    /** @throws IllegalArgumentException with a message for the user */
    fun save(rule: WebhookFilterRule): WebhookFilterRule {
        val cleaned = clean(rule)
        require(cleaned.action in WebhookFilterRule.ACTIONS) { "Choose block or allow" }
        require(cleaned.match in WebhookFilterRule.MATCHES) { "Choose what to match" }
        require(cleaned.value.isNotEmpty()) { "Enter a sender, keyword, or prefix" }
        require(cleaned.value.length <= WebhookFilterRule.VALUE_MAX) { "That value is too long" }
        require(cleaned.label.orEmpty().length <= WebhookFilterRule.LABEL_MAX) { "That label is too long" }

        val others = dao.getAll().filter { it.id != cleaned.id }
        require(others.none { same(it, cleaned) }) { "That filter already exists" }
        require(others.size < MAX_RULES) { "You can save up to $MAX_RULES filter rules" }
        dao.upsert(cleaned)
        return cleaned
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val current = dao.get(id) ?: return
        if (current.enabled == enabled) return
        dao.upsert(current.copy(enabled = enabled, updatedAt = System.currentTimeMillis()))
    }

    fun delete(id: String) = dao.delete(id)

    /** Adds and updates the rules from a config file. Rules the file does not mention stay. */
    fun saveImported(rules: List<WebhookFilterRule>) = dao.saveAll(rules)

    fun newRule(action: String, match: String): WebhookFilterRule {
        val now = System.currentTimeMillis()
        return WebhookFilterRule(
            id = NanoIdUtils.randomNanoId(),
            enabled = true,
            action = action,
            match = match,
            value = "",
            label = null,
            createdAt = now,
            updatedAt = now,
        )
    }

    private fun clean(rule: WebhookFilterRule) = rule.copy(
        action = rule.action.trim(),
        match = rule.match.trim(),
        value = rule.value.trim(),
        label = rule.label?.trim()?.ifEmpty { null },
        updatedAt = System.currentTimeMillis(),
    )

    private fun same(left: WebhookFilterRule, right: WebhookFilterRule) =
        WebhookFilterIdentity.key(left.action, left.match, left.value) ==
            WebhookFilterIdentity.key(right.action, right.match, right.value)

    companion object {
        const val MAX_RULES = 200
    }
}
