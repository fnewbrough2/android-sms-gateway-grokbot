package me.capcom.smsgateway.modules.targets

import me.capcom.smsgateway.modules.filter.MessageFacts
import me.capcom.smsgateway.modules.filter.SenderMatcher
import me.capcom.smsgateway.modules.filter.TextMatcher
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

    fun route(
        event: WebHookEvent,
        facts: MessageFacts,
        targets: List<WebhookTarget>,
        rules: List<RoutingRule> = emptyList(),
    ): List<WebhookTarget> {
        val subscribed = targets.filter { it.enabled && event.value in it.events }

        if (event !in INBOUND) {
            // Text rules can't apply to a receipt, it doesn't contain the text.
            return subscribed.filter { it.senders.isEmpty() || matchesSender(it, facts) }
        }

        val matched = subscribed.filter { matchesRules(it, facts) }
        // A prefix addresses a bot even inside a contact or group that has its own rule.
        // Other bots whose own sender or keyword rules match still receive it, as before.
        if (subscribed.any { matchesExplicitPrefix(it, facts) }) return matched

        RoutingMatcher.select(facts, rules, subscribed)?.let { return listOf(it) }
        return matched.ifEmpty { subscribed.filter { it.isDefault } }
    }

    /** The bot's prefix matches, and its sender limit matches too when it has one. */
    private fun matchesExplicitPrefix(target: WebhookTarget, facts: MessageFacts): Boolean {
        if (target.prefixes.none { TextMatcher.hasPrefix(it, facts.text) }) return false
        return target.senders.isEmpty() || matchesSender(target, facts)
    }

    /** Sender rules narrow down who, prefixes and keywords narrow down what. */
    private fun matchesRules(target: WebhookTarget, facts: MessageFacts): Boolean {
        // Without rules a target gets nothing unless it is the default. Otherwise a bot that stops
        // being the default would go on getting every message.
        if (!target.hasRules) return false

        val hasTextRules = target.prefixes.isNotEmpty() || target.keywords.isNotEmpty()
        val textMatches = !hasTextRules ||
                target.prefixes.any { TextMatcher.hasPrefix(it, facts.text) } ||
                target.keywords.any { TextMatcher.hasKeyword(it, facts.text) }

        return textMatches && (target.senders.isEmpty() || matchesSender(target, facts))
    }

    private fun matchesSender(target: WebhookTarget, facts: MessageFacts) =
        target.senders.any { SenderMatcher.matches(it, facts) }
}
