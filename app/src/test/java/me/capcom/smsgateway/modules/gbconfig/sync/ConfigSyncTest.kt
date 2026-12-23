package me.capcom.smsgateway.modules.gbconfig.sync

import android.content.Context
import me.capcom.smsgateway.modules.gbconfig.GbConfigException
import me.capcom.smsgateway.testing.ConfigFolderProvider
import me.capcom.smsgateway.testing.GatewayRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ConfigSyncTest {
    @get:Rule
    val gateway = GatewayRule()

    private lateinit var files: ConfigFolderProvider
    private val settings by lazy { gateway.get<ConfigSyncSettings>() }

    /** Always a new object, like after a restart of the app. */
    private fun check() = gateway.get<ConfigSync>().checkFolder()

    private fun new() = check() as SyncStatus.New

    private fun import(source: ConfigSource = ConfigSource.Folder, config: SyncedConfig = new().config) =
        settings.setImported(source, config.sha256)

    @Before
    fun setUp() {
        files = ConfigFolderProvider.install()
        gateway.get<ConfigFolder>().select(ConfigFolderProvider.TREE)
    }

    @Test
    fun `an imported file isn't reported again, only a changed one`() {
        assertEquals(SyncStatus.NoFile, check())

        files.put(ConfigFileNames.PLAIN, "one")
        assertFalse(new().isDismissed)
        import()
        assertEquals(SyncStatus.Imported, check())

        // Saved again without a change.
        files.put(ConfigFileNames.PLAIN, "one", modifiedAt = 9_000)
        assertEquals(SyncStatus.Imported, check())

        // Same size and time, other content.
        files.put(ConfigFileNames.PLAIN, "two", modifiedAt = 9_000)
        assertEquals("two", String(new().config.copyContent()))
        import()
        assertEquals(SyncStatus.Imported, check())
    }

    @Test
    fun `going back to an older config is a change`() {
        for (content in listOf("one", "two")) {
            files.put(ConfigFileNames.PLAIN, content)
            import()
        }
        files.put(ConfigFileNames.PLAIN, "one")
        assertFalse(new().isDismissed)
    }

    @Test
    fun `a config that came another way isn't reported`() {
        files.put(ConfigFileNames.ENCRYPTED, "one")
        import(ConfigSource.Other)
        assertEquals(SyncStatus.Imported, check())

        // The file that was imported last from the folder keeps counting.
        files.put(ConfigFileNames.ENCRYPTED, "two")
        import()
        import(ConfigSource.Url, SyncedConfig(ConfigSource.Url, "three".toByteArray()))
        assertEquals(SyncStatus.Imported, check())
    }

    @Test
    fun `a dismissed config stays dismissed until it changes or the folder is chosen again`() {
        files.put(ConfigFileNames.ENCRYPTED, "one")
        settings.dismissed = new().config.sha256
        assertTrue(new().isDismissed)

        files.put(ConfigFileNames.ENCRYPTED, "two")
        assertFalse(new().isDismissed)

        settings.dismissed = new().config.sha256
        gateway.get<ConfigFolder>().select(ConfigFolderProvider.TREE)
        assertFalse(new().isDismissed)
    }

    @Test
    fun `a folder that can't be read is a failure and no crash`() {
        files.isGone = true
        assertNull((check() as SyncStatus.Failed).message)

        gateway.get<ConfigFolder>().forget()
        assertNull(check())
    }

    @Test
    fun `nothing is fetched without an address`() {
        assertNull(gateway.get<ConfigSync>().checkUrl())
    }

    @Test
    fun `the address is stored encrypted`() {
        val url = "https://example.com/bots.gbconfig.enc?token=s3cret"
        settings.url = url
        assertEquals(url, gateway.get<ConfigSyncSettings>().url)

        val stored = gateway.context.dataDir.walk().filter { it.isFile }
            .filter { file -> file.readText().contains("s3cret") }
        val preferences = listOf("secrets", "${gateway.context.packageName}_preferences")
            .flatMap { gateway.context.getSharedPreferences(it, Context.MODE_PRIVATE).all.values }
        assertTrue(preferences.isNotEmpty())
        assertFalse(preferences.any { it.toString().contains("s3cret") })
        assertEquals(emptyList<Any>(), stored.toList())

        settings.url = null
        assertNull(settings.url)
    }

    @Test
    fun `a rejected address is explained without showing it`() {
        settings.url = "http://example.com/s3cret"
        val message = (gateway.get<ConfigSync>().checkUrl() as SyncStatus.Failed).message
        assertEquals("The address must start with https://", message)
        assertEquals(message, runCatching { ConfigDownloader.requireValid("http://a") }
            .exceptionOrNull().let { it as GbConfigException }.message)
    }
}
