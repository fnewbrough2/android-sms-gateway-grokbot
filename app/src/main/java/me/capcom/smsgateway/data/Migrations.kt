package me.capcom.smsgateway.data

import androidx.room.migration.AutoMigrationSpec
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL(
            """
            UPDATE message
            SET validUntil = strftime('%FT%TZ', createdAt / 1000 + 86400, 'unixepoch')
            WHERE validUntil IS NULL AND state = 'Pending'
        """.trimIndent()
        )
    }
}

val MIGRATION_13_14 = object : Migration(13, 14) {
    override fun migrate(database: SupportSQLiteDatabase) {
        // Create a new table with the desired schema (without the text column)
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS message_new (
                `id` TEXT NOT NULL,
                `withDeliveryReport` INTEGER NOT NULL DEFAULT 1,
                `simNumber` INTEGER,
                `validUntil` TEXT,
                `isEncrypted` INTEGER NOT NULL DEFAULT 0,
                `skipPhoneValidation` INTEGER NOT NULL DEFAULT 0,
                `priority` INTEGER NOT NULL DEFAULT 0,
                `type` TEXT NOT NULL DEFAULT 'Text',
                `source` TEXT NOT NULL DEFAULT 'Local',
                `content` TEXT NOT NULL,
                `state` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL DEFAULT 0,
                `processedAt` INTEGER,
                PRIMARY KEY(`id`)
            )
            """.trimIndent()
        )

        // Copy data from the old table to the new table
        database.execSQL(
            """
            INSERT INTO message_new (
                id,
                withDeliveryReport,
                simNumber,
                validUntil,
                isEncrypted,
                skipPhoneValidation,
                priority,
                source,
                type,
                content,
                state,
                createdAt,
                processedAt
            ) SELECT
                id,
                withDeliveryReport,
                simNumber,
                validUntil,
                isEncrypted,
                skipPhoneValidation,
                priority,
                source,
                'Text' AS type,
                '{"text": "' || replace(replace(text, '\\', '\\\\'), '"', '\\"') || '"}' AS content,
                state,
                createdAt,
                processedAt
            FROM message
        """.trimIndent()
        )

        // Drop the old table and rename the new table to the original name
        database.execSQL("DROP TABLE IF EXISTS message")
        database.execSQL("ALTER TABLE message_new RENAME TO message")

        // Create indices
        database.execSQL("CREATE INDEX IF NOT EXISTS index_Message_state ON message (state)")
        database.execSQL("CREATE INDEX IF NOT EXISTS index_Message_createdAt ON message (createdAt)")
        database.execSQL("CREATE INDEX IF NOT EXISTS index_Message_processedAt ON message (processedAt)")
    }
}

val MIGRATION_35_36 = object : Migration(35, 36) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `bot_voice_intro` (
                `botId` TEXT NOT NULL,
                `audio` BLOB NOT NULL,
                `mimeType` TEXT NOT NULL,
                `digest` TEXT NOT NULL,
                PRIMARY KEY(`botId`),
                FOREIGN KEY(`botId`) REFERENCES `webhook_target`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
        )
    }
}

val MIGRATION_21_22 = object : Migration(21, 22) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL(
            """
            DELETE FROM incoming_messages WHERE 1
        """.trimIndent()
        )
    }
}

/**
 * A bot without rules used to get every message. Now it gets none unless it is the default, so the
 * bots that relied on it get a rule that says the same.
 */
/**
 * Re-keys SMS, data-SMS and RCS inbox rows (and pending SMS/data cloud-upload
 * rows) from the legacy `<prefix>:<signed-decimal hashCode>` form to
 * `<prefix>:<unsigned-hex hashCode>`. Both encode the same 32 bits, so a row
 * re-exported after the upgrade dedupes instead of duplicating. Pending
 * SMS/data uploads that were queued under the bare unsigned-hex hashCode gain
 * the `text:` or `data:` prefix. MMS rows keep their legacy ids; refresh
 * dedupe probes those through the provider `_id`.
 *
 * Upstream shipped this as database 25 to 26. This fork already used version
 * 26 for the bot directory, so the same data change is version 36 to 37.
 */
val MIGRATION_36_37 = object : Migration(36, 37) {
    override fun migrate(database: SupportSQLiteDatabase) {
        rekeyLegacyTextDataIds(
            database,
            "incoming_messages",
            "id",
            "type IN ('SMS', 'DATA_SMS', 'RCS')",
        )
        rekeyLegacyTextDataIds(
            database,
            "gateway__inbox_upload",
            "message_id",
            "type IN ('SMS', 'DATA_SMS')",
        )
        prefixBareHexUploadIds(database)
    }
}

private fun rekeyLegacyTextDataIds(
    database: SupportSQLiteDatabase,
    table: String,
    idColumn: String,
    where: String,
) {
    val updates = mutableListOf<Triple<Long, String, String>>()
    database.query(
        "SELECT rowid, $idColumn FROM $table WHERE $where AND ($idColumn GLOB '*:[0-9]*' OR $idColumn GLOB '*:-[0-9]*')",
    ).use { cursor ->
        while (cursor.moveToNext()) {
            val legacyId = cursor.getString(1) ?: continue
            val value = legacyId.substringAfter(':').toLongOrNull() ?: continue
            val newId = "${legacyId.substringBefore(':')}:${value.toUInt().toString(16)}"
            updates += Triple(cursor.getLong(0), legacyId, newId)
        }
    }
    assignFinalIds(database, table, idColumn, updates)
}

/**
 * Prefixes pending SMS/data upload rows queued under the legacy bare
 * unsigned-hex hashCode with `text:` or `data:`. Runs after
 * [rekeyLegacyTextDataIds], whose finals are visible to the collision guard.
 */
private fun prefixBareHexUploadIds(database: SupportSQLiteDatabase) {
    val table = "gateway__inbox_upload"
    val idColumn = "message_id"
    val updates = mutableListOf<Triple<Long, String, String>>()
    database.query(
        "SELECT rowid, $idColumn, type FROM $table " +
            "WHERE type IN ('SMS', 'DATA_SMS') AND $idColumn NOT GLOB '*:*'",
    ).use { cursor ->
        while (cursor.moveToNext()) {
            val legacyId = cursor.getString(1) ?: continue
            if (!legacyId.matches(Regex("[0-9a-f]+"))) continue
            val prefix = if (cursor.getString(2) == "SMS") "text:" else "data:"
            updates += Triple(cursor.getLong(0), legacyId, prefix + legacyId)
        }
    }
    assignFinalIds(database, table, idColumn, updates)
}

/**
 * Parks every selected row under a rowid-unique temp key before assigning
 * finals, so a new key that still belongs to another legacy row cannot skip
 * or strand a row. A final id that already exists outside this batch restores
 * the legacy id. No row is left parked.
 */
private fun assignFinalIds(
    database: SupportSQLiteDatabase,
    table: String,
    idColumn: String,
    updates: List<Triple<Long, String, String>>,
) {
    fun tempKey(rowid: Long) = "\u0001mig32:$rowid-x"
    updates.forEach { (rowid, _, _) ->
        database.execSQL(
            "UPDATE $table SET $idColumn = ? WHERE rowid = ?",
            arrayOf<Any>(tempKey(rowid), rowid),
        )
    }
    updates.forEach { (rowid, legacyId, newId) ->
        database.execSQL(
            "UPDATE $table SET $idColumn = ? WHERE $idColumn = ? AND NOT EXISTS (SELECT 1 FROM $table WHERE $idColumn = ?)",
            arrayOf<Any>(newId, tempKey(rowid), newId),
        )
        database.execSQL(
            "UPDATE $table SET $idColumn = ? WHERE rowid = ? AND $idColumn = ?",
            arrayOf<Any>(legacyId, rowid, tempKey(rowid)),
        )
    }
}

class KeepCatchAllTargets : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) = db.execSQL(
        """
        UPDATE webhook_target SET senders = '["*"]'
        WHERE isDefault = 0 AND senders = '[]' AND prefixes = '[]' AND keywords = '[]'
        """.trimIndent()
    )
}
