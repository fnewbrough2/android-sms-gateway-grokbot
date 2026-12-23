package me.capcom.smsgateway.modules.gbconfig

import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GbConfigReaderTest {
    private fun read(text: String): GbConfig =
        (GbConfigReader.read(text.toByteArray()) as ConfigPayload.Plain).config

    private fun error(text: String): String =
        assertThrows(GbConfigException::class.java) { GbConfigReader.read(text.toByteArray()) }.message!!

    @Test
    fun `reads every field`() {
        val config = read(
            """{"version": 1,
              "bots": [
                {"id": "atlas", "name": "Atlas", "prefix": "atlas:", "authMode": "bearer",
                 "webhookUrl": "https://example.com/d", "enabled": false, "isDefault": true, "secret": "whk_d"},
                {"id": "juno", "webhookUrl": "https://example.com/l", "authMode": "hmac-sha256", "prefix": ""}
              ],
              "filters": {"allowedSenders": ["+15551234567", " Mum ", ""], "dropOtp": true, "dedupWindowSeconds": 45}
            }"""
        )

        val atlas = config.bots[0]
        assertEquals("atlas", atlas.id)
        assertEquals("Atlas", atlas.name)
        assertEquals(ConfigPrefix("atlas:"), atlas.prefix)
        assertEquals("https://example.com/d", atlas.url)
        assertEquals(WebhookAuthMode.BEARER, atlas.authMode)
        assertEquals(false, atlas.enabled)
        assertEquals(true, atlas.isDefault)
        assertEquals("whk_d", atlas.secret?.toByteArray()?.let(::String))

        val juno = config.bots[1]
        assertEquals(WebhookAuthMode.GROKBOT_HMAC, juno.authMode)
        assertEquals("an empty prefix means none", ConfigPrefix(null), juno.prefix)
        assertNull(juno.name)
        assertNull(juno.enabled)
        assertNull(juno.isDefault)
        assertNull(juno.secret)

        assertEquals(ConfigFilters(listOf("+15551234567", "Mum"), true, 45), config.filters)
    }

    @Test
    fun `accepts and refuses the same configs as the python tool`() {
        SharedFiles.cases("valid").forEach { (name, config) ->
            try {
                read(config)
            } catch (e: GbConfigException) {
                throw AssertionError("$name: ${e.message}")
            }
        }
        SharedFiles.cases("invalid").forEach { (name, config) ->
            assertThrows(name, GbConfigException::class.java) { read(config) }
        }
    }

    @Test
    fun `errors name the field but never quote a secret`() {
        val broken = """{"version": 1, "bots": [{"id": "a", "webhookUrl": "https://example.com", "secret": "whk_leak me"}]}"""
        assertEquals("bots[0].secret can only have printable ASCII characters without spaces", error(broken))

        listOf(
            """{"version": 1, "bots": [{"secret": "whk_leak"} """,
            """{"version": 1, "secret": whk_leak}""",
            "whk_leak",
        ).forEach { assertEquals("This is not a Grok Bot config", error(it)) }
    }

    @Test
    fun `refuses what isn't one strict json object`() {
        listOf("", "[]", "null", "{version: 1}", """{"version": 1} {}""", "https://example.com", "\u0000")
            .forEach { assertEquals(it, "This is not a Grok Bot config", error(it)) }

        val invalidUtf8 = byteArrayOf('{'.code.toByte(), 0xC3.toByte(), 0x28)
        assertThrows(GbConfigException::class.java) { GbConfigReader.read(invalidUtf8) }
        assertThrows(GbConfigException::class.java) { GbConfigReader.read(ByteArray(GbConfigReader.MAX_BYTES + 1)) }
    }

    @Test
    fun `a byte order mark is ignored`() {
        assertEquals(1, read("\uFEFF" + SharedFiles.cases("valid").first().second).bots.size)
    }

    @Test
    fun `secrets don't show up in logs`() {
        val config = read(
            """{"version": 1, "bots": [{"id": "a", "webhookUrl": "https://example.com", "secret": "whk_leak"}]}"""
        )
        assertFalse(config.toString().contains("whk_leak"))

        config.wipe()
        assertTrue(config.bots[0].secret!!.toByteArray().all { it == 0.toByte() })
    }
}
