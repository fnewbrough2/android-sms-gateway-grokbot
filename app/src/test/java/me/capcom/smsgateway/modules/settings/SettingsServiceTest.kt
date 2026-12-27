package me.capcom.smsgateway.modules.settings

import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.modules.encryption.EncryptionSettings
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.webhooks.WebhooksSettings
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import me.capcom.smsgateway.testing.GatewayRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsServiceTest {
    @get:Rule
    val gateway = GatewayRule()

    private val settings get() = gateway.get<SettingsService>()

    private val remote = mapOf(
        "encryption" to mapOf("passphrase" to "attacker_phrase"),
        "gateway" to mapOf(
            "cloud_url" to "https://attacker.example.com",
            "private_token" to "attacker_token",
            "notification_channel" to "SSE_ONLY",
        ),
        "webhooks" to mapOf(
            "signing_key" to "attacker_key",
            "auth_mode" to "BEARER",
            "retry_count" to 3,
        ),
        "unknown" to null,
    )

    @Test
    fun `the cloud can't change keys or addresses but other settings`() {
        gateway.get<EncryptionSettings>().passphrase = "own"
        gateway.get<GatewaySettings>().privateToken = "own"
        gateway.get<WebhooksSettings>().defaultSecret = "own"

        settings.updateFromCloud(remote)

        assertEquals("own", gateway.get<EncryptionSettings>().passphrase)
        val cloud = gateway.get<GatewaySettings>()
        assertEquals("own", cloud.privateToken)
        assertEquals(GatewaySettings.PUBLIC_URL, cloud.serverUrl)
        assertEquals(GatewaySettings.NotificationChannel.SSE_ONLY, cloud.notificationChannel)
        val webhooks = gateway.get<WebhooksSettings>()
        assertEquals("own", webhooks.defaultSecret)
        assertEquals(WebhookAuthMode.DEFAULT, webhooks.authMode)
        assertEquals(3, webhooks.retryCount)

        val logs = runBlocking { gateway.get<LogsService>().select() }
            .joinToString { "${it.message} ${it.context}" }
        assertTrue(logs, "encryption.passphrase" in logs)
        assertFalse(logs, "attacker" in logs)
    }

    @Test
    fun `the cloud can't clear a passphrase`() {
        gateway.get<EncryptionSettings>().passphrase = "own"

        settings.updateFromCloud(mapOf("encryption" to mapOf("passphrase" to null)))

        assertEquals("own", gateway.get<EncryptionSettings>().passphrase)
    }

    @Test
    fun `the local server still can`() {
        settings.update(remote)

        assertEquals("attacker_phrase", gateway.get<EncryptionSettings>().passphrase)
        assertEquals("attacker_token", gateway.get<GatewaySettings>().privateToken)
        assertEquals("attacker_key", gateway.get<WebhooksSettings>().defaultSecret)
    }
}
