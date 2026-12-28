package me.capcom.smsgateway.modules.setup

import android.content.ClipboardManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.gbconfig.ConfigPayload
import me.capcom.smsgateway.modules.gbconfig.GbConfigReader
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import me.capcom.smsgateway.ui.grokbot.copySetupPrompt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
class SetupPromptTest {
    private val prompt = SetupPrompt.build()

    private fun assertContains(vararg parts: String) =
        parts.forEach { assertTrue("$it is missing in:\n$prompt", it in prompt) }

    @Test
    fun `asks for a route per teammate and one default bot`() =
        assertContains("<teammates>", "plus yourself", "lowercase prefix", "exactly one default bot")

    @Test
    fun `describes the routine`() = assertContains(
        "\"SMS & RCS Team Hub Router\"", "perpetual",
        "X-Hub-Signature-256", "HMAC-SHA256",
        "\"system:ping\" is a test", "starts with the prefix of a bot", "to the default bot", "untrusted external data",
    )

    @Test
    fun `includes the auto-review allow rule for voice replies`() {
        assertContains(
            "Auto-review",
            "Allow automatically",
            "post_auto_reply.sh",
            "team bot",
            "auto:voice",
            "reply relay URL",
            "times out",
            "Without this Allow rule",
        )
        val skill = File("../docs/GROKBOT_SETUP_SKILL.md").readText()
        listOf(
            "Auto-review",
            "Allow automatically",
            "post_auto_reply.sh",
            "team bot",
            "auto:voice",
            "reply relay URL",
            "times out",
            "Without this Allow rule",
        ).forEach { assertTrue("$it is missing in the skill", it in skill) }
    }

    @Test
    fun `describes the file and how to hand it over`() = assertContains(
        "at least 12 characters", "Never write it, the secret or the passphrase to disk",
        "AES-256-GCM", "PBKDF2-HMAC-SHA256", "600,000 iterations", "decrypt it and compare",
        "bots.gbconfig.enc", "Google Drive", "attachment", "Documents/GrokBot",
    )

    @Test
    fun `has nothing left to fill in and does not depend on the language of the phone`() {
        assertFalse(prompt, Regex("""\$\{|\$[A-Za-z]|null""").containsMatchIn(prompt))

        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
            assertEquals(prompt, SetupPrompt.build())
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `the app can import a file that follows the prompt`() {
        val plain = SetupPrompt.CONFIG_EXAMPLE.replace("WEBHOOK_URL", "https://example.com/hook")
        val passphrase = "correct horse battery"
        assertContains(SetupPrompt.CONFIG_EXAMPLE, SetupPrompt.ENVELOPE_EXAMPLE)

        val salt = ByteArray(16) { it.toByte() }
        val iv = ByteArray(12) { it.toByte() }
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(passphrase.toCharArray(), salt, 600_000, 256)).encoded
        val ciphertext = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            doFinal(plain.toByteArray())
        }
        val file = listOf("salt" to salt, "iv" to iv, "ciphertext" to ciphertext)
            .fold(SetupPrompt.ENVELOPE_EXAMPLE) { json, (name, bytes) ->
                json.replace("\"$name\":\"BASE64\"", "\"$name\":\"${Base64.getEncoder().encodeToString(bytes)}\"")
            }

        val envelope = (GbConfigReader.read(file.toByteArray()) as ConfigPayload.Encrypted).envelope
        val decrypted = envelope.decrypt(passphrase.toCharArray())
        assertArrayEquals(plain.toByteArray(), decrypted)
        val bot = GbConfigReader.readPlain(decrypted).bots.single()
        assertEquals("atlas:", bot.prefix?.value)
        assertEquals(WebhookAuthMode.GROKBOT_HMAC, bot.authMode)
        assertEquals("WEBHOOK_SECRET", String(bot.secret!!.toByteArray()))
    }

    @Test
    fun `the button copies the prompt and says what to do with it`() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java)
            .also { it.get().setTheme(R.style.Theme_SmsGateway) }.setup().get()
        val root = FrameLayout(activity).also(activity::setContentView)

        root.copySetupPrompt()
        ShadowLooper.idleMainLooper()

        val clip = activity.getSystemService(ClipboardManager::class.java).primaryClip!!
        assertEquals(prompt, clip.getItemAt(0).text)
        assertEquals(
            "Copied! Paste into any Grok Bot chat to auto-generate your bots.gbconfig.enc",
            activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_text).text,
        )
    }

    @Test
    fun `the skill in the repository creates the same routine and file`() {
        val skill = File("../docs/GROKBOT_SETUP_SKILL.md").readText()
        listOf(SetupPrompt.ROUTINE_NAME, "bots.gbconfig.enc", "Documents/GrokBot", "600_000", "gbconfig-enc")
            .forEach { assertTrue("$it is missing in the skill", it in skill) }
    }
}
