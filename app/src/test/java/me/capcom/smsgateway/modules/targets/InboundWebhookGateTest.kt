package me.capcom.smsgateway.modules.targets

import me.capcom.smsgateway.modules.filter.DropReason
import me.capcom.smsgateway.modules.filter.MessageFacts
import me.capcom.smsgateway.modules.filter.UnmatchedPolicy
import me.capcom.smsgateway.modules.filter.db.WebhookFilterRule
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InboundWebhookGateTest {
    private val fallback = WebhookTarget(
        id = "fallback",
        name = "fallback",
        url = "https://example.com/fallback",
        authMode = WebhookAuthMode.DEFAULT,
        enabled = true,
        isDefault = true,
        senders = emptyList(),
        prefixes = emptyList(),
        keywords = emptyList(),
        events = listOf(WebHookEvent.SmsReceived.value, WebHookEvent.SmsSent.value),
        createdAt = 0,
    )

    private fun evaluate(
        text: String?,
        policy: UnmatchedPolicy = UnmatchedPolicy.ROUTE_TO_DEFAULT_BOT,
        echo: Boolean = false,
        filters: List<WebhookFilterRule> = emptyList(),
        event: WebHookEvent = WebHookEvent.SmsReceived,
    ) = InboundWebhookGate.evaluate(
        event = event,
        facts = MessageFacts(sender = "+15555550100", text = text),
        targets = listOf(fallback),
        filters = filters,
        policy = policy,
        echo = echo,
    )

    @Test
    fun `the default policy still wakes the default bot`() {
        val dispatch = evaluate("hello")
        assertFalse(dispatch.skip)
        assertEquals(listOf("fallback"), dispatch.routes.map { it.bot.id })
    }

    @Test
    fun `an unmatched message skips every webhook when that policy is on`() {
        val dispatch = evaluate("hello", policy = UnmatchedPolicy.DROP_UNMATCHED)
        assertTrue(dispatch.skip)
        assertTrue(dispatch.routes.isEmpty())
        assertEquals(DropReason.Unmatched, dispatch.reason)
    }

    @Test
    fun `a blocklist skips dispatch even when the default policy is on`() {
        val blocked = WebhookFilterRule(
            id = "ads",
            enabled = true,
            action = WebhookFilterRule.ACTION_BLOCK,
            match = WebhookFilterRule.MATCH_KEYWORD,
            value = "promo",
            label = null,
            createdAt = 1,
            updatedAt = 1,
        )
        val dispatch = evaluate("Promo today", filters = listOf(blocked))
        assertTrue(dispatch.skip)
        assertEquals(DropReason.BlockedByRule, dispatch.reason)
    }

    @Test
    fun `an echo skips dispatch before the default bot`() {
        val dispatch = evaluate("On my way", echo = true)
        assertTrue(dispatch.skip)
        assertEquals(DropReason.Echo, dispatch.reason)
    }

    @Test
    fun `a blocklisted echo is reported as a block`() {
        val blocked = WebhookFilterRule(
            id = "self",
            enabled = true,
            action = WebhookFilterRule.ACTION_BLOCK,
            match = WebhookFilterRule.MATCH_SENDER,
            value = "+15555550100",
            label = null,
            createdAt = 1,
            updatedAt = 1,
        )
        val dispatch = evaluate("On my way", filters = listOf(blocked), echo = true)
        assertEquals(DropReason.BlockedByRule, dispatch.reason)
    }

    @Test
    fun `a sent receipt is not filtered`() {
        val dispatch = evaluate(null, policy = UnmatchedPolicy.DROP_UNMATCHED, echo = true, event = WebHookEvent.SmsSent)
        assertFalse(dispatch.skip)
        assertEquals(listOf("fallback"), dispatch.routes.map { it.bot.id })
    }
}
