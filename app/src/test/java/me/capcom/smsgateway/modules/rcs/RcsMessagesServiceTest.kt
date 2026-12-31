package me.capcom.smsgateway.modules.rcs

import android.app.Notification
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import me.capcom.smsgateway.modules.filter.FilterRules
import me.capcom.smsgateway.modules.filter.FilterSettings
import me.capcom.smsgateway.modules.orchestrator.OrchestratorService
import me.capcom.smsgateway.modules.receiver.ReceiverService
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import me.capcom.smsgateway.modules.receiver.dedup.MessageChannel
import me.capcom.smsgateway.modules.routing.ConversationReplyRegistry
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDeliveryService
import me.capcom.smsgateway.testing.GatewayRule
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Date

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RcsMessagesServiceTest {
    @get:Rule
    val gateway = GatewayRule()

    private val scheduler = TestCoroutineScheduler()
    private val work = SupervisorJob()
    private val atlas =
        Person.Builder().setName("Atlas").setUri("tel:+15555550167").build()
    private lateinit var settings: RcsSettings
    private lateinit var startedAt: Date

    @Before
    fun setUp() {
        gateway.addTarget()
        repeat(5) { gateway.server.enqueue(MockResponse(code = 200)) }
        settings = gateway.get()
        settings.enabled = true
        gateway.get<OrchestratorService>().start(gateway.context, false)
        startedAt = Date(settings.ignoreBefore)
    }

    private val replies = ConversationReplyRegistry()

    private fun service() = RcsMessagesService(
        gateway.context, settings, gateway.get(), gateway.get(), gateway.get(), gateway.get(),
        gateway.get(),
        gateway.get(), CoroutineScope(StandardTestDispatcher(scheduler) + work),
        replies = replies,
    )

    private fun RcsMessagesService.post(vararg messages: Pair<String, Long>) =
        onNotification(notification(*messages), 0, "conv-atlas", "n-1") { true }

    @Test
    fun `a conversation that is let through can be answered`() {
        service().post("one" to 10)
        assertEquals(1, replies.size())
    }

    @Test
    fun `a blocked conversation can't be answered`() {
        val service = service()
        service.post("one" to 10)

        gateway.get<FilterSettings>().rules = FilterRules(blockedSenders = listOf("+15555550167"))
        service.post("one" to 10, "two" to 20)

        assertEquals("the older handle is gone as well", 0, replies.size())
    }

    @Test
    fun `a hidden one-time code can't be answered`() {
        service().post("Sensitive notification content hidden" to 10)
        assertEquals(0, replies.size())
    }

    @Test
    fun `nothing can be answered while the feature is off`() {
        settings.enabled = false
        service().post("one" to 10)
        assertEquals(0, replies.size())
    }

    private fun notification(vararg messages: Pair<String, Long>): Notification =
        NotificationCompat.Builder(gateway.context, "messages")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setStyle(
                NotificationCompat.MessagingStyle(Person.Builder().setName("You").build()).also {
                    messages.forEach { (text, offset) ->
                        it.addMessage(text, startedAt.time + offset, atlas)
                    }
                }
            )
            .build()

    /** Room stores on its own thread, so the scheduler can be idle before a message is done. */
    private fun awaitWork() {
        val end = System.nanoTime() + 10_000_000_000
        while (work.children.any()) {
            check(System.nanoTime() < end) { "Still working" }
            scheduler.advanceUntilIdle()
            Thread.sleep(1)
        }
    }

    private fun sent(): List<String> = runBlocking {
        awaitWork()
        gateway.get<WebhookDeliveryService>().processDue()
        List(gateway.server.requestCount) {
            JsonParser.parseString(gateway.takeRequest().body!!.utf8())
                .asJsonObject["payload"].asJsonObject["message"].asString
        }
    }

    @Test
    fun `an updated conversation only sends the new message`() {
        val service = service()

        service.onNotification(notification("one" to 10), 0)
        service.onNotification(notification("one" to 10, "two" to 20), 0)

        assertEquals(listOf("one", "two"), sent().sorted())
    }

    @Test
    fun `messages stay known after a restart`() {
        service().onNotification(notification("one" to 10), 0)
        awaitWork()

        service().onNotification(notification("one" to 10), 0)

        assertEquals(listOf("one"), sent())
    }

    @Test
    fun `an sms that arrives while the notification waits wins`() {
        service().onNotification(notification("hi" to 10), 0)
        runBlocking {
            gateway.get<ReceiverService>().process(
                gateway.context,
                InboxMessage.Text("hi", "+15555550167", Date(startedAt.time + 5), null),
                MessageChannel.SmsBroadcast
            )
        }

        assertEquals(listOf("hi"), sent())
    }

    @Test
    fun `a message that failed counts again when its notification comes back`() {
        val service = service()
        gateway.breakRouting(true)
        service.onNotification(notification("one" to 10), 0)
        awaitWork()
        assertEquals(emptyList<String>(), settings.processed)

        gateway.breakRouting(false)
        service.onNotification(notification("one" to 10), 0)

        assertEquals(listOf("one"), sent())
        assertEquals(1, settings.processed.size)
    }

    @Test
    fun `a cancelled message stays unknown`() {
        val service = service()
        service.onNotification(notification("one" to 10), 0)
        scheduler.runCurrent()

        work.children.forEach { it.cancel() }
        awaitWork()

        assertEquals(emptyList<String>(), settings.processed)
    }

    @Test
    fun `messages from before the start are ignored`() {
        service().onNotification(notification("old" to -1_000), 0)

        assertEquals(emptyList<String>(), sent())
    }

    @Test
    fun `nothing is read while the feature or the gateway is off`() {
        settings.enabled = false
        service().onNotification(notification("one" to 10), 0)

        settings.enabled = true
        gateway.get<OrchestratorService>().stop(gateway.context)
        service().onNotification(notification("two" to 10_000), 0)

        assertEquals(emptyList<String>(), sent())
    }
}
