package me.capcom.smsgateway.modules.webhooks.delivery

import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.modules.filter.OutboundEchoGuard
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.receiver.ReceiverService
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import me.capcom.smsgateway.modules.receiver.dedup.MessageChannel
import me.capcom.smsgateway.modules.routing.ConversationReplyRegistry
import me.capcom.smsgateway.modules.routing.DirectReplyService
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.testing.GatewayRule
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import java.util.Date

/** From an incoming message to the text that the bot answers with. */
@RunWith(RobolectricTestRunner::class)
class AutoReplyTest {
    @get:Rule
    val gateway = GatewayRule()

    private val typed = mutableListOf<Pair<String, String>>()
    private val sms = mutableListOf<Pair<String, String>>()
    private val deliveries get() = gateway.get<WebhookDeliveryService>()

    @Before
    fun setUp() = gateway.koin.loadModules(listOf(module {
        single { DirectReplyService(get(), get()) { phone, text -> sms += phone to text } }
    }))

    private fun open(key: String, title: String, group: Boolean, works: Boolean = true) =
        gateway.get<ConversationReplyRegistry>().put(
            ConversationReplyRegistry.Handle(key, title, group, "0|$key", System.currentTimeMillis()) {
                if (works) typed += key to it
                works
            }
        )

    private fun bot(path: String = "/bot", replies: Boolean = true): WebhookTarget =
        gateway.addTarget(path) { copy(autoReplyEnabled = replies) }

    private fun answer(body: String, code: Int = 200, type: String = "application/json") =
        gateway.server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", type).body(body).build())

    private suspend fun rcs(text: String, group: String? = null, key: String? = "conv-1", sender: String = "+15555550100") {
        gateway.get<ReceiverService>().process(
            gateway.context,
            InboxMessage.Notification(
                text, "Ada", group != null, group, false, sender, Date(),
                conversationTitle = group ?: "Ada", conversationKey = key,
            ),
            MessageChannel.Notification
        )
        deliveries.processDue()
    }

    private suspend fun textMessage(text: String, sender: String = "+15555550100") {
        gateway.get<ReceiverService>()
            .process(gateway.context, InboxMessage.Text(text, sender, Date(), null), MessageChannel.SmsBroadcast)
        deliveries.processDue()
    }

    private suspend fun logged() = gateway.get<LogsService>().select().map { it.message }

    @Test
    fun `a reply goes into the group that the message came from`() = runBlocking {
        bot()
        open("conv-1", "Family", group = true)
        open("conv-2", "Family", group = true)
        answer("""{"reply": "Seven it is"}""")

        rcs("Dinner?", group = "Family")

        assertEquals(listOf("conv-1" to "Seven it is"), typed)
        assertEquals(emptyList<Any>(), sms)
        assertTrue("The bot's reply was sent" in logged())
        assertFalse("Seven it is" in gateway.get<LogsService>().select().toString())
    }

    @Test
    fun `nothing is sent for a bot that may not reply`() = runBlocking {
        bot(replies = false)
        open("conv-1", "Ada", group = false)
        answer("""{"reply": {"text": "Hi", "smsFallback": true}}""")

        rcs("hello")

        assertEquals(emptyList<Any>(), typed + sms)
    }

    @Test
    fun `switching it off also counts for messages that are waiting`() = runBlocking {
        val bot = bot()
        open("conv-1", "Ada", group = false)
        answer("{}", code = 503)
        rcs("hello")

        gateway.get<WebhookTargetsService>().save(bot.copy(autoReplyEnabled = false), null)
        gateway.now += 5_000
        answer("""{"reply": "Hi"}""")
        deliveries.processDue()

        assertEquals(2, gateway.server.requestCount)
        assertEquals(emptyList<Any>(), typed)
    }

    @Test
    fun `answers that are no reply are ignored`() = runBlocking {
        bot()
        open("conv-1", "Ada", group = false)
        answer("""{"ok": true}""")
        rcs("one")
        answer("")
        rcs("two")
        answer("""{"reply": "Hi"}""", type = "text/plain")
        rcs("three")
        answer("""{"reply": "Hi"}""", code = 400)
        rcs("four")

        assertEquals(4, gateway.server.requestCount)
        assertEquals(emptyList<Any>(), typed + sms)
    }

    @Test
    fun `an sms is only sent when the bot asks for it`() = runBlocking {
        bot()
        answer("""{"reply": "Hi"}""")
        textMessage("one")
        assertEquals(emptyList<Any>(), sms)

        answer("""{"reply": {"text": "Hi", "smsFallback": true}}""")
        textMessage("two")
        assertEquals(listOf("+15555550100" to "Hi"), sms)

        answer("""{"reply": {"text": "Hello", "smsFallback": true}}""")
        rcs("three", key = "conv-gone")
        assertEquals("+15555550100" to "Hello", sms.last())
    }

    @Test
    fun `an expired group or a sender without a number never becomes an sms`() = runBlocking {
        bot()
        val reply = """{"reply": {"text": "Hi", "smsFallback": true}}"""
        open("conv-1", "Family", group = true, works = false)
        answer(reply)
        rcs("Dinner?", group = "Family")
        answer(reply)
        textMessage("Your parcel is here", sender = "ExampleShop")

        assertEquals(emptyList<Any>(), typed + sms)
        assertEquals(2, logged().count { it == "The bot's reply was not sent" })
    }

    @Test
    fun `the bot can't pick another conversation`() = runBlocking {
        bot()
        open("conv-1", "Ada", group = false)
        open("conv-2", "Boss", group = false)
        answer(
            """{"reply": {"text": "Hi", "conversationKey": "conv-2", "phoneNumber": "+15555550199"},
                "conversationKey": "conv-2"}"""
        )

        rcs("hello")

        assertEquals(listOf("conv-1" to "Hi"), typed)
    }

    @Test
    fun `a bot doesn't answer its own reply`() = runBlocking {
        bot()
        open("conv-1", "Ada", group = false)
        gateway.get<OutboundEchoGuard>().recordReply("conv-1", "Ada", "Hi")
        answer("""{"reply": "Hi again"}""")

        rcs("Hi")

        assertEquals(emptyList<Any>(), typed)
    }

    @Test
    fun `a test ping never sends a text`() {
        val bot = bot()
        answer("""{"reply": {"text": "Hi", "smsFallback": true}}""")

        assertTrue(runBlocking { gateway.get<WebhookTargetsService>().sendTestPing(bot) }.isSuccess)

        assertEquals(emptyList<Any>(), typed + sms)
    }

    @Test
    fun `only messages of one conversation can be answered`() {
        val replies = gateway.get<AutoReplyService>()
        open("conv-1", "Ada", group = false)
        val result = DeliveryResult(200, 1, null, responseBody = """{"reply": "Hi"}""")
        fun batch(vararg keys: String) = keys.joinToString(prefix = "[", postfix = "]") {
            """{"message": "m", "sender": "+15555550100", "conversationKey": "$it"}"""
        }.let { """{"event": "sms:batch:received", "payload": {"messages": $it}}""" }

        replies.onDelivered(batch("conv-1", "conv-2"), "d1", result)
        replies.onDelivered(batch(), "d2", result)
        replies.onDelivered("""{"event": "sms:sent", "payload": {"conversationKey": "conv-1"}}""", "d3", result)
        replies.onDelivered("not json", "d4", result)
        assertEquals(emptyList<Any>(), typed)

        replies.onDelivered(batch("conv-1", "conv-1"), "d5", result)
        assertEquals(listOf("conv-1" to "Hi"), typed)
    }
}
