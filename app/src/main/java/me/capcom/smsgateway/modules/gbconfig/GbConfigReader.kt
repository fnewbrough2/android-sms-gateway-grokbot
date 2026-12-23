package me.capcom.smsgateway.modules.gbconfig

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import me.capcom.smsgateway.modules.filter.FilterSettings
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookSecret
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookUrls
import java.io.CharArrayReader
import java.io.InputStream
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

sealed class ConfigPayload {
    data class Plain(val config: GbConfig) : ConfigPayload()
    data class Encrypted(val envelope: GbConfigEnvelope) : ConfigPayload()
}

/**
 * Reads `.gbconfig` files and QR codes. The content decides whether it is encrypted, because file
 * names get lost in downloads and QR codes have none.
 *
 * Unknown fields are ignored, wrong ones are errors: an import should never be half understood.
 * `tools/gbconfig_gen.py` applies the same rules.
 */
object GbConfigReader {
    const val VERSION = 1
    const val MAX_BYTES = 256 * 1024
    private const val MAX_BOTS = 50
    private val ID = Regex("[A-Za-z0-9._-]{1,64}")

    fun read(bytes: ByteArray): ConfigPayload {
        val root = parse(bytes)
        return if (root.has("format")) ConfigPayload.Encrypted(GbConfigEnvelope.from(root))
        else ConfigPayload.Plain(config(root))
    }

    /** @param bytes the decrypted content of an encrypted file */
    fun readPlain(bytes: ByteArray): GbConfig = config(parse(bytes))

    /** Stops one byte after the limit, so that [read] can tell that the file is too large. */
    fun readLimited(input: InputStream): ByteArray {
        val buffer = ByteArray(MAX_BYTES + 1)
        var size = 0
        while (size < buffer.size) {
            val count = input.read(buffer, size, buffer.size - size)
            if (count < 0) break
            size += count
        }
        return buffer.copyOf(size).also { buffer.fill(0) }
    }

    private fun parse(bytes: ByteArray): JsonObject {
        if (bytes.size > MAX_BYTES) fail("The file is too large for a Grok Bot config")

        val chars = CharArray(bytes.size)
        try {
            val buffer = CharBuffer.wrap(chars)
            val result = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes), buffer, true)
            if (result.isError) fail(NOT_A_CONFIG)

            // Windows editors put a byte order mark at the start.
            val start = if (buffer.position() > 0 && chars[0] == '\uFEFF') 1 else 0
            val reader = JsonReader(CharArrayReader(chars, start, buffer.position() - start))
            reader.strictness = Strictness.STRICT
            val root = try {
                JsonParser.parseReader(reader).also {
                    if (reader.peek() != JsonToken.END_DOCUMENT) fail(NOT_A_CONFIG)
                }
            } catch (e: GbConfigException) {
                throw e
            } catch (e: Exception) {
                // The original message quotes the file, which can contain secrets.
                fail(NOT_A_CONFIG)
            }
            return root as? JsonObject ?: fail(NOT_A_CONFIG)
        } finally {
            chars.fill('\u0000')
        }
    }

    private fun config(root: JsonObject): GbConfig {
        val version = root.int("version", "") ?: fail(NOT_A_CONFIG)
        if (version != VERSION) {
            fail("Config version $version is not supported, this app reads version $VERSION")
        }

        val entries = root.array("bots", "").orEmpty()
        if (entries.size() > MAX_BOTS) fail("The config has more than $MAX_BOTS bots")
        val bots = entries.mapIndexed { index, element ->
            bot(element as? JsonObject ?: fail("bots[$index] must be an object"), "bots[$index].")
        }
        val filters = root.value("filters")?.let {
            filters(it as? JsonObject ?: fail("filters must be an object"))
        }
        if (bots.isEmpty() && filters == null) fail("The config contains no bots and no filters")

        bots.mapNotNull { it.id }.requireUnique("id")
        bots.mapNotNull { it.prefix?.value?.let(ConfigPrefix::normalize) }.requireUnique("prefix")
        if (bots.count { it.isDefault == true } > 1) fail("Only one bot can have isDefault")

        return GbConfig(bots, filters)
    }

    private fun bot(json: JsonObject, path: String): ConfigBot {
        val id = json.text("id", path)?.ifEmpty { null }
        if (id != null && !ID.matches(id)) {
            fail("${path}id can have up to 64 letters, digits, dots, dashes and underscores")
        }

        val prefix = if (json.has("prefix")) {
            val value = json.text("prefix", path)?.ifEmpty { null }
            if (value != null && ConfigPrefix.normalize(value).isEmpty()) {
                fail("${path}prefix needs a word before the colon")
            }
            ConfigPrefix(value)
        } else null
        if (id == null && prefix?.value == null) fail("${path}id is missing")

        val url = json.text("webhookUrl", path)?.ifEmpty { null } ?: fail("${path}webhookUrl is missing")

        return ConfigBot(
            id = id,
            name = json.text("name", path)?.ifEmpty { null },
            prefix = prefix,
            url = try {
                WebhookUrls.requireValid(url)
            } catch (e: IllegalArgumentException) {
                fail("${path}webhookUrl must start with https://")
            },
            authMode = when (json.text("authMode", path)) {
                null -> null
                "hmac-sha256" -> WebhookAuthMode.GROKBOT_HMAC
                "bearer" -> WebhookAuthMode.BEARER
                else -> fail("${path}authMode must be hmac-sha256 or bearer")
            },
            enabled = json.flag("enabled", path),
            isDefault = json.flag("isDefault", path),
            secret = json.text("secret", path)?.ifEmpty { null }?.let {
                try {
                    ConfigSecret(WebhookSecret.normalize(it).toByteArray())
                } catch (e: IllegalArgumentException) {
                    fail("${path}secret can only have printable ASCII characters without spaces")
                }
            },
        )
    }

    private fun filters(json: JsonObject): ConfigFilters {
        val path = "filters."
        val window = json.int("dedupWindowSeconds", path)
        val range = FilterSettings.DEDUP_WINDOW_RANGE
        if (window != null && window !in range) {
            fail("${path}dedupWindowSeconds must be from ${range.first} to ${range.last}")
        }
        return ConfigFilters(
            allowedSenders = json.array("allowedSenders", path)?.mapIndexed { index, element ->
                text(element, "${path}allowedSenders[$index]")
            }?.filter(String::isNotEmpty)?.distinct(),
            dropOneTimeCodes = json.flag("dropOtp", path),
            dedupWindowSeconds = window,
        )
    }

    private fun List<String>.requireUnique(field: String) {
        val double = groupingBy { it }.eachCount().entries.find { it.value > 1 } ?: return
        fail("Two bots have the $field ${double.key}")
    }

    private fun JsonObject.value(name: String): JsonElement? = get(name)?.takeUnless { it.isJsonNull }

    private fun JsonObject.text(name: String, path: String): String? =
        value(name)?.let { text(it, path + name) }

    private fun text(element: JsonElement, path: String): String {
        val value = (element as? JsonPrimitive)?.takeIf { it.isString }?.asString?.trim()
            ?: fail("$path must be a text")
        // The app edits rules as lines, so a line break would turn into another rule.
        if (value.any(Char::isISOControl)) fail("$path must not contain line breaks")
        return value
    }

    private fun JsonObject.flag(name: String, path: String): Boolean? = value(name)?.let {
        (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isBoolean)?.asBoolean
            ?: fail("$path$name must be true or false")
    }

    internal fun JsonObject.int(name: String, path: String): Int? = value(name)?.let {
        try {
            (it as JsonPrimitive).takeIf(JsonPrimitive::isNumber)!!
                .let { number -> BigDecimal(number.asString).intValueExact() }
        } catch (e: Exception) {
            fail("$path$name must be a whole number")
        }
    }

    private fun JsonObject.array(name: String, path: String): JsonArray? = value(name)?.let {
        it as? JsonArray ?: fail("$path$name must be a list")
    }

    private fun JsonArray?.orEmpty() = this ?: JsonArray()

    private fun fail(message: String): Nothing = throw GbConfigException(message)

    private const val NOT_A_CONFIG = "This is not a Grok Bot config"
}
