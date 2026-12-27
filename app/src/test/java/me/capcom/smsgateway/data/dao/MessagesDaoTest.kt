package me.capcom.smsgateway.data.dao

import me.capcom.smsgateway.data.entities.Message
import me.capcom.smsgateway.data.entities.MessageWithRecipients
import me.capcom.smsgateway.domain.EntitySource
import me.capcom.smsgateway.domain.MessageContent
import me.capcom.smsgateway.testing.GatewayRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Date

@RunWith(RobolectricTestRunner::class)
class MessagesDaoTest {
    @get:Rule
    val gateway = GatewayRule()

    private val dao get() = gateway.get<MessagesDao>()

    private fun add(id: String, scheduleAt: Long?) = dao.insert(
        MessageWithRecipients(
            Message(
                id = id,
                content = MessageContent.Text("hi"),
                withDeliveryReport = false,
                simNumber = null,
                validUntil = null,
                scheduleAt = scheduleAt?.let(::Date),
                isEncrypted = false,
                skipPhoneValidation = false,
                priority = Message.PRIORITY_DEFAULT,
                source = EntitySource.Local,
                createdAt = 1_000,
            ),
            emptyList(),
        )
    )

    @Test
    fun `the next scheduled time keeps its milliseconds`() {
        assertNull(dao.nextScheduledTime())

        for (ms in listOf(999L, 501L, 500L, 1L, 0L)) {
            val at = 1_800_000_000_000L + ms
            add("m$ms", at)
            assertEquals(at, dao.nextScheduledTime())
            assertNull("not due yet", dao.getPendingFifo(Date(at - 1)))
            assertNotNull("due", dao.getPendingFifo(Date(at)))
        }
    }

    @Test
    fun `a message without a schedule is due now`() {
        add("later", 1_800_000_000_123L)
        add("now", null)

        assertEquals(0L, dao.nextScheduledTime())
    }
}
