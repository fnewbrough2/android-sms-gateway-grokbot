package me.capcom.smsgateway.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.modules.avatars.db.AvatarVersion
import me.capcom.smsgateway.modules.avatars.db.BotAvatar
import me.capcom.smsgateway.modules.voice.db.BotVoiceIntro
import me.capcom.smsgateway.modules.incoming.db.IncomingMessage
import me.capcom.smsgateway.modules.incoming.db.IncomingMessageType
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.db.WebhookStatus
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class AppDatabaseMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Builds an older database from its exported schema. */
    private fun createDatabase(version: Int, fill: SQLiteDatabase.() -> Unit) {
        val schema = JsonParser.parseString(
            File("schemas/me.capcom.smsgateway.data.AppDatabase/$version.json").readText()
        ).asJsonObject["database"].asJsonObject

        val file = context.getDatabasePath("gateway").apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            schema["entities"].asJsonArray.map { it.asJsonObject }.forEach { entity ->
                fun JsonObject.sql() = this["createSql"].asString
                    .replace("\${TABLE_NAME}", entity["tableName"].asString)
                db.execSQL(entity.sql())
                entity["indices"]?.asJsonArray?.forEach { db.execSQL(it.asJsonObject.sql()) }
            }
            schema["setupQueries"].asJsonArray.forEach { db.execSQL(it.asString) }
            db.version = version
            db.fill()
        }
    }

    @Test
    fun `an upstream database is upgraded with its data`() = runBlocking {
        createDatabase(UPSTREAM) {
            execSQL(
                "INSERT INTO webhook_queue (id, url, payload, retry_count, next_attempt, status, created_at) " +
                        "VALUES ('q1', 'https://example.com', '{}', 2, 5, 'failed', 4)"
            )
        }

        val database = AppDatabase.getDatabase(context)
        try {
            val queued = database.webhookQueueDao().getById("q1")
            assertEquals(WebhookStatus.FAILED, queued.status)
            assertEquals(2, queued.retryCount)
            assertNull(queued.targetId)
            assertNull(queued.httpCode)
            assertTrue(database.webhookTargetsDao().getAll().isEmpty())
            assertTrue(database.webhookFilterRulesDao().getAll().isEmpty())
        } finally {
            database.close()
        }
    }

    @Test
    fun `bots of the first version keep getting the same messages`() {
        createDatabase(FIRST_WITH_BOTS) {
            fun insert(id: String, isDefault: Int, prefixes: String) = execSQL(
                "INSERT INTO webhook_target (id, name, url, authMode, enabled, isDefault, senders, " +
                        "prefixes, keywords, events, maxBodyBytes, createdAt) VALUES " +
                        "('$id', '$id', 'https://example.com', 'BEARER', 1, $isDefault, '[]', " +
                        "'$prefixes', '[]', '[\"sms:received\"]', 1048576, 1)"
            )
            insert("iris", 1, "[]")
            insert("atlas", 0, "[\"Atlas:\"]")
            insert("archive", 0, "[]")
        }

        val database = AppDatabase.getDatabase(context)
        try {
            val targets = database.webhookTargetsDao().getAll().associateBy { it.id }
            assertEquals(setOf("iris", "atlas", "archive"), targets.keys)
            assertEquals(WebhookAuthMode.BEARER, targets.getValue("iris").authMode)
            assertTrue(targets.getValue("iris").isDefault)
            assertFalse(targets.getValue("iris").hasRules)
            assertEquals(emptyList<String>(), targets.getValue("atlas").senders)
            // It had no rules, which used to mean everything.
            assertEquals(listOf("*"), targets.getValue("archive").senders)
            assertNull(targets.getValue("archive").configId)
        } finally {
            database.close()
        }
    }

    @Test
    fun `bots and messages of 1_2 are upgraded with every new option off`() {
        createDatabase(V1_2) {
            execSQL(
                "INSERT INTO webhook_target (id, name, url, authMode, enabled, isDefault, senders, " +
                        "prefixes, keywords, events, maxBodyBytes, createdAt, configId) VALUES " +
                        "('iris', 'Iris', 'https://example.com', 'BEARER', 1, 1, '[]', '[\"Iris:\"]', " +
                        "'[]', '[\"sms:received\"]', 65536, 1, 'iris')"
            )
            execSQL(
                "INSERT INTO incoming_messages (id, type, sender, contentPreview, createdAt) " +
                        "VALUES ('text:1', 'SMS', '+15555550100', 'hi', 1)"
            )
        }

        val database = AppDatabase.getDatabase(context)
        try {
            assertEquals(
                WebhookTarget(
                    id = "iris", name = "Iris", url = "https://example.com",
                    authMode = WebhookAuthMode.BEARER, enabled = true, isDefault = true,
                    senders = emptyList(), prefixes = listOf("Iris:"), keywords = emptyList(),
                    events = listOf("sms:received"), maxBodyBytes = 65536, createdAt = 1,
                    configId = "iris", autoReplyEnabled = false,
                    maxDeliveriesPerHour = 0, coalesceWindowSeconds = 0, includeRecent = false,
                ),
                database.webhookTargetsDao().getAll().single()
            )
            assertEquals(
                IncomingMessage(
                    id = "text:1", type = IncomingMessageType.SMS, sender = "+15555550100",
                    recipient = null, simNumber = null, subscriptionId = null,
                    contentPreview = "hi", createdAt = 1,
                ),
                database.incomingMessagesDao().selectById("text:1")
            )
        } finally {
            database.close()
        }
    }

    @Test
    fun `bots of 1_4 are upgraded without a picture and can get one`() {
        createDatabase(V1_4) {
            execSQL(
                "INSERT INTO webhook_target (id, name, url, authMode, enabled, isDefault, senders, " +
                        "prefixes, keywords, events, maxBodyBytes, createdAt, configId, autoReplyEnabled) VALUES " +
                        "('iris', 'Iris', 'https://example.com', 'BEARER', 1, 1, '[]', '[\"Iris:\"]', " +
                        "'[]', '[\"sms:received\"]', 65536, 1, 'iris', 1)"
            )
        }

        val database = AppDatabase.getDatabase(context)
        try {
            val iris = database.webhookTargetsDao().getAll().single()
            assertEquals("iris" to true, iris.id to iris.autoReplyEnabled)
            val avatars = database.botAvatarsDao()
            assertEquals(emptyList<AvatarVersion>(), avatars.getVersions())

            avatars.upsert(BotAvatar("iris", byteArrayOf(1, 2), "digest"))
            assertEquals(listOf(AvatarVersion("iris", "digest")), avatars.getVersions())
            database.webhookTargetsDao().delete("iris")
            assertEquals(emptyList<AvatarVersion>(), avatars.getVersions())
        } finally {
            database.close()
        }
    }

    @Test
    fun `bots and pictures of 1_5 are kept and can get a spoken introduction`() {
        createDatabase(V1_5) {
            execSQL(
                "INSERT INTO webhook_target (id, name, url, authMode, enabled, isDefault, senders, " +
                        "prefixes, keywords, events, maxBodyBytes, createdAt, configId, autoReplyEnabled, " +
                        "maxDeliveriesPerHour, coalesceWindowSeconds, includeRecent) VALUES " +
                        "('iris', 'Iris', 'https://example.com', 'BEARER', 1, 1, '[]', '[\"Iris:\"]', " +
                        "'[]', '[\"sms:received\"]', 65536, 1, 'iris', 1, 0, 0, 0)"
            )
            execSQL("INSERT INTO bot_avatar (botId, image, digest) VALUES ('iris', x'0102', 'digest')")
        }

        val database = AppDatabase.getDatabase(context)
        try {
            val iris = database.webhookTargetsDao().getAll().single()
            assertEquals("iris" to true, iris.id to iris.autoReplyEnabled)
            assertEquals(listOf(AvatarVersion("iris", "digest")), database.botAvatarsDao().getVersions())
            assertNull(database.botVoiceIntroDao().get("iris"))

            database.botVoiceIntroDao().upsert(BotVoiceIntro("iris", byteArrayOf(3, 4), "audio/ogg", "voice"))
            val stored = database.botVoiceIntroDao().get("iris")
            assertEquals("audio/ogg", stored!!.mimeType)
            assertEquals("voice", stored.digest)
            database.webhookTargetsDao().delete("iris")
            assertNull(database.botVoiceIntroDao().get("iris"))
            assertEquals(emptyList<AvatarVersion>(), database.botAvatarsDao().getVersions())
        } finally {
            database.close()
        }
    }

    private companion object {
        const val V1_5 = 35
        const val V1_4 = 34
        const val V1_2 = 29
        const val UPSTREAM = 25
        const val FIRST_WITH_BOTS = 26
    }
}
