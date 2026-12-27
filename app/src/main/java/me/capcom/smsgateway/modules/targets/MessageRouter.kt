package me.capcom.smsgateway.modules.targets

import me.capcom.smsgateway.modules.filter.MessageFacts
import me.capcom.smsgateway.modules.filter.SenderMatcher
import me.capcom.smsgateway.modules.filter.TextMatcher
import me.capcom.smsgateway.modules.filter.UnmatchedPolicy
import me.capcom.smsgateway.modules.filter.WebhookFilterMatcher
import me.capcom.smsgateway.modules.filter.db.WebhookFilterRule
import me.capcom.smsgateway.modules.routing.RoutingMatcher
import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent

/** Decides which bot targets get an event. Every target that wants it gets it. */
object MessageRouter {
    /** Messages this phone received. Other events report on messages it sent. */
    private val INBOUND = setOf(
        WebHookEvent.SmsReceived,
        WebHookEvent.SmsDataReceived,
        WebHookEvent.MmsReceived,
        WebHookEvent.MmsDownloaded,
    )

    fun isInbound(event: WebHookEvent): Boolean = event in INBOUND

    /**
     * True when a bot was named: an allowlist rule, a prefix, a sender or keyword rule on a bot,
     * or a contact or group route. The default bot alone does not count.
     */
    fun isAddressed(
        event: WebHookEvent,
        facts: MessageFacts,
        targets: List<WebhookTarget>,
        rules: List<RoutingRule> = emptyList(),
        filters: List<WebhookFilterRule> = emptyList(),
    ): Boolean {
        if (event !in INBOUND) return true
        if (WebhookFilterMatcher.isAllowed(filters, facts)) return true
        val subscribed = targets.filter { it.enabled && event.value in it.events }
        if (subscribed.any { matchesExplicitPrefix(it, facts) }) return true
        if (RoutingMatcher.select(facts, rules, subscribed) != null) return true
        return subscribed.any { matchingRule(it, facts) != null }
    }

    fun route(
        event: WebHookEvent,
        facts: MessageFacts,
        targets: List<WebhookTarget>,
        rules: List<RoutingRule> = emptyList(),
        filters: List<WebhookFilterRule> = emptyList(),
        policy: UnmatchedPolicy = UnmatchedPolicy.ROUTE_TO_DEFAULT_BOT,
    ): List<BotRoute> {
        val subscribed = targets.filter { it.enabled && event.value in it.events }

        if (event !in INBOUND) {
            // Text rules can't apply to a receipt, it doesn't contain the text.
            return subscribed.filter { it.senders.isEmpty() || matchesSender(it, facts) }
                .map { BotRoute(it, by = null) }
        }

        // A blocklist wins over a prefix, a route, and an allowlist.
        if (WebhookFilterMatcher.isBlocked(filters, facts)) return emptyList()

        val matched = subscribed.mapNotNull { bot -> matchingRule(bot, facts)?.let { BotRoute(bot, it) } }
        // A prefix addresses a bot even inside a contact or group that has its own rule.
        // Other bots whose own sender or keyword rules match still receive it, as before.
        if (subscribed.any { matchesExplicitPrefix(it, facts) }) return matched

        RoutingMatcher.select(facts, rules, subscribed)?.let { return listOf(it) }
        if (matched.isNotEmpty()) return matched

        // An allowlist entry with no other target still wakes the default bot.
        val allowed = WebhookFilterMatcher.isAllowed(filters, facts)
        if (policy == UnmatchedPolicy.DROP_UNMATCHED && !allowed) return emptyList()
        val reason = if (policy == UnmatchedPolicy.DROP_UNMATCHED) RoutedBy.Allowlist else RoutedBy.Default
        return subscribed.filter { it.isDefault }.map { BotRoute(it, reason) }
    }

    /** The bot's prefix matches, and its sender limit matches too when it has one. */
    private fun matchesExplicitPrefix(target: WebhookTarget, facts: MessageFacts): Boolean {
        if (target.prefixes.none { TextMatcher.hasPrefix(it, facts.text) }) return false
        return target.senders.isEmpty() || matchesSender(target, facts)
    }

    /** Sender rules narrow down who, prefixes and keywords narrow down what. */
    private fun matchingRule(target: WebhookTarget, facts: MessageFacts): RoutedBy? {
        // Without rules a target gets nothing unless it is the default. Otherwise a bot that stops
        // being the default would go on getting every message.
        if (!target.hasRules) return null
        if (target.senders.isNotEmpty() && !matchesSender(target, facts)) return null

        return when {
            target.prefixes.any { TextMatcher.hasPrefix(it, facts.text) } -> RoutedBy.Prefix
            target.keywords.any { TextMatcher.hasKeyword(it, facts.text) } -> RoutedBy.KeywordRule
            target.prefixes.isEmpty() && target.keywords.isEmpty() -> RoutedBy.SenderRule
            else -> null
        }
    }

    private fun matchesSender(target: WebhookTarget, facts: MessageFacts) =
        target.senders.any { SenderMatcher.matches(it, facts) }
}
