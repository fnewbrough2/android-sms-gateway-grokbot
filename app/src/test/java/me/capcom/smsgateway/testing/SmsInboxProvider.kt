package me.capcom.smsgateway.testing

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** Stands in for the phone's SMS inbox, and for an MMS inbox without messages. */
class SmsInboxProvider : ContentProvider() {
    private class Row(val id: Long, val address: String, val body: String, val sentAt: Long, val receivedAt: Long)

    private val rows = mutableListOf<Row>()

    fun add(address: String, body: String, sentAt: Long, receivedAt: Long = sentAt): Long {
        val id = rows.size + 1L
        rows += Row(id, address, body, sentAt, receivedAt)
        return id
    }

    override fun query(
        uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?
    ): Cursor {
        val cursor = MatrixCursor(projection)
        if (uri.authority != "sms") return cursor

        val after = if (selection == "_id > ?") args!!.single().toLong() else 0
        val found = rows.filter { it.id > after }
        val sorted = if (order == "_id DESC LIMIT 1") found.takeLast(1) else found
        sorted.forEach { row ->
            cursor.addRow(projection!!.map {
                when (it) {
                    "_id" -> row.id
                    "address" -> row.address
                    "body" -> row.body
                    "date_sent" -> row.sentAt
                    "date" -> row.receivedAt
                    "sub_id" -> -1
                    else -> error("Unexpected column $it")
                }
            })
        }
        return cursor
    }

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

    companion object {
        fun install(context: Context): SmsInboxProvider {
            shadowOf(context.applicationContext as Application).grantPermissions(Manifest.permission.READ_SMS)
            Robolectric.buildContentProvider(SmsInboxProvider::class.java)
                .create(ProviderInfo().apply { authority = "mms" })
            return Robolectric.buildContentProvider(SmsInboxProvider::class.java)
                .create(ProviderInfo().apply { authority = "sms" })
                .get()
        }
    }
}
