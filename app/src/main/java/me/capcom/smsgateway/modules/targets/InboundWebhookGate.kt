package me.capcom.smsgateway.modules.targets

import me.capcom.smsgateway.modules.filter.DropReason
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
    data class Dispatch(
        /** When true, no webhook is queued: not a bot, and not a registered webhook. */
        val skip: Boolean,
        val routes: List<BotRoute>,
        val reason: DropReason?,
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
            val reason = if (blocked) DropReason.BlockedByRule else DropReason.Echo
            return Dispatch(skip = true, routes = emptyList(), reason = reason)
        }

        val routed = MessageRouter.route(event, facts, targets, routing, filters, policy)
        val unmatched = inbound &&
            policy == UnmatchedPolicy.DROP_UNMATCHED &&
            !MessageRouter.isAddressed(event, facts, targets, routing, filters)
        return Dispatch(
            skip = unmatched,
            routes = if (unmatched) emptyList() else routed,
            reason = DropReason.Unmatched.takeIf { unmatched },
        )
    }
}
