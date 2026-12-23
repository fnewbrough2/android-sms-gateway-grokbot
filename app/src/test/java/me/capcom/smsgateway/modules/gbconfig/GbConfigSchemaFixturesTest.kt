package me.capcom.smsgateway.modules.gbconfig

import com.google.gson.JsonParser
import me.capcom.smsgateway.modules.routing.db.RoutingRule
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
        assertTrue(properties.keySet().containsAll(listOf("version", "bots", "filters", "routes")))

        val defs = schema.getAsJsonObject("\$defs")
        val bot = defs.getAsJsonObject("bot").getAsJsonObject("properties").keySet()
        assertTrue(
            bot.containsAll(
                listOf("id", "name", "prefix", "webhookUrl", "authMode", "enabled", "isDefault", "secret"),
            ),
        )
        val route = defs.getAsJsonObject("route").getAsJsonObject("properties").keySet()
        assertTrue(
            route.containsAll(listOf("type", "bot", "phone", "label", "title", "conversationKey", "enabled")),
        )
        assertEquals(50, defs.getAsJsonObject("bots").get("maxItems").asInt)
        assertEquals(200, defs.getAsJsonObject("routes").get("maxItems").asInt)
    }

    @Test
    fun `valid fixtures match the app`() {
        val valid = manifest().getAsJsonArray("valid")
        val files = valid.map { it.asJsonObject.get("file").asString }
        assertTrue(files.contains("valid/v1-without-routes.json"))
        assertTrue(files.contains("valid/v1-with-routes.json"))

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
                "valid/v1-without-routes.json" -> assertNull(name, config.routes)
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
