package me.capcom.smsgateway.modules.webhooks.delivery

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import me.capcom.smsgateway.modules.filter.MessageFacts
import me.capcom.smsgateway.modules.filter.OutboundEchoGuard
import me.capcom.smsgateway.modules.filter.SenderMatcher
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.routing.DirectReplyService
import me.capcom.smsgateway.modules.webhooks.NAME
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent

/**
 * Types the reply in a bot's answer into the conversation that the event came from.
 *
 * The bot can't choose another conversation or number. An answer only has a body here when the user
 * allowed this bot to reply, see [WebhookRequest.readsResponse].
 */
class AutoReplyService(
    private val directReply: DirectReplyService,
    private val echoGuard: OutboundEchoGuard,
    private val logs: LogsService,
) {
    /**
     * Call it once per delivery, after its outcome was stored. A crash in between then loses the
     * reply instead of sending it twice.
     *
     * @param json the request that the bot answered
     */
    fun onDelivered(json: String, deliveryId: String, result: DeliveryResult) {
        if (!result.isSuccess) return
        val reply = ResponseReply.parse(result.responseBody) ?: return

        try {
            val origin = Origin.of(json) ?: return log(deliveryId, "the event has no single conversation")
            // Its own reply came back, for example from a chat with this phone's own number. Without
            // this the bot would go on answering itself.
            if (origin.messages.any { echoGuard.isEcho(it) }) {
                return log(deliveryId, "the message repeats a text this phone just sent")
            }

            val phone = origin.phoneNumber.takeIf { reply.smsFallback }
            if (origin.conversationKey == null && phone == null) {
                return log(deliveryId, "there is no open conversation to reply into")
            }
            val sent = directReply.reply(reply.text, origin.conversationKey, null, phone)
            if (sent.httpStatus != 200) return log(deliveryId, sent.message, sent.status)

            logs.insert(
                LogEntry.Priority.INFO,
                NAME,
                "The bot's reply was sent",
                mapOf("deliveryId" to deliveryId, "via" to sent.via)
            )
        } catch (e: Exception) {
            log(deliveryId, e.javaClass.simpleName)
        }
    }

    /** The text of the reply is never logged. */
    private fun log(deliveryId: String, reason: String, status: String? = null) = logs.insert(
        LogEntry.Priority.WARN,
        NAME,
        "The bot's reply was not sent",
        mapOf("deliveryId" to deliveryId, "reason" to reason, "status" to status)
    )

    private class Origin(
        val conversationKey: String?,
        /** The other side of a chat with one person. Null in a group, where an SMS reaches only one. */
        val phoneNumber: String?,
        val messages: List<MessageFacts>,
    ) {
        companion object {
            private val EVENTS = setOf(
                WebHookEvent.SmsReceived, WebHookEvent.SmsBatchReceived, WebHookEvent.MmsDownloaded,
            ).map { it.value }

            fun of(json: String): Origin? {
                val event = ResponseReply.parseStrictly(json) as? JsonObject ?: return null
                if (event.text("event") !in EVENTS) return null
                val payload = event.get("payload") as? JsonObject ?: return null
                val messages = when (val batch = payload.get("messages")) {
                    is JsonArray -> batch.mapNotNull { it as? JsonObject }
                    else -> listOf(payload)
                }.map {
                    MessageFacts(
                        sender = it.text("sender"),
                        text = it.text("message") ?: it.text("body"),
                        isGroupConversation = it.flag("isGroupConversation") || it.flag("isGroup"),
                        conversationKey = it.text("conversationKey"),
                    )
                }

                val threads = messages.map { it.conversationKey ?: it.sender }.distinct()
                if (threads.size != 1) return null
                val last = messages.last()
                return Origin(
                    conversationKey = last.conversationKey,
                    phoneNumber = last.sender
                        ?.takeIf { !last.isGroupConversation && SenderMatcher.isPhone(it) },
                    messages = messages,
                )
            }

            private fun JsonObject.text(name: String): String? =
                (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.asString?.ifBlank { null }

            private fun JsonObject.flag(name: String): Boolean =
                (get(name) as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean == true
        }
    }
}
