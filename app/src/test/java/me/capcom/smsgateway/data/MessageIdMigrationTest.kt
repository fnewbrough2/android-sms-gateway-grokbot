package me.capcom.smsgateway.data

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The id rekey upstream shipped as database 25 to 26. This fork already used
 * version 26, so the same change is [MIGRATION_36_37].
 */
@RunWith(RobolectricTestRunner::class)
class MessageIdMigrationTest {
    private fun newDb(name: String): SupportSQLiteDatabase {
        val context: Context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(name)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(36) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        val db = helper.writableDatabase
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `incoming_messages`
               (`id` TEXT NOT NULL, `type` TEXT NOT NULL, `sender` TEXT NOT NULL, `recipient` TEXT,
                `simNumber` INTEGER, `subscriptionId` INTEGER, `contentPreview` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `gateway__inbox_upload`
               (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `message_id` TEXT NOT NULL, `type` TEXT NOT NULL,
                `sender_encrypted` TEXT NOT NULL, `recipient_encrypted` TEXT, `sim_number` INTEGER,
                `message_created_at` INTEGER NOT NULL, `content_encrypted` TEXT NOT NULL,
                `attachments_encrypted` TEXT)"""
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_gateway__inbox_upload_type_message_id` " +
                "ON `gateway__inbox_upload` (`type`, `message_id`)"
        )
        return db
    }

    private fun ids(db: SupportSQLiteDatabase, table: String, column: String): Set<String> {
        val result = mutableSetOf<String>()
        db.query("SELECT $column FROM $table").use { cursor ->
            while (cursor.moveToNext()) cursor.getString(0)?.let { result += it }
        }
        return result
    }

    private fun insertIncoming(db: SupportSQLiteDatabase, id: String, type: String) {
        db.execSQL(
            "INSERT INTO incoming_messages (id, type, sender, contentPreview, createdAt) VALUES (?, ?, 'sender', 'preview', 0)",
            arrayOf(id, type),
        )
    }

    private fun insertUpload(db: SupportSQLiteDatabase, messageId: String, type: String) {
        db.execSQL(
            "INSERT INTO gateway__inbox_upload (message_id, type, sender_encrypted, message_created_at, content_encrypted) VALUES (?, ?, 'x', 0, 'x')",
            arrayOf(messageId, type),
        )
    }

    @Test
    fun collidingLegacyIdsAreAllRekeyed() {
        val db = newDb("mig36-collision.db")
        try {
            insertIncoming(db, "text:100", "SMS")
            insertIncoming(db, "text:64", "SMS")
            insertIncoming(db, "data:-5", "DATA_SMS")
            insertIncoming(db, "rcs:-5", "RCS")
            insertIncoming(db, "text:deadbeef", "SMS")
            insertIncoming(db, "mms:1662", "MMS_DOWNLOADED")
            insertIncoming(db, "text:42", "MMS")

            insertUpload(db, "text:100", "SMS")
            insertUpload(db, "text:64", "SMS")
            insertUpload(db, "data:-5", "DATA_SMS")
            insertUpload(db, "mms:1662", "MMS_DOWNLOADED")

            MIGRATION_36_37.migrate(db)

            assertEquals(
                setOf("text:64", "text:40", "data:fffffffb", "rcs:fffffffb", "text:deadbeef", "mms:1662", "text:42"),
                ids(db, "incoming_messages", "id"),
            )
            assertEquals(
                setOf("text:64", "text:40", "data:fffffffb", "mms:1662"),
                ids(db, "gateway__inbox_upload", "message_id"),
            )
            assertFalse(ids(db, "incoming_messages", "id").any { it.startsWith("\u0001") })
            assertFalse(ids(db, "gateway__inbox_upload", "message_id").any { it.startsWith("\u0001") })
        } finally {
            db.close()
        }
    }

    @Test
    fun bareHexPendingUploadsGainTypePrefix() {
        val db = newDb("mig36-barehex.db")
        try {
            insertUpload(db, "deadbeef", "SMS")
            insertUpload(db, "fffffffb", "DATA_SMS")
            insertUpload(db, "abc123", "SMS")
            insertUpload(db, "abc123", "DATA_SMS")
            insertUpload(db, "cafe01", "SMS")
            insertUpload(db, "text:cafe01", "SMS")
            insertUpload(db, "mms:1662", "MMS_DOWNLOADED")
            insertUpload(db, "text:100", "SMS")
            insertUpload(db, "not-hex!", "SMS")

            MIGRATION_36_37.migrate(db)

            assertEquals(
                setOf(
                    "text:deadbeef",
                    "data:fffffffb",
                    "text:abc123",
                    "data:abc123",
                    "cafe01",
                    "text:cafe01",
                    "mms:1662",
                    "text:64",
                    "not-hex!",
                ),
                ids(db, "gateway__inbox_upload", "message_id"),
            )
            assertFalse(ids(db, "gateway__inbox_upload", "message_id").any { it.startsWith("\u0001") })
        } finally {
            db.close()
        }
    }

    @Test
    fun preExistingFinalIdRowIsKeptAndLegacyRowRestored() {
        val db = newDb("mig36-preexisting.db")
        try {
            insertIncoming(db, "text:ff", "SMS")
            insertIncoming(db, "text:255", "SMS")

            MIGRATION_36_37.migrate(db)

            assertEquals(setOf("text:ff", "text:255"), ids(db, "incoming_messages", "id"))
            assertFalse(ids(db, "incoming_messages", "id").any { it.startsWith("\u0001") })
        } finally {
            db.close()
        }
    }

    @Test
    fun roomMigratesTheExportedSchema() {
        val helper = MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            AppDatabase::class.java,
        )
        val name = "mig36-room-schema"
        helper.createDatabase(name, 36).use { db ->
            db.execSQL(
                "INSERT INTO incoming_messages (id, type, sender, contentPreview, createdAt) " +
                    "VALUES ('text:-5', 'SMS', '+15555550100', 'hi', 1)",
            )
            db.execSQL(
                "INSERT INTO gateway__inbox_upload " +
                    "(message_id, type, sender_encrypted, message_created_at, content_encrypted) " +
                    "VALUES ('deadbeef', 'SMS', 'x', 0, 'x')",
            )
        }
        helper.runMigrationsAndValidate(name, 37, true, MIGRATION_36_37).use { db ->
            assertEquals(setOf("text:fffffffb"), ids(db, "incoming_messages", "id"))
            assertEquals(setOf("text:deadbeef"), ids(db, "gateway__inbox_upload", "message_id"))
        }
    }
}
