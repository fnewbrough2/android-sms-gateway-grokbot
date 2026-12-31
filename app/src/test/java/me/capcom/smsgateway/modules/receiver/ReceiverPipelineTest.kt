package me.capcom.smsgateway.modules.receiver

import android.Manifest
import android.app.Application
import android.provider.Telephony.Sms.Intents
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.capcom.smsgateway.modules.filter.FilterRules
import me.capcom.smsgateway.modules.filter.FilterSettings
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.gateway.inbox.InboxUploadRepository
import me.capcom.smsgateway.modules.incoming.IncomingMessagesService
import me.capcom.smsgateway.modules.incoming.db.IncomingMessageType
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import me.capcom.smsgateway.modules.receiver.dedup.MessageChannel
import me.capcom.smsgateway.modules.settings.PreferencesStorage
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDeliveryService
import me.capcom.smsgateway.testing.GatewayRule
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.Date

/** From an incoming message to the HTTP request that a bot gets. */
@RunWith(RobolectricTestRunner::class)
class ReceiverPipelineTest {
    @get:Rule
    val gateway = GatewayRule()

    private val receiver get() = gateway.get<ReceiverService>()
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() {
        repeat(5) { gateway.server.enqueue(MockResponse(code = 200)) }
    }

    private fun sms(text: String, sender: String = "+15555550167") =
        InboxMessage.Text(text, sender, Date(now), null)

    private fun notification(
        text: String,
        sender: String = "+15555550167",
        senderName: String? = "Atlas",
        groupName: String? = null,
    ) = InboxMessage.Notification(
        text, senderName, groupName != null, groupName, false, sender, Date(now + 400)
    )

    private suspend fun receive(channel: MessageChannel, message: InboxMessage) =
        receiver.process(gateway.context, message, channel)

    private suspend fun sent(): List<Pair<String, JsonObject>> {
        gateway.get<WebhookDeliveryService>().processDue()
        return List(gateway.server.requestCount) {
            val request = gateway.takeRequest()
            request.url.encodedPath to
                    JsonParser.parseString(request.body!!.utf8()).asJsonObject
        }.sortedBy { it.first }
    }

    private suspend fun saved() = gateway.get<IncomingMessagesService>()
        .select(null, 0, Long.MAX_VALUE, 100, 0)

    @Test
    fun `an sms that also shows up as a notification fires once`() = runBlocking {
        gateway.addTarget()

        receive(MessageChannel.SmsBroadcast, sms("Atlas: hi"))
        receive(MessageChannel.Notification, notification("Atlas: hi"))

        val (_, event) = sent().single()
        assertEquals("sms:received", event["event"].asString)
        val payload = event["payload"].asJsonObject
        assertEquals("sms_received", payload["source"].asString)
        assertEquals("Atlas: hi", payload["message"].asString)
        assertEquals(saved().single().id, payload["messageId"].asString)
        assertTrue(payload["messageId"].asString.startsWith("text:"))
        assertEquals("+15555550167", payload["sender"].asString)
        assertEquals(1, saved().size)
    }

    @Test
    fun `a notification that comes first also fires once`() = runBlocking {
        gateway.addTarget()

        receive(MessageChannel.Notification, notification("Atlas: hi"))
        receive(MessageChannel.SmsBroadcast, sms("Atlas: hi"))

        assertEquals(
            "rcs_notification",
            sent().single().second["payload"].asJsonObject["source"].asString
        )
    }

    @Test
    fun `an rcs message fires with its group and sender name`() = runBlocking {
        gateway.addTarget()

        receive(MessageChannel.Notification, notification("Dinner?", groupName = "Family"))

        val payload = sent().single().second["payload"].asJsonObject
        assertEquals("rcs_notification", payload["source"].asString)
        assertEquals("Dinner?", payload["message"].asString)
        assertEquals("Atlas", payload["senderName"].asString)
        assertEquals("Family", payload["groupName"].asString)
        assertEquals(true, payload["isGroup"].asBoolean)
        assertEquals(IncomingMessageType.RCS, saved().single().type)
    }

    @Test
    fun `messages go to the bot whose prefix matches`() = runBlocking {
        gateway.addTarget("/default")
        gateway.addTarget("/atlas") { copy(prefixes = listOf("Atlas:")) }
        gateway.addTarget("/juno") { copy(prefixes = listOf("Juno:")) }

        receive(MessageChannel.SmsBroadcast, sms("Atlas: one"))
        receive(MessageChannel.Notification, notification("Juno: two"))
        receive(MessageChannel.SmsBroadcast, sms("three"))

        assertEquals(
            listOf("/atlas" to "Atlas: one", "/default" to "three", "/juno" to "Juno: two"),
            sent().map { (path, event) ->
                path to event["payload"].asJsonObject["message"].asString
            }
        )
    }

    @Test
    fun `a dropped code never leaves the phone and isn't kept in clear text`() = runBlocking {
        gateway.addTarget()
        gateway.get<FilterSettings>().rules = FilterRules(dropOneTimeCodes = true)

        receive(MessageChannel.SmsBroadcast, sms("Your verification code is 482913", "72345"))
        receive(MessageChannel.Notification, notification("Your verification code is 482913", "72345", null))

        assertEquals(0, sent().size)
        assertEquals(1, saved().size)
        assertFalse(saved().toString().contains("482913"))
    }

    @Test
    fun `a message whose webhooks can't be queued isn't saved either`() = runBlocking {
        gateway.addTarget()
        gateway.breakRouting(true)
        assertTrue(runCatching { receive(MessageChannel.SmsBroadcast, sms("hi")) }.isFailure)
        assertEquals("nothing says that it was handled", 0, saved().size)

        gateway.breakRouting(false)
        receive(MessageChannel.SmsProvider, sms("hi"))

        assertEquals("hi", sent().single().second["payload"].asJsonObject["message"].asString)
        assertEquals(1, saved().size)
    }

    private fun turnOnCloudInbox() {
        gateway.get<GatewaySettings>().enabled = true
        PreferencesStorage(gateway.get(), "encryption").set("passphrase", "test")
    }

    /** Uploads are encrypted in the background, and a second row would come right after the first. */
    private suspend fun uploads(): List<String> {
        val repository = gateway.get<InboxUploadRepository>()
        withTimeout(10_000) { while (repository.getPending().isEmpty()) delay(20) }
        delay(500)
        return repository.getPending().map { it.type }
    }

    @Test
    fun `the cloud inbox gets a duplicate once`() = runBlocking {
        turnOnCloudInbox()

        receive(MessageChannel.SmsBroadcast, sms("hi"))
        // The provider can have another date for the same message, so its id differs as well.
        receive(MessageChannel.SmsProvider, InboxMessage.Text("hi", "+15555550167", Date(now + 900), null))
        receive(MessageChannel.Notification, notification("hi"))

        assertEquals(listOf("SMS"), uploads())
    }

    @Test
    fun `the cloud inbox gets the sms when the notification was first`() = runBlocking {
        turnOnCloudInbox()

        receive(MessageChannel.Notification, notification("hi"))
        receive(MessageChannel.SmsBroadcast, sms("hi"))
        receive(MessageChannel.SmsProvider, InboxMessage.Text("hi", "+15555550167", Date(now + 900), null))

        assertEquals(listOf("SMS"), uploads())
    }

    @Test
    fun `an export uploads messages again`() = runBlocking {
        turnOnCloudInbox()
        receive(MessageChannel.SmsBroadcast, sms("hi"))
        uploads()
        val repository = gateway.get<InboxUploadRepository>()
        repository.complete(repository.getPending().map { it.id })

        receiver.process(gateway.context, sms("hi"), channel = null)

        assertEquals(listOf("SMS"), uploads())
    }

    @Test
    fun `one sms seen twice uploads once`() = runBlocking {
        turnOnCloudInbox()
        val message = sms("hi")
        receive(MessageChannel.SmsBroadcast, message)
        val repository = gateway.get<InboxUploadRepository>()
        uploads()
        repository.complete(repository.getPending().map { it.id })

        receive(MessageChannel.SmsProvider, message)

        // The upload is encrypted and inserted on a background dispatcher. The
        // queue stays empty until that work runs, so reading it immediately
        // passes even when this second sight is uploaded. Give that work a
        // second, and fail as soon as a row shows up.
        val deadline = System.currentTimeMillis() + 1_000
        var pending = repository.getPending().map { it.type }
        while (pending.isEmpty() && System.currentTimeMillis() < deadline) {
            delay(20)
            pending = repository.getPending().map { it.type }
        }
        assertEquals(emptyList<String>(), pending)
    }

    @Test
    fun `a message saved without a passphrase uploads on export`() = runBlocking {
        gateway.get<GatewaySettings>().enabled = true
        val message = sms("hi")
        receive(MessageChannel.SmsBroadcast, message)
        val repository = gateway.get<InboxUploadRepository>()
        delay(200)
        assertEquals(emptyList<Long>(), repository.getPending().map { it.id })

        PreferencesStorage(gateway.get(), "encryption").set("passphrase", "test")
        receiver.process(gateway.context, message, channel = null)

        assertEquals(listOf("SMS"), uploads())
        assertEquals(message.id, repository.getPending().single().messageId)
    }

    @Test
    fun `only the phone app can deliver messages`() {
        receiver.start(gateway.context)

        val permissions = shadowOf(gateway.context as Application).registeredReceivers
            .filter { it.broadcastReceiver is MessagesReceiver || it.broadcastReceiver is MmsReceiver }
            .flatMap { wrapper ->
                wrapper.intentFilter.actionsIterator().asSequence()
                    .map { it to wrapper.broadcastPermission }
            }.toMap()

        assertEquals(
            mapOf(
                Intents.SMS_RECEIVED_ACTION to Manifest.permission.BROADCAST_SMS,
                Intents.DATA_SMS_RECEIVED_ACTION to Manifest.permission.BROADCAST_SMS,
                Intents.WAP_PUSH_RECEIVED_ACTION to Manifest.permission.BROADCAST_WAP_PUSH,
            ),
            permissions
        )
    }

    @Test
    fun `a blocked sender doesn't wake a bot`() = runBlocking {
        gateway.addTarget()
        gateway.get<FilterSettings>().rules = FilterRules(blockedSenders = listOf("+15555550167"))

        receive(MessageChannel.SmsBroadcast, sms("hi"))
        receive(MessageChannel.SmsBroadcast, sms("hi", sender = "+15555550180"))

        assertEquals(
            "+15555550180",
            sent().single().second["payload"].asJsonObject["sender"].asString
        )
    }
}
