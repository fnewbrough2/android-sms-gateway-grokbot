package me.capcom.smsgateway.modules.routing

import me.capcom.smsgateway.modules.filter.MessageFacts
import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.targets.BotRoute
import me.capcom.smsgateway.modules.targets.RoutedBy
import me.capcom.smsgateway.modules.targets.db.WebhookTarget

/**
 * Picks the one bot a contact or group rule assigns.
 *
 * A group thread is more specific than the person who wrote in it: a conversation key wins, then
 * the group title, then the sender's phone number. Disabled rules, and rules whose bot is off or
 * not listening for this event, are skipped. Of two rules that are equally specific, the one that
 * was added first wins.
 */
object RoutingMatcher {
    fun select(
        facts: MessageFacts,
        rules: List<RoutingRule>,
        subscribed: List<WebhookTarget>,
    ): BotRoute? {
        val byId = subscribed.associateBy { it.id }
        return rules.mapNotNull { rule ->
            val rank = rank(rule, facts) ?: return@mapNotNull null
            val bot = byId[rule.targetBotId] ?: return@mapNotNull null
            Candidate(rank, rule.createdAt, rule.id, bot)
        }.minWithOrNull(compareBy({ it.rank }, { it.createdAt }, { it.id }))?.let {
            BotRoute(it.bot, if (it.rank == CONTACT_RANK) RoutedBy.ContactRule else RoutedBy.GroupRule)
        }
    }

    /** Lower is more specific. Null when the rule does not match. */
    private fun rank(rule: RoutingRule, facts: MessageFacts): Int? {
        if (!rule.enabled) return null
        return when (rule.kind) {
            RoutingRule.KIND_GROUP -> {
                val key = rule.conversationKey?.trim().orEmpty()
                val keyHit = key.isNotEmpty() &&
                        (key == facts.conversationKey?.trim() || key == facts.linked?.key?.trim())
                val titleHit = facts.isGroupConversation &&
                        (GroupNames.same(rule.conversationTitle, facts.conversationTitle) ||
                                GroupNames.same(rule.conversationTitle, facts.linked?.title))
                when {
                    keyHit -> 0
                    titleHit -> 1
                    else -> null
                }
            }

            RoutingRule.KIND_CONTACT ->
                if (PhoneNumbers.matches(rule.phone.orEmpty(), facts.sender)) CONTACT_RANK else null

            else -> null
        }
    }

    private const val CONTACT_RANK = 2

    private data class Candidate(
        val rank: Int,
        val createdAt: Long,
        val id: String,
        val bot: WebhookTarget,
    )
}
