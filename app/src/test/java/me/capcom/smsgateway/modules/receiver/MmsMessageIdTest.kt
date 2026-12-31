package me.capcom.smsgateway.modules.receiver

import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

internal class MmsMessageIdTest {
    @Test
    fun sameContentProducesSameId() {
        assertEquals(id(message()), id(message()))
    }

    @Test
    fun partOrderDoesNotChangeId() {
        val first = message().copy(
            attachments = listOf(part(1L, "image/jpeg", "photo.jpg"), part(2L, "text/plain", "note.txt")),
        )
        val second = message().copy(
            attachments = listOf(part(2L, "text/plain", "note.txt"), part(1L, "image/jpeg", "photo.jpg")),
        )

        assertEquals(id(first), id(second))
    }

    @Test
    fun providerLocalFieldsDoNotChangeId() {
        val original = message()
        val changed = original.copy(
            id = original.id + 1,
            attachments = original.attachments.map {
                it.copy(partId = it.partId + 100, data = "other", omitted = !it.omitted)
            },
        )

        assertEquals(id(original), id(changed))
    }

    @Test
    fun contentChangesChangeId() {
        val original = id(message())

        assertNotEquals(original, id(message().copy(sender = "+15555550188")))
        assertNotEquals(original, id(message().copy(date = Date(2_000_000_000_000L))))
        assertNotEquals(original, id(message().copy(subject = "Other")))
        assertNotEquals(original, id(message().copy(body = "Other")))
        assertNotEquals(
            original,
            id(message().copy(attachments = listOf(part(3L, "image/png", "photo.png")))),
        )
    }

    @Test
    fun delimiterLikeContentDoesNotCollide() {
        val first = message().copy(sender = "a\n3:bbb", subject = "x")
        val second = message().copy(sender = "a", subject = "3:bbb\nx")

        assertNotEquals(id(first), id(second))
    }

    @Test
    fun threadIdChangesTheContentDigest() {
        val original = message()
        assertNotEquals(id(original), id(original.copy(threadId = 7)))
        assertEquals(id(original.copy(threadId = 7)), id(original.copy(threadId = 7, id = 99)))
    }

    @Test
    fun recipientChangesId() {
        val original = message()

        assertNotEquals(
            id(original),
            id(original.copy(recipients = listOf("+15555550168"))),
        )
    }

    @Test
    fun recipientOrderDoesNotChangeId() {
        val first = message().copy(recipients = listOf("+15555550167", "+15555550168"))
        val second = message().copy(recipients = listOf("+15555550168", "+15555550167"))

        assertEquals(id(first), id(second))
    }

    @Test
    fun idHasHexShape() {
        val id = id(message())

        assertEquals(36, id.length)
        assertTrue(Regex("^mms:[0-9a-f]{32}$").matches(id))
    }

    @Test
    fun carrierHeadersKeepIdStableWhenContentChanges() {
        val first = message().copy(messageId = "<id1@example.com>", transactionId = "txn-1")
        val later = first.copy(
            body = "Hi! more text arrived after the observer accepted the row",
            recipients = listOf("+15555550167", "+15555550168"),
            attachments = first.attachments + part(4L, "image/png", "extra.png"),
        )

        assertEquals(id(first), id(later))
        assertTrue(Regex("^mms:[0-9a-f]{24}$").matches(id(first)))
    }

    @Test
    fun carrierMessageIdIsPreferredOverTransactionId() {
        val a = message().copy(messageId = "<id1@example.com>", transactionId = "txn-1")
        val b = message().copy(
            messageId = "<id1@example.com>",
            transactionId = "txn-2",
            sender = "+15555550181",
            body = "different content",
        )
        val transactionOnly = message().copy(messageId = null, transactionId = "txn-1")

        assertEquals(id(a), id(b))
        assertNotEquals(id(a), id(transactionOnly))
    }

    @Test
    fun transactionIdFallbackKeepsIdStableWhenContentChanges() {
        val first = message().copy(messageId = null, transactionId = "txn-9")
        val later = first.copy(
            body = "changed",
            attachments = listOf(part(9L, "audio/amr")),
        )

        assertEquals(id(first), id(later))
    }

    @Test
    fun receivedAndDownloadedShareKeyWhenCarrierMessageIdMatches() {
        val received = InboxMessage.MmsHeaders(
            messageId = "<id1@example.com>",
            transactionId = "notify-txn",
            subject = "Photos",
            size = 1024,
            contentClass = null,
            address = "+15555550199",
            date = Date(1_700_000_000_000L),
            subscriptionId = 1,
        )
        val downloaded = id(
            message().copy(messageId = "<id1@example.com>", transactionId = "retrieve-txn"),
        )

        assertEquals(received.id.removePrefix("mms-header:"), downloaded.removePrefix("mms:"))
        assertTrue(received.id.startsWith("mms-header:"))
    }

    @Test
    fun blankHeaderIdsUseAContentDigest() {
        fun headers(sender: String, whenMillis: Long) = InboxMessage.MmsHeaders(
            messageId = null,
            transactionId = "",
            subject = "Photos",
            size = 1024,
            contentClass = null,
            address = sender,
            date = Date(whenMillis),
            subscriptionId = null,
        )

        val first = headers("+15555550100", 1_700_000_000_000L)
        val same = headers("+15555550100", 1_700_000_000_000L)
        val otherSender = headers("+15555550101", 1_700_000_000_000L)

        assertEquals(first.id, same.id)
        assertEquals(first, same)
        assertEquals(first.hashCode(), same.hashCode())
        assertNotEquals(first.id, otherSender.id)
        assertNotEquals(first, otherSender)
        assertTrue(first.id.startsWith("mms-header:"))
        assertEquals(35, first.id.length)
    }

    @Test
    fun blankHeadersCompareEqualOnlyWhenTheirIdsMatch() {
        fun headers(subject: String, sim: Int?) = InboxMessage.MmsHeaders(
            messageId = null,
            transactionId = "",
            subject = subject,
            size = 1024,
            contentClass = null,
            address = "+15555550100",
            date = Date(1_700_000_000_000L),
            subscriptionId = sim,
        )

        val photos = headers("Photos", 1)
        val same = headers("Photos", 1)
        val otherSubject = headers("Video", 1)
        val otherSim = headers("Photos", 2)

        assertEquals(photos, same)
        assertNotEquals(photos.id, otherSubject.id)
        assertNotEquals(photos, otherSubject)
        assertNotEquals(photos.id, otherSim.id)
        assertNotEquals(photos, otherSim)
    }

    @Test
    fun aSharedCarrierHeaderStaysEqualWhenTheSubjectDiffers() {
        fun headers(subject: String) = InboxMessage.MmsHeaders(
            messageId = null,
            transactionId = "notify-txn",
            subject = subject,
            size = 1024,
            contentClass = null,
            address = "+15555550100",
            date = Date(1_700_000_000_000L),
            subscriptionId = 1,
        )

        assertEquals(headers("Photos").id, headers("Video").id)
        assertEquals(headers("Photos"), headers("Video"))
    }

    @Test
    fun receivedIdFallsBackToTransactionIdWithoutCarrierMessageId() {
        fun headers(messageId: String?) = InboxMessage.MmsHeaders(
            messageId = messageId,
            transactionId = "notify-txn",
            subject = null,
            size = 0,
            contentClass = null,
            address = "+15555550199",
            date = Date(1_700_000_000_000L),
            subscriptionId = null,
        )

        val a = headers(messageId = null)
        val b = headers(messageId = null)

        assertEquals(a.id, b.id)
        assertEquals(
            "mms-header:" + hashHex(encode("notify-txn"), 12),
            a.id,
        )
    }

    private fun id(message: MmsContentReader.MmsMessage): String =
        message.toInboxMessage().id

    private fun message() = MmsContentReader.MmsMessage(
        id = 42L,
        sender = "+15555550199",
        subject = "Photos",
        body = "Hi!",
        date = Date(1_700_000_000_000L),
        attachments = listOf(part(3L, "image/jpeg", "photo.jpg", 38421L)),
        subscriptionId = 1,
        recipients = listOf("+15555550167"),
    )

    private fun part(
        partId: Long,
        contentType: String,
        name: String? = null,
        size: Long? = 1L,
    ) = MmsContentReader.MmsAttachment(
        partId = partId,
        contentType = contentType,
        name = name,
        size = size,
        data = "BASE64",
        omitted = false,
    )
}
