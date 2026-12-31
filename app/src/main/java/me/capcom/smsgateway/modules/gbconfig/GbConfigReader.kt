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
import me.capcom.smsgateway.modules.filter.UnmatchedPolicy
import me.capcom.smsgateway.modules.filter.WebhookFilterIdentity
import me.capcom.smsgateway.modules.filter.WebhookFilterRulesService
import me.capcom.smsgateway.modules.filter.db.WebhookFilterRule
import me.capcom.smsgateway.modules.routing.GroupNames
import me.capcom.smsgateway.modules.routing.PhoneNumbers
import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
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
    /**
     * 4 MB holds the spoken introductions of 27 bots at the 64 KB cap, once base64 is counted, and
     * their pictures. 2 MB was enough for pictures alone.
     */
    const val MAX_BYTES = 4 * 1024 * 1024
    private const val MAX_BOTS = 50
    private const val MAX_ROUTES = 200
    private const val MAX_FILTER_RULES = WebhookFilterRulesService.MAX_RULES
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
        val warnings = mutableListOf<String>()
        val bots = entries.mapIndexed { index, element ->
            bot(
                element as? JsonObject ?: fail("bots[$index] must be an object"),
                "bots[$index].",
                warnings,
            )
        }
        val filters = root.value("filters")?.let {
            filters(it as? JsonObject ?: fail("filters must be an object"))
        }
        if (bots.isEmpty() && filters == null) fail("The config contains no bots and no filters")

        bots.mapNotNull { it.id }.requireUnique("id")
        bots.mapNotNull { it.prefix?.value?.let(ConfigPrefix::normalize) }.requireUnique("prefix")
        if (bots.count { it.isDefault == true } > 1) fail("Only one bot can have isDefault")

        val routes = root.value("routes")?.let { element ->
            val entries = element as? JsonArray ?: fail("routes must be a list")
            if (entries.size() > MAX_ROUTES) fail("The config has more than $MAX_ROUTES routes")
            entries.mapIndexed { index, item ->
                route(item as? JsonObject ?: fail("routes[$index] must be an object"), "routes[$index].", bots)
            }.also { requireUniqueRoutes(it) }
        }
        val replyRelay = root.value("replyRelay")?.let {
            replyRelay(it as? JsonObject ?: fail("replyRelay must be an object"))
        }

        return GbConfig(bots, filters, routes, replyRelay, warnings)
    }

    private fun replyRelay(json: JsonObject): ConfigReplyRelay {
        val unknown = json.keySet().filter { it != "url" && it != "secret" }
        if (unknown.isNotEmpty()) fail("replyRelay has an unknown field")
        val url = json.text("url", "replyRelay.")?.trimEnd('/')?.ifEmpty { null }
            ?: fail("replyRelay.url is missing")
        val normalized = try {
            WebhookUrls.requireValid(url).trimEnd('/')
        } catch (e: IllegalArgumentException) {
            fail("replyRelay.url must start with https://")
        }
        val secret = json.text("secret", "replyRelay.")?.ifEmpty { null }?.toByteArray(Charsets.UTF_8)
        return ConfigReplyRelay(normalized, secret?.let(::ConfigSecret))
    }

    private fun bot(json: JsonObject, path: String, warnings: MutableList<String>): ConfigBot {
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
                "legacy-smsgate" -> WebhookAuthMode.LEGACY_SMSGATE
                else -> fail("${path}authMode must be hmac-sha256, bearer or legacy-smsgate")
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
            autoReplyEnabled = json.flag("autoReplyEnabled", path),
            maxDeliveriesPerHour = json.int("maxDeliveriesPerHour", path, WebhookTarget.DELIVERIES_PER_HOUR_RANGE),
            coalesceWindowSeconds = json.int("coalesceWindowSeconds", path, WebhookTarget.COALESCE_WINDOW_RANGE),
            includeRecent = json.flag("includeRecent", path),
            maxBodyBytes = json.int("maxBodyBytes", path, WebhookTarget.MAX_BODY_BYTES_RANGE),
            senders = json.texts("senders", path),
            keywords = json.texts("keywords", path),
            morePrefixes = json.texts("morePrefixes", path),
            events = json.texts("events", path)?.onEach { event ->
                if (WebhookTargetsService.EVENTS.none { it.value == event }) {
                    fail("${json.who(path)} has $event, which a bot can't get. Use one of: ${validEvents()}.")
                }
            }.also { events ->
                val names = events.orEmpty()
                val who = json.who(path)
                WebhookTargetsService.duplicateEventNames(names).forEach { (legacy, modern) ->
                    warnings += "$who gets two notifications when a message is ${stateWord(modern)}, " +
                        "from ${eventTitle(modern)} and ${eventTitle(legacy)}. " +
                        "Keep one of those. The person who received the text is not notified twice."
                }
                val modern = names.filter { it.startsWith("message:") }
                if (modern.isNotEmpty()) {
                    warnings += "$who uses ${modern.joinToString(" · ") { eventTitle(it) }}. " +
                        "This file imports fine on this phone. " +
                        "That only matters if you take the file back to a phone with version 1.7, " +
                        "which will refuse those names."
                }
            },
            avatar = json.text("avatar", path)?.let { ConfigAvatar.parse(it, "${path}avatar") },
            // A clip that can't be played is left out. The bot itself is still imported.
            voiceIntro = json.text("voiceIntro", path)?.let(ConfigVoiceIntro::parse),
        )
    }

    private fun route(json: JsonObject, path: String, bots: List<ConfigBot>): ConfigRoute {
        val kind = when (json.text("type", path)) {
            "contact" -> RoutingRule.KIND_CONTACT
            "group" -> RoutingRule.KIND_GROUP
            null -> fail("${path}type is missing")
            else -> fail("${path}type must be contact or group")
        }
        val botId = json.text("bot", path)?.ifEmpty { null } ?: fail("${path}bot is missing")
        if (bots.none { it.id == botId }) fail("${path}bot is not a bot in this config")

        val phone = json.text("phone", path)?.ifEmpty { null }
        val title = json.text("title", path)?.ifEmpty { null }
        val key = json.text("conversationKey", path)?.ifEmpty { null }
        when (kind) {
            RoutingRule.KIND_CONTACT -> if (phone == null || PhoneNumbers.digits(phone).isEmpty()) {
                fail("${path}phone must contain a digit")
            }

            RoutingRule.KIND_GROUP -> if (title == null && key == null) {
                fail("${path}title or conversationKey is missing")
            }
        }
        return ConfigRoute(
            kind = kind,
            botId = botId,
            phone = phone,
            label = json.text("label", path)?.ifEmpty { null },
            title = title,
            conversationKey = key,
            enabled = json.flag("enabled", path),
        )
    }

    private fun requireUniqueRoutes(routes: List<ConfigRoute>) {
        routes.forEachIndexed { index, route ->
            val earlier = routes.take(index)
            val duplicate = earlier.any {
                it.kind == route.kind && when (route.kind) {
                    RoutingRule.KIND_CONTACT -> PhoneNumbers.matches(it.phone.orEmpty(), route.phone)
                    else -> GroupNames.key(it.title) == GroupNames.key(route.title) &&
                            it.conversationKey?.trim().orEmpty() == route.conversationKey?.trim().orEmpty()
                }
            }
            if (duplicate) fail("routes[$index] repeats an earlier route")
        }
    }

    private fun filters(json: JsonObject): ConfigFilters {
        val path = "filters."
        val window = json.int("dedupWindowSeconds", path, FilterSettings.DEDUP_WINDOW_RANGE)
        val policy = json.text("unmatchedPolicy", path)
        if (policy != null && UnmatchedPolicy.fromWire(policy) == null) {
            fail("${path}unmatchedPolicy must be route_to_default_bot or drop_unmatched")
        }
        val rules = json.value("rules")?.let { element ->
            val entries = element as? JsonArray ?: fail("${path}rules must be a list")
            if (entries.size() > MAX_FILTER_RULES) {
                fail("The config has more than $MAX_FILTER_RULES filter rules")
            }
            entries.mapIndexed { index, item ->
                filterRule(item as? JsonObject ?: fail("${path}rules[$index] must be an object"), "${path}rules[$index].")
            }.also { requireUniqueFilterRules(it) }
        }
        return ConfigFilters(
            allowedSenders = json.texts("allowedSenders", path),
            dropOneTimeCodes = json.flag("dropOtp", path),
            dedupWindowSeconds = window,
            unmatchedPolicy = policy?.let(UnmatchedPolicy::fromWire),
            ignoreSelfEcho = json.flag("ignoreSelfEcho", path),
            rules = rules,
            blockedSenders = json.texts("blockedSenders", path),
            blockedKeywords = json.texts("blockedKeywords", path),
            requiredPrefixes = json.texts("requiredPrefixes", path),
            requiredKeywords = json.texts("requiredKeywords", path),
            dropShortCodes = json.flag("dropShortCodes", path),
        )
    }

    private fun filterRule(json: JsonObject, path: String): ConfigFilterRule {
        val action = json.text("action", path) ?: fail("${path}action is missing")
        if (action !in WebhookFilterRule.ACTIONS) fail("${path}action must be block or allow")
        val match = json.text("match", path) ?: fail("${path}match is missing")
        if (match !in WebhookFilterRule.MATCHES) fail("${path}match must be sender, keyword, or prefix")
        val value = json.text("value", path)?.ifEmpty { null } ?: fail("${path}value is missing")
        if (value.length > WebhookFilterRule.VALUE_MAX) fail("${path}value is too long")
        val label = json.text("label", path)?.ifEmpty { null }
        if (label != null && label.length > WebhookFilterRule.LABEL_MAX) fail("${path}label is too long")
        return ConfigFilterRule(
            action = action,
            match = match,
            value = value,
            label = label,
            enabled = json.flag("enabled", path),
        )
    }

    private fun requireUniqueFilterRules(rules: List<ConfigFilterRule>) {
        rules.forEachIndexed { index, rule ->
            val key = WebhookFilterIdentity.key(rule.action, rule.match, rule.value)
            val duplicate = rules.take(index).any {
                WebhookFilterIdentity.key(it.action, it.match, it.value) == key
            }
            if (duplicate) fail("filters.rules[$index] repeats an earlier rule")
        }
    }

    private fun List<String>.requireUnique(field: String) {
        val double = groupingBy { it }.eachCount().entries.find { it.value > 1 } ?: return
        fail("Two bots have the $field ${double.key}")
    }

    private fun JsonObject.value(name: String): JsonElement? = get(name)?.takeUnless { it.isJsonNull }

    /** The name a person gave the bot, or its id, so a warning is not a field path. */
    private fun JsonObject.who(path: String): String =
        text("name", path)?.takeIf { it.isNotEmpty() }
            ?: text("id", path)?.takeIf { it.isNotEmpty() }
            ?: text("prefix", path)?.takeIf { it.isNotEmpty() }
            ?: "This bot"

    /** The same words as the checkboxes in the bot editor. */
    private fun eventTitle(event: String): String = when (event) {
        "sms:received" -> "SMS and RCS received"
        "mms:downloaded" -> "MMS received, with attachments"
        "mms:received" -> "MMS announced, before its download"
        "message:sent" -> "Message sent"
        "message:delivered" -> "Message delivered"
        "message:failed" -> "Message failed, with the reason"
        "message:cancelled" -> "Message cancelled"
        "sms:sent" -> "SMS sent (older name)"
        "sms:delivered" -> "SMS delivered (older name)"
        "sms:failed" -> "SMS failed, with the reason (older name)"
        "sms:cancelled" -> "SMS cancelled (older name)"
        "sms:data-received" -> "Data SMS received"
        "system:ping" -> "Heartbeat"
        "app:started" -> "Gateway started"
        else -> event
    }

    /** Recommended names first. The four older outgoing names are a separate group. */
    private fun validEvents(): String {
        val recommended = listOf(
            "sms:received",
            "mms:downloaded",
            "mms:received",
            "message:sent",
            "message:delivered",
            "message:failed",
            "message:cancelled",
            "sms:data-received",
            "system:ping",
            "app:started",
        )
        val older = listOf("sms:sent", "sms:delivered", "sms:failed", "sms:cancelled")
        return recommended.joinToString(" · ") { eventTitle(it) } +
            ". Older: " + older.joinToString(" · ") { eventTitle(it).substringBefore(" (") }
    }

    private fun stateWord(modern: String): String = when (modern) {
        "message:sent" -> "sent"
        "message:delivered" -> "delivered"
        "message:failed" -> "failed"
        "message:cancelled" -> "cancelled"
        else -> modern
    }

    private fun JsonObject.text(name: String, path: String): String? =
        value(name)?.let { text(it, path + name) }

    private fun JsonObject.texts(name: String, path: String): List<String>? =
        array(name, path)?.mapIndexed { index, element -> text(element, "$path$name[$index]") }
            ?.filter(String::isNotEmpty)?.distinct()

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

    private fun JsonObject.int(name: String, path: String, range: IntRange): Int? =
        int(name, path)?.also {
            if (it !in range) fail("$path$name must be from ${range.first} to ${range.last}")
        }

    private fun JsonObject.array(name: String, path: String): JsonArray? = value(name)?.let {
        it as? JsonArray ?: fail("$path$name must be a list")
    }

    private fun JsonArray?.orEmpty() = this ?: JsonArray()

    private fun fail(message: String): Nothing = throw GbConfigException(message)

    private const val NOT_A_CONFIG = "This is not a Grok Bot config"
}
