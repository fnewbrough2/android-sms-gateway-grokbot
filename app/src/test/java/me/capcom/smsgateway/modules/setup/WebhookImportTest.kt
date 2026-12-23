package me.capcom.smsgateway.modules.setup

import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.webhooks.delivery.DeliveryResult
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebhookImportTest {
    private val expected = ImportedWebhook("https://example.com/hooks/r_1?x=1", "whk_0123456789abcdef")

    @Test
    fun `url and key are found in what people copy`() {
        listOf(
            """{"url":"https://example.com/hooks/r_1?x=1","secret":"whk_0123456789abcdef"}""",
            """{"webhook_url":"https://example.com/hooks/r_1?x=1","authorization":"Bearer whk_0123456789abcdef"}""",
            """curl -X POST "https://example.com/hooks/r_1?x=1" -H "Authorization: Bearer whk_0123456789abcdef" -d '{}'""",
            "https://example.com/hooks/r_1?x=1\nwhk_0123456789abcdef",
            "Webhook URL: https://example.com/hooks/r_1?x=1\nKey: whk_0123456789abcdef",
        ).forEach { assertEquals(it, expected, WebhookImport.parse(it)) }
    }

    @Test
    fun `one of both is fine too`() {
        assertEquals(
            ImportedWebhook("https://example.com/hook", null),
            WebhookImport.parse(" https://example.com/hook ")
        )
        assertEquals(
            ImportedWebhook(null, "whk_0123456789abcdef"),
            WebhookImport.parse("Bearer whk_0123456789abcdef")
        )
        assertEquals(ImportedWebhook(null, null), WebhookImport.parse("see you at six tonight"))
        assertEquals(ImportedWebhook(null, null), WebhookImport.parse(""))
    }

    @Test
    fun `a rejected signature points to the bearer mode`() {
        val rejected = DeliveryResult(401, 10, "HTTP 401")
        assertEquals(
            R.string.ping_advice_try_bearer,
            PingReport.advice(rejected, WebhookAuthMode.GROKBOT_HMAC)
        )
        assertEquals(
            R.string.ping_advice_wrong_key,
            PingReport.advice(rejected, WebhookAuthMode.BEARER)
        )
        assertEquals(
            R.string.ping_advice_success,
            PingReport.advice(DeliveryResult(200, 10, null), WebhookAuthMode.BEARER)
        )
        assertNull(PingReport.advice(DeliveryResult(500, 1, "HTTP 500"), WebhookAuthMode.BEARER))
    }
}
