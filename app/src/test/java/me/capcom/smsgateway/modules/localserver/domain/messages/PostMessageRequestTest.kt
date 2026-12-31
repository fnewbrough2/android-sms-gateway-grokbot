package me.capcom.smsgateway.modules.localserver.domain.messages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

internal class PostMessageRequestTest {

    private fun request(phoneNumbers: List<String>): PostMessageRequest =
        PostMessageRequest(
            id = null,
            message = "test",
            phoneNumbers = phoneNumbers,
            simNumber = null,
            withDeliveryReport = null,
            isEncrypted = null,
            _ttl = null,
            _validUntil = null,
        )

    @Test
    fun duplicatePhoneNumbersThrows() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            request(listOf("+15555550100", "+15555550100")).validate()
        }

        assertEquals("phone numbers must be unique", e.message)
    }

    @Test
    fun duplicatePhoneNumbersNonAdjacentThrows() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            request(listOf("+15555550100", "+15555550101", "+15555550100")).validate()
        }

        assertEquals("phone numbers must be unique", e.message)
    }

    @Test
    fun distinctPhoneNumbersPass() {
        val request = request(listOf("+15555550100", "+15555550101", "+15555550102"))

        assertSame(request, request.validate())
    }

    @Test
    fun singlePhoneNumberPasses() {
        val request = request(listOf("+15555550100"))

        assertSame(request, request.validate())
    }

    @Test
    fun emptyPhoneNumbersThrows() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            request(emptyList()).validate()
        }

        assertEquals("Empty phone numbers list", e.message)
    }
}
