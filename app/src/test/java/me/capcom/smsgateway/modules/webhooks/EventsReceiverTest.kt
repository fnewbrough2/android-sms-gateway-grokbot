package me.capcom.smsgateway.modules.webhooks

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.capcom.smsgateway.data.AppDatabase
import me.capcom.smsgateway.domain.EntitySource
import me.capcom.smsgateway.domain.HealthResponse
import me.capcom.smsgateway.domain.ProcessingState
import me.capcom.smsgateway.modules.events.AppEvent
import me.capcom.smsgateway.modules.events.EventBus
import me.capcom.smsgateway.modules.health.domain.HealthResult
import me.capcom.smsgateway.modules.health.domain.Status
import me.capcom.smsgateway.modules.messages.events.MessageStateChangedEvent
import me.capcom.smsgateway.modules.ping.events.PingEvent
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EventsReceiverTest {
    @get:Rule
    val gateway = GatewayRule()

    private val database get() = gateway.get<AppDatabase>().openHelper.writableDatabase

    private fun count(query: String) = database.query(query).use { it.moveToFirst(); it.getInt(0) }

    private fun queued(event: String) =
        count("SELECT COUNT(*) FROM webhook_queue WHERE event = '$event'")

    /** Events are lost until the receiver listens, so they are sent until they have an effect. */
    private suspend fun emitUntil(vararg events: AppEvent, condition: () -> Boolean) =
        withTimeout(10_000) {
            while (!condition()) {
                events.forEach { gateway.get<EventBus>().emit(it) }
                delay(20)
            }
        }

    @Test
    fun `an event that fails doesn't stop the ones after it`() = runBlocking {
        gateway.addTarget { copy(events = listOf("sms:sent", "system:ping")) }
        val receiver = EventsReceiver()
        receiver.start()

        gateway.breakRouting(true)
        emitUntil(sent("m1")) {
            count("SELECT COUNT(*) FROM logs_entries WHERE priority = 'ERROR'") > 0
        }
        gateway.breakRouting(false)

        val ping = PingEvent(HealthResponse(HealthResult(Status.PASS, emptyMap())))
        emitUntil(sent("m2"), ping) { queued("sms:sent") > 0 && queued("system:ping") > 0 }
        receiver.stop()
    }

    @Test
    fun `a sent message reaches both the legacy name and the message name`() = runBlocking {
        gateway.addTarget(path = "/legacy") { copy(events = listOf("sms:sent")) }
        gateway.addTarget(path = "/next") { copy(events = listOf("message:sent")) }
        val receiver = EventsReceiver()
        receiver.start()

        emitUntil(sent("m1")) { queued("sms:sent") == 1 && queued("message:sent") == 1 }
        assertEquals(
            listOf(WebHookEvent.SmsSent, WebHookEvent.MessageSent),
            EventsReceiver.eventsForState(ProcessingState.Sent),
        )
        receiver.stop()
    }

    private fun sent(id: String) = MessageStateChangedEvent(
        id, EntitySource.Local, setOf("+15555550100"), ProcessingState.Sent, null, 1, null
    )
}
