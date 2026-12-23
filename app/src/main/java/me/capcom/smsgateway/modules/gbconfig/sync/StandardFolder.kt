package me.capcom.smsgateway.modules.gbconfig.sync

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileNotFoundException

/**
 * Creates `Documents/GrokBot`, so that the user finds a place for the bot config instead of having
 * to make one. Android only creates such a folder together with a file, hence the readme.
 */
class StandardFolder(
    context: Context,
    private val settings: ConfigSyncSettings,
) {
    private val resolver = context.contentResolver

    /**
     * Does its work once and is safe to call at every start. It must not be called on the main
     * thread. After a failure it tries again at the next start.
     */
    @Synchronized
    fun ensureExists() {
        // Older versions need a storage permission for this.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || settings.isFolderPrepared) return
        try {
            if (!hasReadme()) createReadme()
            settings.isFolderPrepared = true
        } catch (e: Exception) {
            Log.w(TAG, "Can't create ${ConfigFolder.STANDARD_NAME}", e)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun hasReadme(): Boolean {
        // MediaStore only knows the files of this installation. One from before a reinstall is
        // visible as a file, and a second one would be called "README (1).txt".
        @Suppress("DEPRECATION")
        val documents = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        if (File(documents, "${ConfigFolder.FOLDER}/$README_NAME").exists()) return true

        val cursor = resolver.query(
            collection(),
            arrayOf(MediaColumns._ID),
            "${MediaColumns.RELATIVE_PATH} = ? AND ${MediaColumns.DISPLAY_NAME} = ?",
            // MediaStore adds the slash when it saves the path.
            arrayOf("$RELATIVE_PATH/", README_NAME),
            null,
        )
        return cursor?.use { it.moveToFirst() } ?: false
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createReadme() {
        val file = resolver.insert(collection(), ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, README_NAME)
            put(MediaColumns.MIME_TYPE, "text/plain")
            put(MediaColumns.RELATIVE_PATH, RELATIVE_PATH)
            put(MediaColumns.IS_PENDING, 1)
        }) ?: throw FileNotFoundException()

        try {
            resolver.openOutputStream(file)?.use { it.write(README.toByteArray()) }
                ?: throw FileNotFoundException()
            resolver.update(file, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            try {
                resolver.delete(file, null, null)
            } catch (cleanup: Exception) {
                e.addSuppressed(cleanup)
            }
            throw e
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun collection(): Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    companion object {
        private const val TAG = "StandardFolder"
        const val README_NAME = "README.txt"
        val RELATIVE_PATH = "${Environment.DIRECTORY_DOCUMENTS}/${ConfigFolder.FOLDER}"

        val README = """
            |SMS Gateway (Grok Bot) looks for your bots in this folder.
            |
            |1. Put one of these files here:
            |   ${ConfigFileNames.ENCRYPTED}   encrypted with a passphrase, contains the webhook keys (best)
            |   ${ConfigFileNames.PLAIN}  not encrypted, so leave the webhook keys out of it
            |2. In the app, open the Grok Bot tab and tap "Set Config Folder". Choose this folder.
            |   You only do this once. Android requires it before an app may read files here.
            |3. The app shows what it found. Check it and tap Import.
            |
            |When you replace the file later, the app offers the new version by itself.
            |
            |No file yet? Open "Grok Bot setup" in the app, tap "Copy Setup Prompt for Grok Bot" and
            |paste it into a chat with any Grok Bot. It makes the file for you.
            |
            |You can delete this readme.
            |
        """.trimMargin()
    }
}
