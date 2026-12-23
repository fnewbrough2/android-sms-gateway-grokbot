package me.capcom.smsgateway.ui.grokbot.configimport

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Which files other apps offer to open with this app, from the merged manifest. */
@RunWith(RobolectricTestRunner::class)
class ConfigFileIntentTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun opens(uri: String, type: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse(uri), type)
            .addCategory(Intent.CATEGORY_DEFAULT)
        return context.packageManager.queryIntentActivities(intent, 0)
            .any { it.activityInfo.name == ConfigImportActivity::class.java.name }
    }

    @Test
    fun `files are recognized by their type when the address says nothing`() {
        // Google Drive and the Downloads app.
        val drive = "content://com.google.android.apps.docs.storage/document/acc%3D1%3Bdoc%3Dencoded%3Dabc"
        val downloads = "content://com.android.providers.downloads.documents/document/msf%3A42"
        for (uri in listOf(drive, downloads)) {
            assertTrue(opens(uri, "application/octet-stream"))
            assertTrue(opens(uri, "application/json"))
            assertFalse(opens(uri, "text/plain"))
            assertFalse(opens(uri, "application/pdf"))
        }
    }

    @Test
    fun `files are recognized by their name when the type is wrong`() {
        val folder = "content://com.sec.android.app.myfiles.FileProvider/storage/emulated/0/Download"
        for (name in listOf("bots.gbconfig", "bots.gbconfig.json", "bots.gbconfig.enc", "my.bots.gbconfig.enc")) {
            assertTrue(name, opens("$folder/$name", "text/plain"))
        }
        assertFalse(opens("$folder/notes.txt", "text/plain"))
        assertFalse(opens("$folder/photo.enc", "image/png"))
    }

    @Test
    fun `web links are left to the browser`() {
        assertFalse(opens("https://example.com/bots.gbconfig", "application/json"))
        assertFalse(opens("file:///sdcard/bots.gbconfig", "application/json"))
    }
}
