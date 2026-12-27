package me.capcom.smsgateway.modules.receiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MmsGroupTest {
    private val phone = "+15555550100"
    private val ada = "+15555550101"
    private val ben = "+15555550102"
    private val names = mapOf(ada to "Ada", ben to "Ben")

    private fun group(recipients: List<String>, own: List<String> = listOf("555-555-0100"), thread: Long? = 7) =
        MmsGroup.of(ada, recipients, thread, own) { names[it] }

    @Test
    fun `another recipient makes it a group`() {
        assertEquals(MmsGroup("mms-thread:7", "Ada, Ben"), group(listOf(phone, ben)))
        assertEquals("unknown numbers stay numbers", "+15555550103, Ada", group(listOf(phone, "+15555550103"))?.title)
    }

    @Test
    fun `a message to this phone alone is no group`() {
        assertNull(group(listOf(phone)))
        assertNull(group(listOf(phone, phone)))
        assertNull(group(emptyList()))
        assertNull("the sender got a copy", group(listOf(phone, ada)))
    }

    @Test
    fun `without the number of this phone, two recipients are needed`() {
        assertNull(group(listOf(phone), own = emptyList()))
        assertEquals("mms-thread:7", group(listOf(phone, ben), own = emptyList())?.key)
        // A number from an old SIM card says nothing about the only recipient.
        assertNull(group(listOf(phone), own = listOf("+15555550199")))
    }

    @Test
    fun `a message outside of a conversation is no group`() = assertNull(group(listOf(phone, ben), thread = null))
}
