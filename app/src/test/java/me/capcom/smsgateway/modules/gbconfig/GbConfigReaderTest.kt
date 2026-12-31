package me.capcom.smsgateway.modules.gbconfig

import me.capcom.smsgateway.modules.filter.UnmatchedPolicy
import me.capcom.smsgateway.modules.filter.db.WebhookFilterRule
import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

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
              "filters": {"allowedSenders": ["+15555550167", " Mum ", ""], "dropOtp": true, "dedupWindowSeconds": 45}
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

        assertEquals(ConfigFilters(listOf("+15555550167", "Mum"), true, 45), config.filters)
        assertNull(config.routes)
    }

    @Test
    fun `both names of one state are kept and noted`() {
        val config = read(
            """{"version":1,"bots":[{"id":"atlas","name":"Atlas","webhookUrl":"https://example.com/hooks/atlas",
              "events":["sms:sent","message:sent","message:delivered"]}]}"""
        )
        assertEquals(listOf("sms:sent", "message:sent", "message:delivered"), config.bots.single().events)
        assertEquals(
            listOf(
                "Atlas gets two notifications when a message is sent, " +
                    "from Message sent and SMS sent (older name). " +
                    "Keep one of those. The person who received the text is not notified twice.",
                "Atlas uses Message sent · Message delivered. " +
                    "This file imports fine on this phone. " +
                    "That only matters if you take the file back to a phone with version 1.7, " +
                    "which will refuse those names.",
            ),
            config.warnings,
        )
    }

    @Test
    fun `an unknown event is named with the events a bot can get`() {
        val message = error(
            """{"version":1,"bots":[{"id":"atlas","name":"Atlas","webhookUrl":"https://example.com/hooks/atlas",
              "events":["sms:received","sms:batch:received"]}]}"""
        )
        assertTrue(message, message.contains("Atlas has sms:batch:received"))
        assertTrue(message, message.contains("Message sent"))
        assertTrue(message, message.contains("Older: SMS sent"))
        assertTrue(message.indexOf("Message sent") < message.indexOf("Older:"))
        assertFalse(message.contains("bots[0]"))
    }

    @Test
    fun `a file without routes is the same config as before`() {
        val without = read("""{"version":1,"bots":[{"id":"atlas","prefix":"atlas:","webhookUrl":"https://example.com"}]}""")
        val withNull = read("""{"version":1,"bots":[{"id":"atlas","prefix":"atlas:","webhookUrl":"https://example.com"}],"routes":null}""")
        assertNull(without.routes)
        assertNull(withNull.routes)
        assertEquals(without.bots, withNull.bots)
    }

    @Test
    fun `routes are optional and checked`() {
        val config = read(
            """{"version":1,"bots":[
                {"id":"atlas","prefix":"atlas:","webhookUrl":"https://example.com"},
                {"id":"juno","prefix":"juno:","webhookUrl":"https://example.com/j"}
              ],
              "routes":[
                {"type":"contact","phone":"+1 555-555-0100","label":"Ada","bot":"atlas","enabled":false},
                {"type":"group","title":" Family ","conversationKey":"conv-family","bot":"juno"}
              ]}"""
        )
        assertEquals(RoutingRule.KIND_CONTACT, config.routes!![0].kind)
        assertEquals("+1 555-555-0100", config.routes[0].phone)
        assertEquals(false, config.routes[0].enabled)
        assertEquals("juno", config.routes[1].botId)
        assertEquals("Family", config.routes[1].title)

        assertEquals(
            "routes[0].phone must contain a digit",
            error("""{"version":1,"bots":[{"id":"atlas","webhookUrl":"https://example.com"}],"routes":[{"type":"contact","phone":"Ada","bot":"atlas"}]}""")
        )
        assertEquals(
            "routes[0].bot is not a bot in this config",
            error("""{"version":1,"bots":[{"id":"atlas","webhookUrl":"https://example.com"}],"routes":[{"type":"group","title":"Family","bot":"missing"}]}""")
        )
    }

    @Test
    fun `a file without filters is the same config as before`() {
        val without = read("""{"version":1,"bots":[{"id":"atlas","prefix":"atlas:","webhookUrl":"https://example.com"}]}""")
        val withNull = read("""{"version":1,"bots":[{"id":"atlas","prefix":"atlas:","webhookUrl":"https://example.com"}],"filters":null}""")
        assertNull(without.filters)
        assertNull(withNull.filters)
        assertEquals(without.bots, withNull.bots)
    }

    @Test
    fun `webhook filter rules are optional and checked`() {
        val config = read(
            """{"version":1,"bots":[{"id":"atlas","prefix":"atlas:","webhookUrl":"https://example.com"}],
              "filters":{"unmatchedPolicy":"drop_unmatched","ignoreSelfEcho":true,"rules":[
                {"action":"block","match":"sender","value":" +1 555-555-0100 ","label":"Example","enabled":false},
                {"action":"allow","match":"keyword","value":"Promo"}
              ]}}"""
        )
        val filters = config.filters!!
        assertEquals(UnmatchedPolicy.DROP_UNMATCHED, filters.unmatchedPolicy)
        assertEquals(true, filters.ignoreSelfEcho)
        assertEquals(WebhookFilterRule.ACTION_BLOCK, filters.rules!![0].action)
        assertEquals("+1 555-555-0100", filters.rules[0].value)
        assertEquals(false, filters.rules[0].enabled)
        assertNull(filters.rules[1].enabled)

        val kept = read("""{"version":1,"filters":{"dropOtp":true}}""")
        assertNull(kept.filters!!.rules)
        assertNull(kept.filters.unmatchedPolicy)
        assertNull(kept.filters.ignoreSelfEcho)

        assertEquals(
            "filters.rules[1] repeats an earlier rule",
            error("""{"version":1,"filters":{"rules":[{"action":"block","match":"keyword","value":"Sale"},{"action":"block","match":"keyword","value":" sale "}]}}""")
        )
        assertEquals(
            "filters.unmatchedPolicy must be route_to_default_bot or drop_unmatched",
            error("""{"version":1,"filters":{"unmatchedPolicy":"drop"}}""")
        )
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
    fun `a picture that is damaged, too large or something else is refused`() {
        fun picture(type: String, start: String, size: Int = 100) = "data:image/$type;base64," +
                Base64.getEncoder().encodeToString(start.toByteArray(Charsets.ISO_8859_1).copyOf(size))
        fun config(avatar: String) =
            """{"version": 1, "bots": [{"id": "a", "webhookUrl": "https://example.com", "avatar": $avatar}]}"""

        val webp = "RIFF\u0000\u0000\u0000\u0000WEBP"
        listOf(
            picture("webp", webp), picture("webp", webp, 64 * 1024),
            picture("jpeg", "\u00FF\u00D8\u00FF"), picture("png", "\u0089PNG\r\n\u001A\n"),
        ).forEach { assertNotNull(read(config("\"$it\"")).bots.single().avatar!!.image) }
        assertNull(read(config("\"\"")).bots.single().avatar!!.image)
        assertNull(read(config("null")).bots.single().avatar)

        val path = "bots[0].avatar"
        assertEquals("$path must be a text", error(config("[1]")))
        mapOf(
            "https://example.com/a.webp" to "must be a data URI with a WebP, JPEG or PNG image in base64",
            picture("gif", "GIF89a") to "must be a data URI with a WebP, JPEG or PNG image in base64",
            picture("webp", webp) + "%%%%" to "is not valid base64",
            picture("webp", webp).trimEnd('=') to "is not valid base64",
            picture("png", webp) to "is not a png image",
            "data:image/webp;base64," to "is not a webp image",
            picture("webp", webp, 64 * 1024 + 1) to "is larger than 64 KB",
            picture("webp", webp, 1024 * 1024) to "is larger than 64 KB",
        ).forEach { (avatar, problem) -> assertEquals("$path $problem", error(config("\"$avatar\""))) }
    }

    @Test
    fun `a spoken introduction is kept, and a bad one is left out`() {
        fun clip(type: String, start: ByteArray, size: Int = 32) =
            "data:audio/$type;base64," + Base64.getEncoder().encodeToString(start.copyOf(size))
        fun config(voice: String) =
            """{"version": 1, "bots": [{"id": "a", "webhookUrl": "https://example.com", "voiceIntro": $voice}]}"""

        val ogg = "OggS".toByteArray(Charsets.ISO_8859_1)
        val id3 = "ID3".toByteArray(Charsets.ISO_8859_1)
        val frame = byteArrayOf(0xFF.toByte(), 0xFB.toByte())
        listOf(
            clip("ogg", ogg) to "audio/ogg",
            clip("ogg", ogg, 64 * 1024) to "audio/ogg",
            clip("mpeg", id3) to "audio/mpeg",
            clip("mpeg", frame) to "audio/mpeg",
        ).forEach { (uri, mime) ->
            val intro = read(config("\"$uri\"")).bots.single().voiceIntro
            assertEquals(mime, intro!!.mimeType)
            assertNotNull(intro.audio)
        }
        assertNull(read(config("\"\"")).bots.single().voiceIntro!!.audio)
        assertNull(read(config("null")).bots.single().voiceIntro)
        assertEquals("bots[0].voiceIntro must be a text", error(config("[1]")))

        val bot = read(config("\"https://example.com/atlas.ogg\"")).bots.single()
        assertEquals("a", bot.id)
        assertNull("a web address is left out", bot.voiceIntro)
        assertNull(read(config("\"${clip("ogg", "RIFF".toByteArray())}\"")).bots.single().voiceIntro)
        assertNull(read(config("\"${clip("ogg", ogg, 64 * 1024 + 1)}\"")).bots.single().voiceIntro)
        assertNull(read(config("\"${clip("mpeg", ogg)}\"")).bots.single().voiceIntro)
        assertNull(read(config("\"${clip("ogg", ogg) + "%%%%"}\"")).bots.single().voiceIntro)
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

    @Test
    fun `reply relay is optional and its key is not in the error text`() {
        val without = read("""{"version":1,"bots":[{"id":"atlas","prefix":"atlas:","webhookUrl":"https://example.com"}]}""")
        assertNull(without.replyRelay)

        val relay = read(
            """{"version":1,"bots":[{"id":"atlas","prefix":"atlas:","webhookUrl":"https://example.com"}],
              "replyRelay":{"url":"https://example.com/reply-relay/","secret":"relay-secret"}}"""
        ).replyRelay!!
        assertEquals("https://example.com/reply-relay", relay.url)
        assertEquals("relay-secret", String(relay.secret!!.toByteArray()))

        val message = error(
            """{"version":1,"bots":[{"id":"atlas","prefix":"atlas:","webhookUrl":"https://example.com"}],
              "replyRelay":{"url":"http://example.com/nope","secret":"relay-secret"}}"""
        )
        assertEquals("replyRelay.url must start with https://", message)
        assertFalse(message.contains("relay-secret"))
        assertEquals(
            "replyRelay has an unknown field",
            error("""{"version":1,"filters":{},"replyRelay":{"url":"https://example.com","extra":true}}""")
        )
    }
}
