package me.capcom.smsgateway.modules.gbconfig.sync

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import me.capcom.smsgateway.modules.gbconfig.GbConfigReader
import java.io.File
import java.io.FileNotFoundException

/** The folder with the bot config, through the access that the user gave in Android's folder picker. */
class ConfigFolder(
    context: Context,
    private val settings: ConfigSyncSettings,
) {
    private val resolver: ContentResolver = context.contentResolver

    val name: String?
        get() = settings.folder?.let(::describe)

    /**
     * Where the folder picker should start. The folder is created if it can be, otherwise the
     * picker starts one level above and the user creates it there.
     */
    fun suggestion(): Uri {
        @Suppress("DEPRECATION")
        val documents = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        // Works without a permission since Android 11.
        val exists = runCatching {
            File(documents, FOLDER).let { it.isDirectory || it.mkdirs() }
        }.getOrDefault(false)

        val path = Environment.DIRECTORY_DOCUMENTS + if (exists) "/$FOLDER" else ""
        return DocumentsContract.buildDocumentUri(LOCAL_FILES, "primary:$path")
    }

    /** @param tree what the folder picker returned */
    fun select(tree: Uri) {
        resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val previous = settings.folder
        settings.folder = tree
        settings.dismissed = null
        if (previous != tree) previous?.let(::release)
    }

    fun forget() {
        settings.folder?.let(::release)
        settings.folder = null
    }

    /**
     * @return null when the folder has no config
     * @throws Exception when the folder is gone or the access to it was taken away
     */
    fun read(): SyncedConfig? {
        val tree = settings.folder ?: return null
        val file = ConfigFileNames.pick(list(tree)) ?: return null
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, file.id)
        val content = resolver.openInputStream(uri)?.use(GbConfigReader::readLimited)
            ?: throw FileNotFoundException()
        return SyncedConfig(ConfigSource.Folder, content)
    }

    private fun list(tree: Uri): List<FolderFile> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree)
        )
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_MIME_TYPE,
        )
        val cursor = resolver.query(children, columns, null, null, null) ?: throw FileNotFoundException()
        return cursor.use {
            // Some storage apps answer with other columns than requested.
            val (id, name, modifiedAt, type) = columns.map(it::getColumnIndex)
            if (id < 0 || name < 0) throw FileNotFoundException()
            buildList {
                while (it.moveToNext()) {
                    if (type >= 0 && it.getString(type) == Document.MIME_TYPE_DIR) continue
                    add(
                        FolderFile(
                            id = it.getString(id),
                            name = it.getString(name).orEmpty(),
                            modifiedAt = if (modifiedAt >= 0) it.getLong(modifiedAt) else 0,
                        )
                    )
                }
            }
        }
    }

    private fun release(tree: Uri) {
        try {
            resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            // The user already took it away in the Android settings.
        }
    }

    companion object {
        const val FOLDER = "GrokBot"
        private const val LOCAL_FILES = "com.android.externalstorage.documents"
        const val STANDARD_NAME = "Documents/$FOLDER"

        /** "Documents/GrokBot" for "primary:Documents/GrokBot". */
        private fun describe(tree: Uri): String {
            val id = DocumentsContract.getTreeDocumentId(tree)
            return id.substringAfter(':').ifEmpty { id }
        }
    }
}
