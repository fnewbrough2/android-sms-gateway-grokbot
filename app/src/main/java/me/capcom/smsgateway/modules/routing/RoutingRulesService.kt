package me.capcom.smsgateway.modules.routing

import com.aventrix.jnanoid.jnanoid.NanoIdUtils
import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.routing.db.RoutingRulesDao

class RoutingRulesService(
    private val dao: RoutingRulesDao,
) {
    fun observe() = dao.observe()

    fun getAll(): List<RoutingRule> = dao.getAll()

    fun get(id: String): RoutingRule? = dao.get(id)

    /** @throws IllegalArgumentException with a message for the user */
    fun save(rule: RoutingRule): RoutingRule {
        val cleaned = clean(rule)
        require(cleaned.targetBotId.isNotBlank()) { "Choose a bot" }
        when (cleaned.kind) {
            RoutingRule.KIND_CONTACT -> require(PhoneNumbers.digits(cleaned.phone.orEmpty()).isNotEmpty()) {
                "Enter a phone number"
            }

            RoutingRule.KIND_GROUP -> require(
                !cleaned.conversationTitle.isNullOrBlank() || !cleaned.conversationKey.isNullOrBlank()
            ) { "Enter a group title or a conversation key" }

            else -> throw IllegalArgumentException("Choose a contact or a group")
        }

        val others = dao.getAll().filter { it.id != cleaned.id }
        require(others.none { sameIdentity(it, cleaned) }) {
            "A rule for this contact or group already exists"
        }
        dao.upsert(cleaned)
        return cleaned
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val current = dao.get(id) ?: return
        if (current.enabled == enabled) return
        dao.upsert(current.copy(enabled = enabled, updatedAt = System.currentTimeMillis()))
    }

    fun delete(id: String) = dao.delete(id)

    fun deleteForTarget(targetBotId: String) = dao.deleteForTarget(targetBotId)

    /** Adds and updates the rules from a config file. Rules the file does not mention stay. */
    fun saveImported(rules: List<RoutingRule>) = dao.saveAll(rules)

    fun newRule(kind: String, targetBotId: String): RoutingRule {
        val now = System.currentTimeMillis()
        return RoutingRule(
            id = NanoIdUtils.randomNanoId(),
            kind = kind,
            enabled = true,
            label = null,
            phone = null,
            conversationTitle = null,
            conversationKey = null,
            targetBotId = targetBotId,
            createdAt = now,
            updatedAt = now,
        )
    }

    private fun clean(rule: RoutingRule) = rule.copy(
        label = rule.label?.trim()?.ifEmpty { null },
        phone = rule.phone?.trim()?.ifEmpty { null },
        conversationTitle = rule.conversationTitle?.trim()?.ifEmpty { null },
        conversationKey = rule.conversationKey?.trim()?.ifEmpty { null },
        updatedAt = System.currentTimeMillis(),
    )

    private fun sameIdentity(left: RoutingRule, right: RoutingRule): Boolean {
        if (left.kind != right.kind) return false
        return when (left.kind) {
            RoutingRule.KIND_CONTACT ->
                PhoneNumbers.matches(left.phone.orEmpty(), right.phone)

            RoutingRule.KIND_GROUP ->
                GroupNames.key(left.conversationTitle) == GroupNames.key(right.conversationTitle) &&
                        left.conversationKey?.trim().orEmpty() == right.conversationKey?.trim().orEmpty()

            else -> false
        }
    }
}
