package me.capcom.smsgateway.modules.incoming

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.modules.filter.DropReason
import me.capcom.smsgateway.modules.filter.FilterRules
import me.capcom.smsgateway.modules.filter.FilterSettings
import me.capcom.smsgateway.modules.filter.MessageFacts
import me.capcom.smsgateway.modules.incoming.db.IncomingMessage
import me.capcom.smsgateway.modules.incoming.db.IncomingMessageType
import me.capcom.smsgateway.modules.receiver.ReceiverService
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import me.capcom.smsgateway.modules.receiver.dedup.MessageChannel
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDeliveryService
import me.capcom.smsgateway.testing.GatewayRule
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Date

@RunWith(RobolectricTestRunner::class)
class RecentMessagesTest {
    @get:Rule
    val gateway = GatewayRule()

    private val start = System.currentTimeMillis() - 60_000

    private fun row(
        text: String, at: Long, sender: String = "+15555550100", key: String? = null,
        type: IncomingMessageType = IncomingMessageType.SMS, drop: DropReason? = null,
        forwardedTo: List<String>? = emptyList(),
    ) = IncomingMessage(
        id = "$at", type = type, sender = sender, recipient = null, simNumber = null, subscriptionId = null,
        contentPreview = text, createdAt = at, conversationKey = key, dropReason = drop, forwardedTo = forwardedTo,
    )

    private fun texts(facts: MessageFacts, vararg rows: IncomingMessage) =
        RecentMessages.of(facts, rows.toList().shuffled()).map { it.text }

    @Test
    fun `the last five come oldest first and shortened`() {
        val rows = (1..7).map { row("$it", it.toLong()) }.toTypedArray()
        val facts = MessageFacts("(555) 555-0100")
        assertEquals(listOf("3", "4", "5", "6", "7"), texts(facts, *rows))

        assertEquals("a".repeat(300) + "…", texts(facts, row("a".repeat(301), 1)).single())
        assertEquals("a".repeat(299) + "…", texts(facts, row("a".repeat(299) + "🙂🙂", 1)).single())
        assertEquals("a".repeat(300), texts(facts, row("a".repeat(300), 1)).single())
    }

    @Test
    fun `only the same conversation counts`() {
        val rows = arrayOf(
            row("text", 1),
            row("someone else", 2, sender = "+15555550101"),
            row("family", 3, key = "conv-family", type = IncomingMessageType.RCS),
            row("family too", 4, sender = "Ben", key = "conv-family", type = IncomingMessageType.RCS),
        )
        assertEquals(listOf("text"), texts(MessageFacts("+15555550100"), *rows))
        assertEquals(
            listOf("family", "family too"),
            texts(
                MessageFacts("+15555550100", isGroupConversation = true, conversationKey = "conv-family"), *rows
            )
        )
        assertEquals(
            "a group without a key can't be told from another one", emptyList<String>(),
            texts(MessageFacts("+15555550100", isGroupConversation = true), *rows)
        )
    }

    @Test
    fun `what was not forwarded or has no text stays out`() = assertEquals(
        emptyList<String>(),
        texts(
            MessageFacts("+15555550100"),
            row("blocked", 1, drop = DropReason.BlockedKeyword),
            row("before the update", 2, forwardedTo = null),
            row("data", 3, type = IncomingMessageType.DATA_SMS),
            row("mms header", 4, type = IncomingMessageType.MMS),
        )
    )

    private suspend fun receive(text: String, second: Int) = gateway.get<ReceiverService>().process(
        gateway.context, InboxMessage.Text(text, "+15555550100", Date(start + second * 1000), null),
        MessageChannel.SmsBroadcast,
    )

    private suspend fun requests(): List<JsonObject> {
        gateway.get<WebhookDeliveryService>().processDue()
        return List(gateway.server.requestCount) { gateway.takeRequest() }
            .map { JsonParser.parseString(it.body!!.utf8()).asJsonObject["payload"].asJsonObject }
            .sortedBy { it["receivedAt"].asString }
    }

    @Test
    fun `only a bot that wants them gets the earlier messages`() = runBlocking {
        repeat(9) { gateway.server.enqueue(MockResponse()) }
        gateway.get<FilterSettings>().rules = FilterRules(blockedKeywords = listOf("sale"))
        gateway.addTarget("/iris") { copy(includeRecent = true) }

        receive("one", 1)
        receive("big sale", 2)
        receive("two", 3)

        val (first, second) = requests()
        assertFalse("nothing came before", first.has("recent"))
        val recent = second["recent"].asJsonArray.single().asJsonObject
        assertEquals(setOf("sender", "text", "receivedAt"), recent.keySet())
        assertEquals("one", recent["text"].asString)
        assertEquals(first["receivedAt"].asString, recent["receivedAt"].asString)
    }

    @Test
    fun `a bot gets no earlier messages by default`() = runBlocking {
        repeat(9) { gateway.server.enqueue(MockResponse()) }
        gateway.addTarget()
        receive("one", 1)
        receive("two", 2)
        assertEquals(listOf(false, false), requests().map { it.has("recent") })
    }
}
