package me.capcom.smsgateway.modules.targets

import me.capcom.smsgateway.modules.filter.MessageFacts
import me.capcom.smsgateway.modules.filter.UnmatchedPolicy
import me.capcom.smsgateway.modules.filter.WebhookFilterMatcher
import me.capcom.smsgateway.modules.filter.db.WebhookFilterRule
import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent

/**
 * Decides whether an event is queued at all.
 *
 * For an inbound message the order is fixed: a blocklist rule drops it, then a recent outbound
 * echo when that guard is on, then an allowlist or an explicit target, then the unmatched policy.
 * Delivery receipts are not inbound, so filters do not apply to them.
 */
object InboundWebhookGate {
    const val REASON_BLOCKED = "it matches a blocklist rule"
    const val REASON_ECHO = "it repeats a message this phone just sent"
    const val REASON_UNMATCHED = "it matched no bot, route, or allowlist"

    data class Dispatch(
        /** When true, no webhook is queued: not a bot, and not a registered webhook. */
        val skip: Boolean,
        val targets: List<WebhookTarget>,
        val reason: String?,
    )

    fun evaluate(
        event: WebHookEvent,
        facts: MessageFacts,
        targets: List<WebhookTarget>,
        routing: List<RoutingRule> = emptyList(),
        filters: List<WebhookFilterRule> = emptyList(),
        policy: UnmatchedPolicy = UnmatchedPolicy.ROUTE_TO_DEFAULT_BOT,
        echo: Boolean = false,
    ): Dispatch {
        val inbound = MessageRouter.isInbound(event)
        val blocked = inbound && WebhookFilterMatcher.isBlocked(filters, facts)
        if (blocked || (echo && inbound)) {
            val reason = if (blocked) REASON_BLOCKED else REASON_ECHO
            return Dispatch(skip = true, targets = emptyList(), reason = reason)
        }

        val routed = MessageRouter.route(event, facts, targets, routing, filters, policy)
        val unmatched = inbound &&
            policy == UnmatchedPolicy.DROP_UNMATCHED &&
            !MessageRouter.isAddressed(event, facts, targets, routing, filters)
        return Dispatch(
            skip = unmatched,
            targets = if (unmatched) emptyList() else routed,
            reason = REASON_UNMATCHED.takeIf { unmatched },
        )
    }
}
