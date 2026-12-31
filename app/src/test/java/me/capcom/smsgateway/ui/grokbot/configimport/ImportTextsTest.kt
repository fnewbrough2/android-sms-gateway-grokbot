package me.capcom.smsgateway.ui.grokbot.configimport

import android.graphics.Color
import me.capcom.smsgateway.modules.avatars.BotAvatars
import me.capcom.smsgateway.modules.gbconfig.ConfigImporter
import me.capcom.smsgateway.modules.gbconfig.ConfigPayload
import me.capcom.smsgateway.modules.gbconfig.GbConfigReader
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.testing.Pictures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
class ImportTextsTest {
    @get:Rule
    val gateway = GatewayRule()

    private val texts by lazy { ImportTexts(gateway.context) }

    private fun plan(json: String) = gateway.get<ConfigImporter>()
        .plan((GbConfigReader.read(json.toByteArray()) as ConfigPayload.Plain).config)

    @Test
    fun `the title counts new and updated bots`() {
        gateway.addTarget("/atlas") { copy(name = "Atlas", prefixes = listOf("atlas:")) }
        gateway.addTarget("/juno") { copy(name = "Juno", prefixes = listOf("juno:")) }

        val plan = plan(
            """{"version": 1, "bots": [
                {"id": "atlas", "name": "Atlas", "prefix": "atlas:", "webhookUrl": "${gateway.url("/atlas")}"},
                {"id": "juno", "name": "Juno", "prefix": "juno:", "webhookUrl": "https://example.com/new"},
                {"id": "hermes", "name": "Hermes", "prefix": "hermes:", "webhookUrl": "https://example.com/h"}]}"""
        )

        assertEquals("Importing 3 bots: Atlas, Juno, Hermes (1 new, 2 updated)", texts.title(plan))
        assertEquals(
            listOf("Keeps the stored key", "Keeps the stored key", "Needs secret"),
            plan.bots.map(texts::key)
        )
        assertNull(texts.warning(plan.bots[0]))
        assertEquals(
            "New address, and the stored key will be used for it. Until now: ${gateway.url("/juno")}",
            texts.warning(plan.bots[1])
        )
        assertEquals(
            "hermes: · Signature · Will get: SMS and RCS received, MMS received, with attachments",
            texts.details(plan.bots[2])
        )
    }

    @Test
    fun `a changed picture is mentioned`() {
        val juno = gateway.addTarget("/juno") { copy(name = "Juno", configId = "juno") }
        gateway.get<BotAvatars>().set(juno.id, Pictures.avatar(Color.RED))
        val picture = "data:image/webp;base64," + Base64.getEncoder().encodeToString(Pictures.avatar(Color.BLUE))
        val plan = plan(
            """{"version": 1, "bots": [
                {"id": "atlas", "webhookUrl": "https://example.com/a", "avatar": "$picture"},
                {"id": "juno", "webhookUrl": "https://example.com/j", "avatar": ""},
                {"id": "hermes", "webhookUrl": "https://example.com/h", "avatar": ""}]}"""
        )
        assertEquals(
            listOf(
                "No prefix · Signature · Will get: SMS and RCS received, MMS received, with attachments · New picture",
                "No prefix · Signature · Will get: SMS and RCS received, MMS received, with attachments · Removes the picture",
                "No prefix · Signature · Will get: SMS and RCS received, MMS received, with attachments",
            ),
            plan.bots.map(texts::details)
        )
    }

    @Test
    fun `the summary only lists what the file changes`() {
        assertEquals(
            "No default bot. Messages without a prefix go nowhere.",
            texts.summary(plan("""{"version": 1, "bots": [{"id": "a", "prefix": "a:", "webhookUrl": "https://example.com"}]}"""))
        )

        val filters = plan(
            """{"version": 1, "bots": [], "filters": {"allowedSenders": ["+15555550181"], "dropOtp": true, "dedupWindowSeconds": 45}}"""
        )
        assertEquals("Importing message filters", texts.title(filters))
        assertEquals(
            """
            No default bot. Messages without a prefix go nowhere.
            Only messages from these senders are forwarded: +15555550181
            One-time codes are dropped.
            """.trimIndent(),
            texts.summary(filters).lines().take(3).joinToString("\n")
        )
    }
}
