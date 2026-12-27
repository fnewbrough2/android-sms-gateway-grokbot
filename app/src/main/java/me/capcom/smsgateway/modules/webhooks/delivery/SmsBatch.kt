package me.capcom.smsgateway.modules.webhooks.delivery

import com.aventrix.jnanoid.jnanoid.NanoIdUtils
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent

/** Joins the bodies of several `sms:received` events of one bot into one `sms:batch:received`. */
object SmsBatch {
    const val MAX_MESSAGES = 100

    /** @property count how many of the bodies, from the start, are in [json] */
    class Merged(val count: Int, val json: String)

    /** Null when there are not two that fit into [maxBytes] together. */
    fun merge(bodies: List<String>, maxBytes: Int): Merged? {
        // An event that can't be read ends the batch and is sent on its own.
        val events = bodies.asSequence()
            .map { ResponseReply.parseStrictly(it) as? JsonObject }
            .takeWhile { it?.get("payload") is JsonObject }
            .filterNotNull()

        val messages = JsonArray()
        val batch = envelope(events.firstOrNull() ?: return null, messages)
        var size = BodyLimiter.utf8Size(WebhookJson.gson.toJson(batch))
        for (event in events) {
            val message = event["payload"]
            size += BodyLimiter.utf8Size(WebhookJson.gson.toJson(message))
            if (messages.size() > 0) size++
            if (size > maxBytes) break
            messages.add(message)
        }
        return if (messages.size() < 2) null else Merged(messages.size(), WebhookJson.gson.toJson(batch))
    }

    private fun envelope(event: JsonObject, messages: JsonArray) = JsonObject().apply {
        event.entrySet().forEach { (name, value) ->
            add(
                name,
                when (name) {
                    "id" -> JsonPrimitive(NanoIdUtils.randomNanoId())
                    "event" -> JsonPrimitive(WebHookEvent.SmsBatchReceived.value)
                    "payload" -> JsonObject().apply { add("messages", messages) }
                    else -> value
                }
            )
        }
    }
}
