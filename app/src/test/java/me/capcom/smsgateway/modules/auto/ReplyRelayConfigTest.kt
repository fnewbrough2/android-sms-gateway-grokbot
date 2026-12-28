package me.capcom.smsgateway.modules.auto

import androidx.preference.PreferenceManager
import me.capcom.smsgateway.modules.gbconfig.ConfigImporter
import me.capcom.smsgateway.modules.gbconfig.ConfigPayload
import me.capcom.smsgateway.modules.gbconfig.GbConfigEnvelope
import me.capcom.smsgateway.modules.gbconfig.GbConfigReader
import me.capcom.smsgateway.modules.gbconfig.GbConfigWriter
import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.testing.GatewayRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReplyRelayConfigTest {
    @get:Rule
    val gateway = GatewayRule()

    private val settings by lazy { gateway.get<AutoVoiceSettings>() }
    private val prefs by lazy { PreferenceManager.getDefaultSharedPreferences(gateway.context) }

    private fun import(json: String) {
        val config = (GbConfigReader.read(json.toByteArray()) as ConfigPayload.Plain).config
        val importer = gateway.get<ConfigImporter>()
        importer.apply(importer.plan(config))
    }

    @Test
    fun `a file without a relay leaves the phone alone`() {
        settings.replyRelayUrl = "https://example.com/already"
        settings.setReplyRelaySecret("kept-secret")
        settings.enabled = false

        import("""{"version":1,"bots":[{"id":"atlas","prefix":"atlas:","webhookUrl":"https://example.com/hooks/atlas"}]}""")

        assertEquals("https://example.com/already", settings.replyRelayUrl)
        assertEquals("kept-secret", settings.replyRelaySecret())
        assertFalse(settings.enabled)
    }

    @Test
    fun `a relay url is a setting and its secret stays in the keystore`() {
        import(
            """{"version":1,"bots":[{"id":"atlas","name":"Atlas","prefix":"atlas:","webhookUrl":"https://example.com/hooks/atlas"}],
              "replyRelay":{"url":"https://example.com/reply-relay/","secret":"relay-secret"}}"""
        )

        assertEquals("https://example.com/reply-relay", settings.replyRelayUrl)
        assertEquals("https://example.com/reply-relay", prefs.getString(AutoVoiceSettings.KEY_URL, null))
        assertEquals("relay-secret", gateway.get<SecretStore>().get(AutoVoiceSettings.SECRET_NAME))
        assertFalse(settings.enabled)
        assertFalse(prefs.all.toString().contains("relay-secret"))
        assertFalse(gateway.context.getSharedPreferences(SecretStore.PREFERENCES_FILE, 0).all.toString().contains("relay-secret"))

        import("""{"version":1,"bots":[{"id":"atlas","prefix":"atlas:","webhookUrl":"https://example.com/hooks/atlas"}]}""")
        assertEquals("https://example.com/reply-relay", settings.replyRelayUrl)
        assertEquals("relay-secret", settings.replyRelaySecret())
    }

    @Test
    fun `a plain export keeps the address and leaves the key out`() {
        gateway.addTarget("/atlas") { copy(name = "Atlas", prefixes = listOf("atlas:")) }
        settings.replyRelayUrl = "https://example.com/reply-relay"
        settings.setReplyRelaySecret("relay-secret")

        val plain = gateway.get<GbConfigWriter>().writePlain()
        val text = String(plain)
        assertTrue(text.contains("https://example.com/reply-relay"))
        assertFalse(text.contains("relay-secret"))

        val encrypted = gateway.get<GbConfigWriter>().writeEncrypted("correct horse battery staple".toCharArray())
        val decrypted = GbConfigEnvelope.from(
            com.google.gson.JsonParser.parseString(String(encrypted)).asJsonObject
        ).decrypt("correct horse battery staple".toCharArray())
        val again = GbConfigReader.readPlain(decrypted).replyRelay!!
        assertEquals("https://example.com/reply-relay", again.url)
        assertEquals("relay-secret", String(again.secret!!.toByteArray()))
        assertFalse(String(encrypted).contains("relay-secret"))
    }
}
