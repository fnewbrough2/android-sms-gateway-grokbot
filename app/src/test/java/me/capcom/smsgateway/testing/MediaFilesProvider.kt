package me.capcom.smsgateway.testing

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import org.robolectric.Robolectric
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

/** Stands in for MediaStore: files of this installation in shared folders. */
class MediaFilesProvider : ContentProvider() {
    class Entry(val values: ContentValues, val content: File) {
        val path: String get() = values.getAsString(MediaColumns.RELATIVE_PATH) + values.getAsString(MediaColumns.DISPLAY_NAME)
        val isPending get() = values.getAsInteger(MediaColumns.IS_PENDING) == 1
    }

    val entries = mutableListOf<Entry>()
    var isBroken = false
    var isFull = false
    var calls = 0
        private set

    override fun query(
        uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?
    ): Cursor {
        use(uri)
        check(selection == "relative_path = ? AND _display_name = ?")
        return MatrixCursor(projection).apply {
            entries.forEachIndexed { index, entry ->
                if (entry.path == args!!.joinToString("") && !entry.isPending) addRow(arrayOf(index))
            }
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        use(uri)
        val saved = ContentValues(values).apply {
            put(MediaColumns.RELATIVE_PATH, getAsString(MediaColumns.RELATIVE_PATH).trimEnd('/') + "/")
        }
        entries += Entry(saved, Files.createTempFile("media", null).toFile())
        return ContentUris.withAppendedId(uri, entries.lastIndex.toLong())
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (isFull) throw FileNotFoundException("No space left")
        return ParcelFileDescriptor.open(entry(uri).content, ParcelFileDescriptor.parseMode(mode))
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?): Int {
        entry(uri).values.putAll(values)
        return 1
    }

    override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int {
        entries.remove(entry(uri))
        return 1
    }

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null

    private fun entry(uri: Uri) = entries[ContentUris.parseId(uri).toInt()]

    private fun use(uri: Uri) {
        calls++
        if (isBroken) throw IllegalStateException("Volume external_primary not found")
        check(uri == MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY))
    }

    companion object {
        fun install(): MediaFilesProvider = Robolectric.buildContentProvider(MediaFilesProvider::class.java)
            .create(ProviderInfo().apply { authority = MediaStore.AUTHORITY })
            .get()
    }
}
