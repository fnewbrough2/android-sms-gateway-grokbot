package me.capcom.smsgateway.modules.receiver

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.modules.incoming.IncomingMessagesService
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import me.capcom.smsgateway.modules.receiver.dedup.MessageChannel
import me.capcom.smsgateway.modules.routing.ConversationReplyRegistry
import me.capcom.smsgateway.modules.routing.DirectReplyService
import me.capcom.smsgateway.modules.routing.LinkedConversation
import me.capcom.smsgateway.modules.routing.MmsThreadLinks
import me.capcom.smsgateway.modules.routing.RoutingRulesService
import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDeliveryService
import me.capcom.smsgateway.testing.GatewayRule
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowContentResolver
import java.util.Date

/** From the message store of Android to the bot of a group, and back into the group. */
@RunWith(RobolectricTestRunner::class)
class MmsGroupPipelineTest {
    @get:Rule
    val gateway = GatewayRule()

    private val store = MmsStore()
    private val now = System.currentTimeMillis()
    private var sent = 0

    @Before
    fun setUp() {
        ShadowContentResolver.registerProviderInternal("mms", store)
        repeat(9) { gateway.server.enqueue(MockResponse()) }
    }

    private suspend fun receiveMms(id: Long, text: String, thread: Long = 7, to: List<String> = GROUP) {
        store.messages[id] = Mms(text, thread, to, now + id)
        val message = MmsContentReader.read(gateway.context, id, 1024)!!
        gateway.get<ReceiverService>().process(
            gateway.context, gateway.get<MmsInbox>().toInboxMessage(message), MessageChannel.Mms
        )
    }

    private suspend fun receiveNotification(text: String, title: String, key: String) =
        gateway.get<ReceiverService>().process(
            gateway.context,
            InboxMessage.Notification(
                text, "Ada", true, title, false, ADA, Date(now + 400),
                conversationTitle = title, conversationKey = key,
            ),
            MessageChannel.Notification
        )

    private suspend fun requests(): List<Pair<String, JsonObject>> {
        gateway.get<WebhookDeliveryService>().processDue()
        return List(gateway.server.requestCount - sent) { gateway.takeRequest() }.map {
            sent++
            it.url.encodedPath to JsonParser.parseString(it.body!!.utf8()).asJsonObject["payload"].asJsonObject
        }
    }

    private fun addGroupRule(bot: String, title: String?, key: String?) = gateway.get<RoutingRulesService>().run {
        save(newRule(RoutingRule.KIND_GROUP, bot).copy(conversationTitle = title, conversationKey = key))
    }

    private fun openReply(key: String, title: String) = mutableListOf<String>().also { replies ->
        gateway.get<ConversationReplyRegistry>().put(
            ConversationReplyRegistry.Handle(key, title, true, "n-$key", now) { replies.add(it) }
        )
    }

    @Test
    fun `an mms group goes to the bot of its rule`() = runBlocking {
        gateway.addTarget("/default")
        val family = gateway.addTarget("/family")
        addGroupRule(family.id, null, "mms-thread:7")

        receiveMms(1, "Dinner at 7?")
        receiveMms(2, "Only for you", thread = 8, to = listOf(PHONE))

        val (group, single) = requests().sortedByDescending { it.first }
        assertEquals("/family", group.first)
        assertEquals("mms-thread:7", group.second["conversationKey"].asString)
        assertEquals("$PHONE, $ADA, $BEN", group.second["conversationTitle"].asString)
        assertEquals(true, group.second["isGroupConversation"].asBoolean)
        assertEquals(false, group.second["replyCapable"].asBoolean)
        assertEquals("/default", single.first)
        assertFalse(single.second.has("conversationKey"))
        assertFalse(single.second.has("isGroupConversation"))
    }

    @Test
    fun `a group rule can name the members`() = runBlocking {
        gateway.addTarget("/default")
        addGroupRule(gateway.addTarget("/family").id, "$PHONE, $ADA, $BEN", null)
        receiveMms(1, "Dinner at 7?")
        assertEquals("/family", requests().single().first)
    }

    @Test
    fun `the name of the group and the way back are learned from its notifications`() = runBlocking {
        gateway.addTarget("/default")
        addGroupRule(gateway.addTarget("/family").id, "Family", null)
        val replies = openReply("conv-family", "Family")

        receiveMms(1, "Dinner at 7?")
        receiveNotification("Dinner at 7?", "Family", "conv-family")
        receiveNotification("Or at 8?", "Family", "conv-family")
        receiveMms(2, "Or at 8?")
        receiveMms(3, "Say something")

        val payload = requests().last().also { assertEquals("/family", it.first) }.second
        assertEquals("mms-thread:7", payload["conversationKey"].asString)
        assertEquals(true, payload["replyCapable"].asBoolean)
        assertEquals(
            "Family",
            gateway.get<IncomingMessagesService>().select(null, 0, Long.MAX_VALUE, 1, 0).single().conversationTitle
        )

        val result = gateway.get<DirectReplyService>().reply("On my way", "mms-thread:7", null, null)
        assertEquals(200 to "mms-thread:7", result.httpStatus to result.conversationKey)
        assertEquals(listOf("On my way"), replies)
    }

    @Test
    fun `the same words in two groups link nothing`() = runBlocking {
        gateway.addTarget("/default")
        repeat(3) { round ->
            val text = "Happy holidays $round"
            receiveMms(10L * round + 1, text, thread = 7)
            receiveMms(10L * round + 2, text, thread = 8)
            receiveNotification(text, "Work", "conv-work")
            receiveNotification(text, "Family", "conv-family")
        }
        assertNull(gateway.get<MmsThreadLinks>().find("mms-thread:7"))
        assertNull(gateway.get<MmsThreadLinks>().find("mms-thread:8"))
    }

    @Test
    fun `a link needs two messages in a row`() {
        val links = gateway.get<MmsThreadLinks>()
        val family = LinkedConversation("conv-family", "Family")
        links.link("mms-thread:7", family)
        assertNull(links.find("mms-thread:7"))
        links.link("mms-thread:7", LinkedConversation("conv-work", "Work"))
        links.link("mms-thread:7", family)
        assertNull(links.find("mms-thread:7"))
        links.link("mms-thread:7", family)
        assertEquals(family, links.find("mms-thread:7"))
        assertNull(links.find(null))
    }

    private class Mms(val text: String, val thread: Long, val to: List<String>, val date: Long)

    /** The three tables of the message store that the app reads. */
    private class MmsStore : ContentProvider() {
        val messages = mutableMapOf<Long, Mms>()

        override fun onCreate() = true

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?,
        ): Cursor {
            val mms = messages.getValue(uri.pathSegments[0].toLong())
            val rows: List<Map<String, Any?>> = when (uri.pathSegments.getOrNull(1)) {
                "addr" -> when (selection) {
                    "type = 137" -> listOf(mapOf("address" to ADA))
                    "type IN (151, 130)" -> (mms.to + "insert-address-token").map { mapOf("address" to it) }
                    else -> error(selection.orEmpty())
                }

                "part" -> listOf(mapOf("_id" to 1L, "ct" to "text/plain", "text" to mms.text))
                else -> listOf(mapOf("date" to mms.date / 1000, "thread_id" to mms.thread, "sub_id" to -1))
            }
            return MatrixCursor(projection!!).apply {
                rows.forEach { row -> addRow(projection.map { row[it] }) }
            }
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }

    private companion object {
        const val PHONE = "+15555550100"
        const val ADA = "+15555550101"
        const val BEN = "+15555550102"
        val GROUP = listOf(PHONE, BEN)
    }
}
