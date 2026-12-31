package me.capcom.smsgateway.modules.gbconfig

import com.google.gson.JsonParser
import me.capcom.smsgateway.modules.filter.UnmatchedPolicy
import me.capcom.smsgateway.modules.filter.db.WebhookFilterRule
import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The same files as `tools/test_gbconfig_schema.py`. Paths come from app/build.gradle so both
 * suites read `schemas/fixtures` rather than a copy.
 */
class GbConfigSchemaFixturesTest {
    private val fixtures = File(requireProperty("gbconfig.fixtures"))
    private val schemaFile = File(requireProperty("gbconfig.schema"))

    @Test
    fun `schema names the version 1 contract`() {
        val schema = json(schemaFile)
        val properties = schema.getAsJsonObject("properties")
        assertEquals(1, properties.getAsJsonObject("version").get("const").asInt)
        assertTrue(properties.keySet().containsAll(listOf("version", "bots", "filters", "routes", "replyRelay")))
        val relay = properties.getAsJsonObject("replyRelay")
        assertEquals(listOf("url"), relay.getAsJsonArray("required").map { it.asString })
        assertEquals(false, relay.get("additionalProperties").asBoolean)

        val defs = schema.getAsJsonObject("\$defs")
        val bot = defs.getAsJsonObject("bot").getAsJsonObject("properties").keySet()
        assertTrue(
            bot.containsAll(
                listOf("id", "name", "prefix", "webhookUrl", "authMode", "enabled", "isDefault", "secret", "autoReplyEnabled", "maxDeliveriesPerHour", "coalesceWindowSeconds",
                    "includeRecent", "maxBodyBytes", "senders", "keywords", "morePrefixes", "events", "avatar", "voiceIntro"),
            ),
        )
        assertEquals(
            WebhookTargetsService.EVENTS.map { it.value },
            defs.getAsJsonObject("bot").getAsJsonObject("properties").getAsJsonObject("events")
                .getAsJsonObject("items").getAsJsonArray("enum").map { it.asString },
        )
        val route = defs.getAsJsonObject("route").getAsJsonObject("properties").keySet()
        assertTrue(
            route.containsAll(listOf("type", "bot", "phone", "label", "title", "conversationKey", "enabled")),
        )
        val filters = defs.getAsJsonObject("filters").getAsJsonObject("properties").keySet()
        assertTrue(
            filters.containsAll(
                listOf(
                    "allowedSenders",
                    "dropOtp",
                    "dedupWindowSeconds",
                    "unmatchedPolicy",
                    "ignoreSelfEcho",
                    "rules",
                    "blockedSenders",
                    "blockedKeywords",
                    "requiredPrefixes",
                    "requiredKeywords",
                    "dropShortCodes",
                ),
            ),
        )
        val filterRule = defs.getAsJsonObject("filterRule").getAsJsonObject("properties").keySet()
        assertTrue(filterRule.containsAll(listOf("action", "match", "value", "label", "enabled")))
        assertEquals(50, defs.getAsJsonObject("bots").get("maxItems").asInt)
        assertEquals(200, defs.getAsJsonObject("routes").get("maxItems").asInt)
        assertEquals(200, defs.getAsJsonObject("filters").getAsJsonObject("properties").getAsJsonObject("rules").get("maxItems").asInt)
    }

    @Test
    fun `valid fixtures match the app`() {
        val valid = manifest().getAsJsonArray("valid")
        val files = valid.map { it.asJsonObject.get("file").asString }
        assertTrue(files.contains("valid/v1-bots-only.json"))
        assertTrue(files.contains("valid/v1-without-routes.json"))
        assertTrue(files.contains("valid/v1-with-routes.json"))
        assertTrue(files.contains("valid/v1-with-filter-rules.json"))
        assertTrue(files.contains("valid/v1-with-bot-options.json"))
        assertTrue(files.contains("valid/v1-with-avatars.json"))
        assertTrue(files.contains("valid/v1-with-voice-intros.json"))
        assertTrue(files.contains("valid/v1-with-reply-relay.json"))
        assertTrue(files.contains("valid/v1-exported.json"))
        assertTrue(files.contains("valid/v1-legacy-events.json"))
        assertTrue(files.contains("valid/v1-message-events.json"))
        assertTrue(files.contains("valid/v1-mixed-events.json"))

        valid.forEach { element ->
            val case = element.asJsonObject
            val name = case.get("name").asString
            val file = case.get("file").asString
            val config = try {
                read(file)
            } catch (e: GbConfigException) {
                throw AssertionError("$name: ${e.message}")
            }
            when (file) {
                "valid/v1-bots-only.json" -> {
                    assertNull(name, config.filters)
                    assertNull(name, config.routes)
                    assertNull(name, config.replyRelay)
                }
                "valid/v1-without-routes.json" -> {
                    assertNull(name, config.routes)
                    assertNull(name, config.filters?.rules)
                    assertNull(name, config.filters?.unmatchedPolicy)
                }
                "valid/v1-with-filter-rules.json" -> {
                    val filters = config.filters ?: throw AssertionError("$name has no filters")
                    assertEquals(name, UnmatchedPolicy.DROP_UNMATCHED, filters.unmatchedPolicy)
                    assertEquals(name, true, filters.ignoreSelfEcho)
                    val rules = filters.rules ?: throw AssertionError("$name has no filter rules")
                    assertEquals(name, 4, rules.size)
                    assertEquals(WebhookFilterRule.ACTION_BLOCK, rules[0].action)
                    assertEquals(WebhookFilterRule.MATCH_SENDER, rules[0].match)
                    assertEquals("55501", rules[0].value)
                    assertEquals(false, rules[2].enabled)
                    assertEquals("+1-555-555-0102", rules[3].value)
                    assertNull(rules[3].enabled)
                }
                "valid/v1-with-bot-options.json" -> {
                    assertEquals(name, listOf(true, null), config.bots.map { it.autoReplyEnabled })
                    assertEquals(name, listOf(180, 0), config.bots.map { it.maxDeliveriesPerHour })
                    assertEquals(name, listOf(10, 0), config.bots.map { it.coalesceWindowSeconds })
                }
                "valid/v1-with-avatars.json" -> {
                    val avatars = config.bots.map { it.avatar }
                    assertEquals(name, listOf(true, true, true, false), avatars.take(4).map { it!!.image != null })
                    assertEquals("not mentioned", listOf(null, null), avatars.drop(4))
                }
                "valid/v1-with-voice-intros.json" -> {
                    val intros = config.bots.map { it.voiceIntro }
                    assertEquals(name, listOf("audio/ogg", "audio/mpeg", "audio/mpeg"), intros.take(3).map { it!!.mimeType })
                    assertTrue(name, intros[0]!!.audio!!.copyOf(4).decodeToString() == "OggS")
                    assertTrue(name, intros[1]!!.audio!!.copyOf(3).decodeToString() == "ID3")
                    assertEquals(name, 0xFF, intros[2]!!.audio!![0].toInt() and 0xFF)
                    assertEquals("removed", null, intros[3]!!.audio)
                    assertEquals("not mentioned", listOf(null, null), intros.drop(4))
                }
                "valid/v1-with-routes.json" -> {
                    val routes = config.routes ?: throw AssertionError("$name has no routes")
                    assertEquals(name, 2, routes.size)
                    assertEquals(RoutingRule.KIND_CONTACT, routes[0].kind)
                    assertEquals("atlas", routes[0].botId)
                    assertEquals("+1-555-555-0100", routes[0].phone)
                    assertEquals(false, routes[0].enabled)
                    assertEquals(RoutingRule.KIND_GROUP, routes[1].kind)
                    assertEquals("juno", routes[1].botId)
                    assertEquals("Example Group", routes[1].title)
                    assertEquals("example-group-1", routes[1].conversationKey)
                }
                "valid/v1-with-reply-relay.json" -> {
                    val relay = config.replyRelay ?: throw AssertionError("$name has no reply relay")
                    assertEquals("https://example.com/reply-relay", relay.url)
                    assertEquals("relay-secret", String(relay.secret!!.toByteArray()))
                }
            }
        }
    }

    @Test
    fun `invalid fixtures are refused`() {
        val invalid = manifest().getAsJsonArray("invalid")
        assertTrue(invalid.size() >= 1)
        invalid.forEach { element ->
            val case = element.asJsonObject
            val name = case.get("name").asString
            assertThrows(name, GbConfigException::class.java) {
                GbConfigReader.read(fixture(case.get("file").asString).readBytes())
            }
        }
    }

    private fun read(relative: String): GbConfig =
        (GbConfigReader.read(fixture(relative).readBytes()) as ConfigPayload.Plain).config

    private fun manifest() = json(fixture("manifest.json"))

    private fun fixture(relative: String): File {
        val file = fixtures.resolve(relative)
        assertTrue(file.path, file.isFile)
        return file
    }

    private fun json(file: File) = JsonParser.parseReader(file.reader()).asJsonObject

    private fun requireProperty(name: String): String =
        checkNotNull(System.getProperty(name)) { "$name is not set" }
}
