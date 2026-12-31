package me.capcom.smsgateway.modules.webhooks

import me.capcom.smsgateway.domain.EntitySource
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import me.capcom.smsgateway.modules.webhooks.domain.WebHookDTO
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.testing.GatewayRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WebHooksServiceTest {
    @get:Rule
    val gateway = GatewayRule()

    private val webhooks get() = gateway.get<WebHooksService>()

    private fun webhook(
        url: String = URL,
        mode: WebhookAuthMode? = null,
        secret: String? = null,
        id: String = "w1",
    ) = WebHookDTO(id, null, url, WebHookEvent.SmsSent, EntitySource.Cloud, mode, secret)

    private fun register(source: EntitySource = EntitySource.Cloud, mode: WebhookAuthMode? = null) {
        webhooks.replace(source, webhook(mode = mode, secret = "own_key"))
        assertTrue(webhooks.hasOwnSecret("w1"))
    }

    @Test
    fun `the cloud can't register an address that isn't encrypted`() {
        webhooks.sync(
            EntitySource.Cloud,
            listOf(
                webhook("http://example.com/hook", id = "cleartext"),
                webhook("not a url", id = "broken"),
                webhook(id = "good"),
            )
        )

        assertEquals(listOf("good"), webhooks.select(EntitySource.Cloud).map { it.id })
    }

    @Test
    fun `a synced webhook keeps its secret until its address changes`() {
        register()

        webhooks.sync(EntitySource.Cloud, listOf(webhook()))
        assertTrue(webhooks.hasOwnSecret("w1"))

        webhooks.sync(EntitySource.Cloud, listOf(webhook("https://other.example.com/hook")))
        assertFalse(webhooks.hasOwnSecret("w1"))
    }

    @Test
    fun `a replaced webhook doesn't take its secret to another address`() {
        register()
        webhooks.replace(EntitySource.Cloud, webhook("https://other.example.com/hook"))
        assertFalse(webhooks.hasOwnSecret("w1"))
    }

    @Test
    fun `another source can't take over a webhook with its secret`() {
        register(EntitySource.Cloud)
        webhooks.replace(EntitySource.Local, webhook("https://other.example.com/hook"))
        assertFalse(webhooks.hasOwnSecret("w1"))
    }

    @Test
    fun `a signing secret isn't reused as a bearer token`() {
        register(mode = WebhookAuthMode.GROKBOT_HMAC)
        webhooks.replace(EntitySource.Cloud, webhook(mode = WebhookAuthMode.BEARER))
        assertFalse(webhooks.hasOwnSecret("w1"))
    }

    @Test
    fun `auto voice cannot be registered as an api webhook`() {
        val voice = webhook(id = "voice").copy(event = WebHookEvent.AutoVoice)
        try {
            webhooks.replace(EntitySource.Local, voice)
            fail("auto:voice was accepted")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message, e.message!!.contains("auto:voice"))
            assertTrue(e.message, e.message!!.contains("POST /webhooks"))
        }
        assertEquals(emptyList<String>(), webhooks.select(null).map { it.id })

        webhooks.sync(EntitySource.Cloud, listOf(voice, webhook()))
        assertEquals(listOf("w1"), webhooks.select(EntitySource.Cloud).map { it.id })
    }

    @Test
    fun `a secret stays when nothing risky changes or a new one comes along`() {
        register(mode = WebhookAuthMode.BEARER)
        webhooks.replace(EntitySource.Cloud, webhook(mode = WebhookAuthMode.BEARER))
        assertTrue(webhooks.hasOwnSecret("w1"))

        webhooks.replace(
            EntitySource.Cloud,
            webhook("https://other.example.com/hook", WebhookAuthMode.BEARER, "new_key")
        )
        assertTrue(webhooks.hasOwnSecret("w1"))
    }

    companion object {
        private const val URL = "https://example.com/hook"
    }
}
