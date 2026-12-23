package me.capcom.smsgateway.modules.gbconfig.sync

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ConfigFolderTest {
    @get:Rule
    val gateway = GatewayRule()

    private lateinit var files: ConfigFolderProvider
    private val folder by lazy { gateway.get<ConfigFolder>() }
    private val settings by lazy { gateway.get<ConfigSyncSettings>() }
    private val permissions get() = gateway.context.contentResolver.persistedUriPermissions

    @Before
    fun setUp() {
        files = ConfigFolderProvider.install()
    }

    private fun content(): String? = folder.read()?.let { String(it.copyContent()) }

    @Test
    fun `the access is read-only and kept for the next start`() {
        folder.select(ConfigFolderProvider.TREE)

        val permission = permissions.single()
        assertEquals(ConfigFolderProvider.TREE, permission.uri)
        assertTrue(permission.isReadPermission)
        assertFalse(permission.isWritePermission)
        assertEquals("Documents/GrokBot", gateway.get<ConfigFolder>().name)
    }

    @Test
    fun `the access to the previous folder is given back`() {
        val other = DocumentsContract.buildTreeDocumentUri("com.example.files", "root:Other")
        folder.select(ConfigFolderProvider.TREE)
        folder.select(ConfigFolderProvider.TREE)
        assertEquals(1, permissions.size)

        folder.select(other)
        assertEquals(other, permissions.single().uri)

        folder.forget()
        assertEquals(0, permissions.size)
        assertNull(folder.name)
        assertNull(folder.read())
    }

    @Test
    fun `reads the file that counts and skips folders`() {
        folder.select(ConfigFolderProvider.TREE)
        assertNull(content())

        files.putFolder("bots.gbconfig.enc")
        files.put("team.gbconfig.enc", "team")
        assertEquals("team", content())

        files.put("bots.gbconfig.json", "plain")
        assertEquals("plain", content())

        files.delete("bots.gbconfig.enc")
        files.put("bots.gbconfig.enc", "encrypted")
        assertEquals("encrypted", content())
    }

    @Test
    fun `the picker starts in the standard folder, or above it when that can't be created`() {
        fun start(): String = DocumentsContract.getDocumentId(folder.suggestion())

        @Suppress("DEPRECATION")
        val documents = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        assertEquals("primary:Documents/GrokBot", start())
        assertTrue(File(documents, "GrokBot").isDirectory)

        File(documents, "GrokBot").delete()
        File(documents, "GrokBot").writeText("a file is in the way")
        assertEquals("primary:Documents", start())
    }

    @Test
    fun `folders of other storage apps have a name too`() {
        settings.folder = DocumentsContract.buildTreeDocumentUri("com.example.files", "root:")
        assertEquals("root:", folder.name)
        settings.folder = DocumentsContract.buildTreeDocumentUri("com.example.files", "42")
        assertEquals("42", folder.name)
        settings.folder = null as Uri?
        assertNull(folder.name)
    }
}
