package me.capcom.smsgateway.testing

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import org.robolectric.Robolectric
import java.io.File
import java.nio.file.Files

/** Stands in for the storage app behind Android's folder picker. */
class ConfigFolderProvider : ContentProvider() {
    private val folder: File = Files.createTempDirectory("config").toFile()

    /** The user deleted the folder or took the access away. */
    var isGone = false

    fun put(name: String, content: String, modifiedAt: Long = 1_000) = File(folder, name).run {
        writeText(content)
        setLastModified(modifiedAt)
    }

    fun putFolder(name: String) = File(folder, name).mkdir()

    fun delete(name: String) = File(folder, name).delete()

    override fun query(
        uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?
    ): Cursor {
        if (isGone) throw SecurityException("No access to $uri")
        check(uri.lastPathSegment == "children")
        // In another order than requested.
        return MatrixCursor(
            arrayOf(
                Document.COLUMN_MIME_TYPE,
                Document.COLUMN_LAST_MODIFIED,
                Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_DOCUMENT_ID,
            )
        ).apply {
            folder.listFiles().orEmpty().forEach {
                val type = if (it.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream"
                addRow(arrayOf(type, it.lastModified(), it.name, "$ROOT/${it.name}"))
            }
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(
        File(folder, DocumentsContract.getDocumentId(uri).substringAfterLast('/')),
        ParcelFileDescriptor.MODE_READ_ONLY,
    )

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

    companion object {
        private const val AUTHORITY = "com.android.externalstorage.documents"
        private const val ROOT = "primary:Documents/GrokBot"

        /** What the folder picker returns for it. */
        val TREE: Uri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT)

        fun install(): ConfigFolderProvider = Robolectric.buildContentProvider(ConfigFolderProvider::class.java)
            .create(ProviderInfo().apply { authority = AUTHORITY })
            .get()
    }
}
