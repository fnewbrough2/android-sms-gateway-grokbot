package me.capcom.smsgateway.modules.webhooks.delivery

import com.google.gson.JsonParser
import me.capcom.smsgateway.modules.webhooks.payload.MmsDownloadedPayload
import me.capcom.smsgateway.modules.webhooks.payload.RecentMessage
import me.capcom.smsgateway.modules.webhooks.payload.SmsEventPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class BodyLimiterTest {
    private fun mms(vararg sizes: Int) = MmsDownloadedPayload(
        messageId = "1",
        sender = "+15551234567",
        recipient = null,
        simNumber = 1,
        body = "Look",
        subject = null,
        attachments = sizes.mapIndexed { index, size ->
            MmsDownloadedPayload.Attachment(index.toLong(), "image/jpeg", "$index.jpg", 1L, "A".repeat(size))
        },
        receivedAt = Date(0),
    )

    private fun fit(payload: Any, maxBytes: Int) =
        BodyLimiter.fit(payload, maxBytes, WebhookJson.gson::toJson)

    private fun attachments(json: String) =
        WebhookJson.gson.fromJson(json, MmsDownloadedPayload::class.java).attachments

    @Test
    fun `attachments far over 64 KB are kept when they fit`() {
        val json = fit(mms(400_000, 300_000), 1024 * 1024)

        assertEquals(listOf(400_000, 300_000), attachments(json).map { it.data?.length })
    }

    @Test
    fun `the biggest attachments are dropped first and stay listed`() {
        val json = fit(mms(50_000, 900_000, 60_000), 200_000)

        val result = attachments(json)
        assertEquals(3, result.size)
        assertEquals(50_000, result[0].data?.length)
        assertNull(result[1].data)
        assertEquals(true, result[1].dataOmitted)
        assertEquals("1.jpg", result[1].name)
        assertEquals(60_000, result[2].data?.length)
        assertTrue(json.toByteArray().size <= 200_000)
    }

    @Test
    fun `the result fits for every limit`() {
        for (limit in 1_500..30_000 step 97) {
            val json = fit(mms(9_000, 7_000, 5_000, 3_000), limit)
            assertTrue("limit $limit", json.toByteArray().size <= limit)
        }
    }

    @Test
    fun `earlier messages are dropped oldest first, and the text stays`() {
        val payload = SmsEventPayload.SmsReceived("1", "+15555550100", null, 1, "Now", Date(0))
            .forBot(null, (1..5).map { RecentMessage("+15555550100", "$it".repeat(100), Date(0)) })
        fun recent(limit: Int) = JsonParser.parseString(fit(payload, limit)).asJsonObject.let {
            assertEquals("Now", it["message"].asString)
            it["recent"]?.asJsonArray?.map { entry -> entry.asJsonObject["text"].asString.take(1) }
        }

        assertEquals(listOf("1", "2", "3", "4", "5"), recent(10_000))
        assertEquals(listOf("4", "5"), recent(600))
        assertNull(recent(10))
    }

    @Test
    fun `payloads without attachments are left alone`() {
        assertEquals("""{"a":"b"}""", fit(mapOf("a" to "b"), 1))
    }
}
