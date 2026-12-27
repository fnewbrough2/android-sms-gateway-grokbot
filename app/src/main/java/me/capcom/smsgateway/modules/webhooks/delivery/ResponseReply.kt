package me.capcom.smsgateway.modules.webhooks.delivery

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader

/**
 * What a bot wants to say into the conversation: `{"reply": "text"}` or `{"reply": {"text": "text"}}`.
 *
 * @property smsFallback from `{"reply": {"text": "text", "smsFallback": true}}`. The text may go out
 * as an SMS to the sender of a one-to-one message when the conversation can't be answered.
 */
data class ResponseReply(val text: String, val smsFallback: Boolean = false) {
    companion object {
        /** Null for everything that isn't clearly a reply. */
        fun parse(body: String?): ResponseReply? {
            val reply = (body?.let(::parseStrictly) as? JsonObject)?.get("reply") ?: return null
            val text = (if (reply is JsonObject) reply.get("text") else reply).asText() ?: return null
            val fallback = (reply as? JsonObject)?.get("smsFallback") as? JsonPrimitive
            return ResponseReply(text, fallback?.isBoolean == true && fallback.asBoolean)
        }

        private fun JsonElement?.asText(): String? =
            (this as? JsonPrimitive)?.takeIf { it.isString }?.asString?.trim()?.ifEmpty { null }

        /** The answer comes from another machine, so whatever Gson makes of it must not escape. */
        internal fun parseStrictly(json: String): JsonElement? = try {
            val reader = JsonReader(StringReader(json)).apply { strictness = Strictness.STRICT }
            JsonParser.parseReader(reader).takeIf { reader.peek() == JsonToken.END_DOCUMENT }
        } catch (e: Exception) {
            null
        }
    }
}
