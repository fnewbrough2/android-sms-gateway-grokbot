package me.capcom.smsgateway.ui.grokbot.configsync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigDownloader
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigFileNames
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigFolder
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigSource
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigSync
import me.capcom.smsgateway.modules.gbconfig.sync.ConfigSyncSettings
import me.capcom.smsgateway.modules.gbconfig.sync.SyncStatus
import me.capcom.smsgateway.modules.gbconfig.sync.SyncedConfig
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.testing.ConfigFolderProvider
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.ui.grokbot.configimport.ConfigImportViewModel
import me.capcom.smsgateway.ui.grokbot.configsync.ConfigSyncViewModel.SyncResult
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ConfigSyncViewModelTest {
    @get:Rule
    val gateway = GatewayRule()

    private lateinit var files: ConfigFolderProvider
    private val settings by lazy { gateway.get<ConfigSyncSettings>() }
    private val targets by lazy { gateway.get<WebhookTargetsService>() }
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val results = mutableListOf<SyncResult>()

    /** What the server answers, null is HTTP 404. */
    private var online: String? = null
    private var requests = 0
    private val downloader = ConfigDownloader(OkHttpClient.Builder().addInterceptor { chain ->
        requests++
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(if (online == null) 404 else 200).message("")
            .body(online.orEmpty().toResponseBody()).build()
    }.build())

    private val screen by lazy {
        ConfigSyncViewModel(
            gateway.get(),
            ConfigSync(gateway.get(), downloader, settings),
            settings,
            Dispatchers.Unconfined,
        ).also { scope.launch { it.syncResults.collect(results::add) } }
    }
    private val state get() = screen.state.value!!

    @Before
    fun setUp() {
        files = ConfigFolderProvider.install()
    }

    @After
    fun stop() = scope.cancel()

    private fun selectFolder() = gateway.get<ConfigFolder>().select(ConfigFolderProvider.TREE)

    private fun config(id: String) =
        """{"version": 1, "bots": [{"id": "$id", "webhookUrl": "https://example.com/$id"}]}"""

    private fun import(config: SyncedConfig?) =
        ConfigImportViewModel(gateway.context, gateway.get(), settings, Dispatchers.Unconfined).run {
            load(config!!)
            apply()
            assertTrue(state.value is ConfigImportViewModel.State.Done)
        }

    private fun SyncedConfig.text() = String(copyContent())

    @Test
    fun `opening the directory offers a new file until it is imported`() {
        selectFolder()
        files.put(ConfigFileNames.PLAIN, config("atlas"))

        screen.refresh()
        assertEquals("Documents/GrokBot", state.folderName)
        assertNotNull(state.news)
        // The preview was cancelled.
        screen.refresh()
        assertNotNull(state.news)
        assertEquals(0, targets.getAll().size)

        import(state.news)
        screen.refresh()
        assertNull(state.news)
        assertEquals(SyncStatus.Imported, state.folder)
        assertEquals("atlas", targets.getAll().single().id)

        files.put(ConfigFileNames.PLAIN, config("hermes"))
        screen.refresh()
        assertNotNull(state.news)
        assertTrue(results.isEmpty())
    }

    @Test
    fun `Sync Now finds a dismissed file again`() {
        selectFolder()
        files.put(ConfigFileNames.PLAIN, config("atlas"))
        screen.refresh()

        screen.dismissNews()
        assertNull(state.news)
        screen.refresh()
        assertNull(state.news)

        screen.syncNow()
        assertEquals(listOf(SyncResult.Found), results)
        assertNull(state.news)
        assertEquals(config("atlas"), state.toReview!!.text())
    }

    @Test
    fun `the address is only used by Sync Now, and nothing is imported by it`() {
        online = config("atlas")
        assertNull(screen.saveUrl("https://example.com/bots.gbconfig.json"))
        screen.refresh()
        assertTrue(state.isSetUp)
        assertEquals(0, requests)
        assertNull(state.url)

        screen.syncNow()
        assertEquals(1, requests)
        assertEquals(listOf(SyncResult.Found), results)
        assertEquals(ConfigSource.Url, state.toReview!!.source)
        assertEquals(0, targets.getAll().size)

        import(state.toReview)
        screen.refresh()
        assertEquals(SyncStatus.Imported, state.url)
        assertEquals(1, requests)

        screen.syncNow()
        assertEquals(SyncResult.AlreadyImported, results.last())
    }

    @Test
    fun `a new file comes before the address, a dismissed one after it`() {
        selectFolder()
        files.put(ConfigFileNames.PLAIN, config("folder"))
        online = config("url")
        screen.saveUrl("https://example.com/a")

        screen.syncNow()
        assertEquals(ConfigSource.Folder, state.toReview!!.source)

        screen.dismissNews()
        assertEquals(ConfigSource.Url, state.toReview!!.source)
    }

    @Test
    fun `failures are shown next to what worked`() {
        selectFolder()
        screen.saveUrl("https://example.com/a")
        screen.syncNow()
        assertEquals(SyncStatus.NoFile, state.folder)
        assertEquals("The server answered HTTP 404", (state.url as SyncStatus.Failed).message)
        assertEquals(listOf(SyncResult.Failed), results)

        // The old error says nothing about another address.
        gateway.get<ConfigSyncSettings>().url = "https://example.com/b"
        screen.refresh()
        assertNull(state.url)

        files.isGone = true
        screen.refresh()
        assertTrue(state.folder is SyncStatus.Failed)
        assertNull(state.news)
    }

    @Test
    fun `a wrong address isn't saved and an empty one removes it`() {
        assertNull(screen.saveUrl(" https://example.com/a "))
        assertEquals("https://example.com/a", screen.url)

        assertEquals("The address must start with https://", screen.saveUrl("http://example.com/b"))
        assertEquals("https://example.com/a", screen.url)

        assertNull(screen.saveUrl(" "))
        assertNull(screen.url)
        assertFalse(state.isSetUp)
        screen.syncNow()
        assertEquals(listOf(SyncResult.NoFile), results)
    }

    @Test
    fun `a config that isn't needed any more is wiped`() {
        selectFolder()
        files.put(ConfigFileNames.PLAIN, config("atlas"))
        screen.refresh()
        val old = state.news!!

        screen.forgetFolder()
        assertNull(state.folderName)
        assertTrue(old.copyContent().all { it == 0.toByte() })
    }
}
