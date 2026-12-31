package me.capcom.smsgateway.modules.webhooks

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import me.capcom.smsgateway.domain.ProcessingState
import me.capcom.smsgateway.helpers.SubscriptionsHelper
import me.capcom.smsgateway.modules.events.AppEvent
import me.capcom.smsgateway.modules.events.EventBus
import me.capcom.smsgateway.modules.events.EventsReceiver
import me.capcom.smsgateway.modules.filter.MessageFacts
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.messages.events.MessageStateChangedEvent
import me.capcom.smsgateway.modules.ping.events.PingEvent
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.modules.webhooks.payload.SmsEventPayload
import org.koin.core.component.get
import java.util.Date

class EventsReceiver : EventsReceiver() {
    override suspend fun collect(eventBus: EventBus) {
        coroutineScope {
            launch {
                collectSafely<PingEvent>(eventBus) {
                    Log.d("EventsReceiver", "Event: $it")

                    get<WebHooksService>().emit(
                        get(),
                        WebHookEvent.SystemPing,
                        mapOf("health" to it.health)
                    )
                }
            }

            launch {
                collectSafely<MessageStateChangedEvent>(eventBus) { event ->
                    Log.d("EventsReceiver", "Event: $event")

                    // Legacy sms:* first, then message:*. Each registration matches one name.
                    val eventsToEmit = eventsForState(event.state)
                    if (eventsToEmit.isEmpty()) return@collectSafely

                    // Get sender's device number using SubscriptionsHelper
                    val context = get<android.content.Context>()
                    val sender = event.simNumber?.let { simIndex ->
                        SubscriptionsHelper.getPhoneNumber(context, simIndex - 1)
                    }

                    event.phoneNumbers.forEach { destination ->
                        val payload = when (eventsToEmit.first()) {
                            WebHookEvent.SmsSent -> SmsEventPayload.SmsSent(
                                messageId = event.id,
                                simNumber = event.simNumber,
                                partsCount = event.partsCount ?: -1,
                                sentAt = Date(),
                                sender = sender,
                                recipient = destination,
                            )

                            WebHookEvent.SmsDelivered -> SmsEventPayload.SmsDelivered(
                                messageId = event.id,
                                simNumber = event.simNumber,
                                deliveredAt = Date(),
                                sender = sender,
                                recipient = destination,
                            )

                            WebHookEvent.SmsFailed -> SmsEventPayload.SmsFailed(
                                messageId = event.id,
                                simNumber = event.simNumber,
                                failedAt = Date(),
                                reason = event.error ?: "Unknown",
                                sender = sender,
                                recipient = destination,
                            )

                            WebHookEvent.SmsCancelled -> SmsEventPayload.SmsCancelled(
                                messageId = event.id,
                                simNumber = event.simNumber,
                                cancelledAt = Date(),
                                sender = sender,
                                recipient = destination,
                            )

                            else -> return@forEach
                        }

                        eventsToEmit.forEach { eventType ->
                            get<WebHooksService>().emit(
                                get(),
                                eventType,
                                payload,
                                // Receipts are routed by the other party of the conversation.
                                MessageFacts(sender = destination)
                            )
                        }
                    }
                }
            }
        }
    }

    companion object {
        fun eventsForState(state: ProcessingState): List<WebHookEvent> = when (state) {
            ProcessingState.Sent -> listOf(WebHookEvent.SmsSent, WebHookEvent.MessageSent)
            ProcessingState.Delivered -> listOf(
                WebHookEvent.SmsDelivered,
                WebHookEvent.MessageDelivered,
            )

            ProcessingState.Failed -> listOf(WebHookEvent.SmsFailed, WebHookEvent.MessageFailed)
            ProcessingState.Cancelled -> listOf(
                WebHookEvent.SmsCancelled,
                WebHookEvent.MessageCancelled,
            )

            else -> emptyList()
        }
    }

    /** One event that fails must not end the collection of this and every other kind. */
    private suspend inline fun <reified T : AppEvent> collectSafely(
        eventBus: EventBus,
        crossinline block: suspend (T) -> Unit,
    ) = eventBus.collect<T> { event ->
        try {
            block(event)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            get<LogsService>().insert(
                LogEntry.Priority.ERROR,
                NAME,
                "Can't send a webhook for an event",
                mapOf("event" to event.name, "error" to e.toString())
            )
        }
    }
}
