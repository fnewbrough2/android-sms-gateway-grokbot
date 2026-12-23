package me.capcom.smsgateway.ui.grokbot.configimport

import me.capcom.smsgateway.modules.gbconfig.ConfigImporter
import me.capcom.smsgateway.modules.gbconfig.ConfigPayload
import me.capcom.smsgateway.modules.gbconfig.GbConfigReader
import me.capcom.smsgateway.testing.GatewayRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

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
        assertEquals("hermes: · Signature", texts.details(plan.bots[2]))
    }

    @Test
    fun `the summary only lists what the file changes`() {
        assertEquals(
            "No default bot. Messages without a prefix go nowhere.",
            texts.summary(plan("""{"version": 1, "bots": [{"id": "a", "prefix": "a:", "webhookUrl": "https://example.com"}]}"""))
        )

        val filters = plan(
            """{"version": 1, "bots": [], "filters": {"allowedSenders": ["+15550000001"], "dropOtp": true, "dedupWindowSeconds": 45}}"""
        )
        assertEquals("Importing message filters", texts.title(filters))
        assertEquals(
            """
            No default bot. Messages without a prefix go nowhere.
            Only messages from these senders are forwarded: +15550000001
            One-time codes are dropped.
            """.trimIndent(),
            texts.summary(filters).lines().take(3).joinToString("\n")
        )
    }
}
