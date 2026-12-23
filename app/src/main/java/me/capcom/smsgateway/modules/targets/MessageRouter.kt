package me.capcom.smsgateway.modules.targets

import me.capcom.smsgateway.modules.filter.MessageFacts
import me.capcom.smsgateway.modules.filter.SenderMatcher
import me.capcom.smsgateway.modules.filter.TextMatcher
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
    ): List<WebhookTarget> {
        val subscribed = targets.filter { it.enabled && event.value in it.events }

        if (event !in INBOUND) {
            // Text rules can't apply to a receipt, it doesn't contain the text.
            return subscribed.filter { it.senders.isEmpty() || matchesSender(it, facts) }
        }

        val matched = subscribed.filter { matchesRules(it, facts) }
        return matched.ifEmpty { subscribed.filter { it.isDefault } }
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
