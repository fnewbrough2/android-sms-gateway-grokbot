package me.capcom.smsgateway.ui.grokbot.configimport

import android.net.Uri
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import me.capcom.smsgateway.modules.gbconfig.ConfigSecret
import me.capcom.smsgateway.modules.gbconfig.GbConfigReader
import me.capcom.smsgateway.modules.gbconfig.SharedFiles
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigSource
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigSyncSettings
import me.capcom.smsgateway.modules.gbconfig.sync.SyncedConfig
import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.ui.grokbot.configimport.ConfigImportViewModel.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
class ConfigImportViewModelTest {
    @get:Rule
    val gateway = GatewayRule()

    private val targets by lazy { gateway.get<WebhookTargetsService>() }
    private val uri = Uri.parse("content://com.example.files/7")

    private fun viewModel(io: CoroutineDispatcher = Dispatchers.Unconfined) =
        ConfigImportViewModel(gateway.context, gateway.get(), gateway.get(), io).apply { state.observeForever {} }

    private fun file(content: InputStream) =
        shadowOf(gateway.context.contentResolver).registerInputStream(uri, content)

    private fun file(content: String) = file(ByteArrayInputStream(content.toByteArray()))

    private val ConfigImportViewModel.preview get() = state.value as State.Preview

    private fun ConfigSecret.isWiped() = toByteArray().all { it == 0.toByte() }

    @Test
    fun `a file is previewed and imported after the confirmation`() {
        file("""{"version": 1, "bots": [{"id": "atlas", "prefix": "atlas:", "webhookUrl": "https://example.com"}]}""")
        val import = viewModel()

        import.load(uri)
        assertFalse(import.preview.hasReadableSecrets)
        assertEquals(0, targets.getAll().size)

        import.apply()
        assertEquals(State.Done(bots = 1, missingSecrets = 1), import.state.value)
        assertEquals("atlas", targets.getAll().single().id)
    }

    @Test
    fun `only a finished import is remembered, with the hash of the file`() {
        val history = gateway.get<ConfigSyncSettings>()
        val vector = SharedFiles.vectors[0]
        val config = SyncedConfig(ConfigSource.Folder, vector.envelope.toByteArray())
        val import = viewModel()

        import.load(config)
        import.unlock(vector.passphrase)
        import.preview
        import.reset()
        assertFalse(history.isImported(config))

        import.load(config)
        import.unlock(vector.passphrase)
        import.apply()
        assertTrue(import.state.value is State.Done)
        assertTrue(history.isImported(config))

        // The same content as a QR code.
        val plain = """{"version": 1, "bots": [{"id": "a", "webhookUrl": "https://example.com"}]}"""
        import.load(plain)
        import.apply()
        assertTrue(history.isImported(SyncedConfig(ConfigSource.Url, plain.toByteArray())))
    }

    @Test
    fun `an encrypted QR payload asks again after a wrong passphrase`() {
        SharedFiles.vectors.forEach { vector ->
            val import = viewModel()
            import.load(vector.envelope)
            assertEquals(vector.name, State.Locked(isWrong = false), import.state.value)

            val wrong = "wrong".toCharArray()
            import.unlock(wrong)
            assertEquals(State.Locked(isWrong = true), import.state.value)
            assertTrue(wrong.all { it == '\u0000' })

            val right = vector.passphrase
            import.unlock(right)
            assertTrue(right.all { it == '\u0000' })
            assertFalse(import.preview.hasReadableSecrets)
            val expected = import.preview.plan.bots
                .mapNotNull { bot -> bot.secret?.let { bot.result.id to String(it.toByteArray()) } }
            assertTrue(expected.isNotEmpty())

            import.apply()
            expected.forEach { (id, secret) ->
                assertEquals(secret, gateway.get<SecretStore>().get(SecretStore.target(id)))
            }
        }
    }

    @Test
    fun `a plain QR payload with keys comes with a warning and cancelling wipes them`() {
        val import = viewModel()
        import.load("""{"version": 1, "bots": [{"id": "a", "webhookUrl": "https://example.com", "secret": "whk_a"}]}""")
        val secret = import.preview.plan.bots.single().secret!!
        assertTrue(import.preview.hasReadableSecrets)
        assertFalse(secret.isWiped())

        import.reset()

        assertTrue(secret.isWiped())
        assertEquals(State.Idle, import.state.value)
        assertEquals(0, targets.getAll().size)
        import.apply()
        assertEquals(0, targets.getAll().size)
    }

    @Test
    fun `closing the sheet while the file is decrypted wipes the passphrase`() {
        val waiting = object : CoroutineDispatcher() {
            val blocks = mutableListOf<Runnable>()
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                blocks += block
            }
        }
        val import = viewModel(waiting)
        import.load(SharedFiles.vectors[0].envelope)
        waiting.blocks.removeAt(0).run()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val passphrase = SharedFiles.vectors[0].passphrase
        import.unlock(passphrase)
        assertEquals(State.Working, import.state.value)

        import.reset()
        waiting.blocks.forEach { it.run() }
        shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(passphrase.all { it == '\u0000' })
        assertEquals(State.Idle, import.state.value)
    }

    @Test
    fun `files that can't be used are explained`() {
        val import = viewModel()

        file(object : InputStream() {
            override fun read(): Int = throw IOException("secret detail")
        })
        import.load(uri)
        assertFalse((import.state.value as State.Failed).message.contains("secret detail"))

        file(" ".repeat(GbConfigReader.MAX_BYTES + 1))
        import.load(uri)
        assertTrue(import.state.value is State.Failed)

        import.load("""{"version": 2, "bots": []}""")
        assertTrue(import.state.value is State.Failed)
    }
}
