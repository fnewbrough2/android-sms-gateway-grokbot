package me.capcom.smsgateway.modules.receiver

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.domain.EntitySource
import me.capcom.smsgateway.modules.filter.DropReason
import me.capcom.smsgateway.modules.filter.FilterRules
import me.capcom.smsgateway.modules.filter.FilterSettings
import me.capcom.smsgateway.modules.filter.OutboundEchoGuard
import me.capcom.smsgateway.modules.filter.UnmatchedPolicy
import me.capcom.smsgateway.modules.filter.WebhookFilterRulesService
import me.capcom.smsgateway.modules.filter.db.WebhookFilterRule
import me.capcom.smsgateway.modules.incoming.IncomingMessagesService
import me.capcom.smsgateway.modules.incoming.db.IncomingMessage
import me.capcom.smsgateway.modules.incoming.db.MessageRoute
import me.capcom.smsgateway.modules.localserver.LocalServerSettings
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import me.capcom.smsgateway.modules.receiver.dedup.MessageChannel
import me.capcom.smsgateway.modules.targets.RoutedBy
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.webhooks.WebHooksService
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDeliveryService
import me.capcom.smsgateway.modules.webhooks.domain.WebHookDTO
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.ui.adapters.MessageTraceText
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Date

/** What the list of incoming messages and the bots learn about how a message was routed. */
@RunWith(RobolectricTestRunner::class)
class MessageTraceTest {
    @get:Rule
    val gateway = GatewayRule()

    private val filters get() = gateway.get<FilterSettings>()

    private suspend fun receive(
        text: String,
        sender: String = "+15555550100",
        channel: MessageChannel? = MessageChannel.SmsBroadcast,
        triggerWebhooks: Boolean = true,
    ): IncomingMessage {
        gateway.get<ReceiverService>().process(
            gateway.context, InboxMessage.Text(text, sender, Date(), null), channel, triggerWebhooks
        )
        return messages().first { it.contentPreview == text }
    }

    private suspend fun messages() =
        gateway.get<IncomingMessagesService>().select(null, 0, Long.MAX_VALUE, 100, 0)

    private fun IncomingMessage.shown() = MessageTraceText.of(gateway.context, this)

    private suspend fun sent(): Map<String, JsonObject> {
        gateway.get<WebhookDeliveryService>().processDue()
        return List(gateway.server.requestCount) { gateway.takeRequest() }.associate {
            it.url.encodedPath to JsonParser.parseString(it.body!!.utf8()).asJsonObject["payload"].asJsonObject
        }
    }

    @Test
    fun `a message shows which bots got it, and each bot learns why`() = runBlocking {
        gateway.addTarget("/iris")
        gateway.addTarget("/atlas") { copy(name = "Atlas: 1", prefixes = listOf("Atlas:")) }
        gateway.addTarget("/mum") { copy(name = "Mum", senders = listOf("+15555550100")) }
        repeat(3) { gateway.server.enqueue(MockResponse()) }

        val message = receive("Atlas: hi")
        val other = receive("hello", sender = "+15555550199")

        assertEquals(
            listOf(MessageRoute("Atlas: 1", RoutedBy.Prefix), MessageRoute("Mum", RoutedBy.SenderRule)),
            message.routes
        )
        assertEquals("Forwarded to Atlas: 1 (prefix), Mum (sender rule)", message.shown())
        assertEquals("Forwarded to /iris (default bot)", other.shown())
        assertEquals(
            mapOf("/atlas" to "prefix", "/mum" to "sender_rule", "/iris" to "default"),
            sent().mapValues { it.value["routedBy"].asString }
        )
    }

    @Test
    fun `a registered webhook gets the same body as before`() = runBlocking {
        gateway.get<LocalServerSettings>().apply { enabled = true; deviceId = "device" }
        gateway.get<WebHooksService>().replace(
            EntitySource.Local,
            WebHookDTO("w1", null, gateway.url("/w"), WebHookEvent.SmsReceived, EntitySource.Local, secret = "key")
        )
        gateway.server.enqueue(MockResponse())

        assertEquals("Forwarded to a registered webhook", receive("hello").shown())
        assertEquals(false, sent().getValue("/w").has("routedBy"))
    }

    @Test
    fun `every reason to drop a message is remembered`() = runBlocking {
        assertEquals(DropReason.NoBot, receive("nobody").dropReason)
        val bot = gateway.addTarget()

        filters.rules = FilterRules(blockedKeywords = listOf("sale"), dropOneTimeCodes = true)
        assertEquals(DropReason.BlockedKeyword, receive("big sale").dropReason)
        receive("ok")
        filters.rules = FilterRules()

        gateway.get<WebhookFilterRulesService>().save(
            WebhookFilterRule("r", true, WebhookFilterRule.ACTION_BLOCK, WebhookFilterRule.MATCH_KEYWORD, "promo", null, 1, 1)
        )
        assertEquals(DropReason.BlockedByRule, receive("promo").dropReason)

        filters.ignoreSelfEcho = true
        gateway.get<OutboundEchoGuard>().record(listOf("+15555550100"), "On my way")
        assertEquals(DropReason.Echo, receive("On my way").dropReason)

        filters.unmatchedPolicy = UnmatchedPolicy.DROP_UNMATCHED
        val unmatched = receive("hello")
        assertEquals(DropReason.Unmatched, unmatched.dropReason)
        assertEquals("Not forwarded: it matches no bot, route or allowlist", unmatched.shown())

        filters.unmatchedPolicy = UnmatchedPolicy.ROUTE_TO_DEFAULT_BOT
        gateway.get<WebhookTargetsService>().setEnabled(bot.id, false)
        assertEquals("Not forwarded: no bot listens for it", receive("off").shown())
    }

    @Test
    fun `a hidden code says why`() = runBlocking {
        gateway.addTarget()
        filters.rules = FilterRules(dropOneTimeCodes = true)
        gateway.get<ReceiverService>().process(
            gateway.context,
            InboxMessage.Text("Your login code is 482913", "+15555550100", Date(), null),
            MessageChannel.SmsBroadcast
        )
        assertEquals("Not forwarded: it is a one-time code", messages().single().shown())
    }

    @Test
    fun `the second copy of a message is marked as one`() = runBlocking {
        gateway.addTarget()
        val now = Date()
        gateway.get<ReceiverService>().process(
            gateway.context,
            InboxMessage.Notification("hello", null, false, null, false, "+15555550100", now),
            MessageChannel.Notification
        )
        gateway.get<ReceiverService>().process(
            gateway.context, InboxMessage.Text("hello", "+15555550100", now, null), MessageChannel.SmsBroadcast
        )
        assertEquals(setOf(null, DropReason.Duplicate), messages().map { it.dropReason }.toSet())
    }

    @Test
    fun `a message that was not meant to be forwarded shows nothing`() = runBlocking {
        gateway.addTarget()
        assertNull(receive("old", channel = null, triggerWebhooks = false).shown())
    }

    @Test
    fun `a stored route is read back`() {
        listOf(
            MessageRoute("Atlas: 1", RoutedBy.Prefix), MessageRoute("Atlas", null), MessageRoute(null, null)
        ).forEach { assertEquals(it, MessageRoute.decode(it.encode())) }
        assertEquals("from a newer version", MessageRoute("Atlas", null), MessageRoute.decode("moon_phase:Atlas"))
    }
}
