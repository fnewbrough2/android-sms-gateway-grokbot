package me.capcom.smsgateway.modules.gbconfig.sync

import android.os.Environment
import android.provider.MediaStore.MediaColumns
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.testing.MediaFilesProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
class StandardFolderTest {
    @get:Rule
    val gateway = GatewayRule()

    private lateinit var media: MediaFilesProvider
    private val folder by lazy { gateway.get<StandardFolder>() }
    private val settings by lazy { gateway.get<ConfigSyncSettings>() }

    @Before
    fun setUp() {
        media = MediaFilesProvider.install()
    }

    @Test
    fun `the first start creates the folder with a readme`() {
        folder.ensureExists()

        val readme = media.entries.single()
        assertEquals("Documents/GrokBot/README.txt", readme.path)
        assertEquals("text/plain", readme.values.getAsString(MediaColumns.MIME_TYPE))
        assertFalse(readme.isPending)
        assertTrue(settings.isFolderPrepared)

        val text = readme.content.readText()
        assertTrue(text, "bots.gbconfig.enc" in text && "bots.gbconfig.json" in text)
        assertTrue(text, "Set Config Folder" in text)
    }

    @Test
    fun `it is done once, also when the user deletes the readme`() {
        folder.ensureExists()
        media.entries.clear()
        val calls = media.calls

        folder.ensureExists()
        assertEquals(0, media.entries.size)
        assertEquals(calls, media.calls)
    }

    @Test
    fun `an existing readme is left alone`() {
        folder.ensureExists()
        settings.isFolderPrepared = false

        folder.ensureExists()
        assertEquals(1, media.entries.size)
        assertTrue(settings.isFolderPrepared)
    }

    @Test
    fun `a readme from before a reinstall is left alone`() {
        @Suppress("DEPRECATION")
        val documents = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        File(documents, "GrokBot").mkdirs()
        File(documents, "GrokBot/README.txt").writeText("old")

        folder.ensureExists()
        assertEquals(0, media.entries.size)
        assertTrue(settings.isFolderPrepared)
    }

    @Test
    fun `a failure does not crash and is tried again at the next start`() {
        media.isBroken = true
        folder.ensureExists()
        assertFalse(settings.isFolderPrepared)

        media.isBroken = false
        folder.ensureExists()
        assertEquals(1, media.entries.size)
        assertTrue(settings.isFolderPrepared)
    }

    @Test
    fun `a readme that can't be written leaves nothing behind`() {
        media.isFull = true
        folder.ensureExists()
        assertEquals(0, media.entries.size)
        assertFalse(settings.isFolderPrepared)
    }

    @Test
    @Config(sdk = [28])
    fun `Android 9 and older are skipped, they would need a storage permission`() {
        folder.ensureExists()
        assertEquals(0, media.calls)
        assertFalse(settings.isFolderPrepared)
    }

    @Test
    fun `the readme is not taken for a config`() {
        assertNull(ConfigFileNames.pick(listOf(FolderFile("1", StandardFolder.README_NAME, 0))))
    }
}
