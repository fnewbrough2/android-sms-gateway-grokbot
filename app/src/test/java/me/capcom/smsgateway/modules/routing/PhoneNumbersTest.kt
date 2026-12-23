package me.capcom.smsgateway.modules.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNumbersTest {
    @Test
    fun `the same number matches with a country code, punctuation or neither`() {
        val forms = listOf("+15555550100", "555-555-0100", "15555550100", "+1 (555) 555-0100", "5555550100")
        forms.forEach { left ->
            forms.forEach { right ->
                assertTrue("$left vs $right", PhoneNumbers.matches(left, right))
            }
        }
        assertEquals("5555550100", PhoneNumbers.matchKey("+1 555-555-0100"))
        assertEquals("5555550100", PhoneNumbers.matchKey("555.555.0100"))
    }

    @Test
    fun `a different number does not match`() {
        assertFalse(PhoneNumbers.matches("+15555550100", "+15555550199"))
        assertFalse(PhoneNumbers.matches("+15555550100", "555"))
        assertFalse(PhoneNumbers.matches("55501", "+15555550100"))
        assertFalse(PhoneNumbers.matches("+15555550100", null))
        assertFalse(PhoneNumbers.matches("+15555550100", "Ada"))
        assertFalse(PhoneNumbers.matches("", "5555550100"))
    }

    @Test
    fun `a short code is not treated as a phone number to text`() {
        assertFalse(PhoneNumbers.isDialable("45678"))
        assertTrue(PhoneNumbers.isDialable("+15555550100"))
        assertFalse(PhoneNumbers.isDialable(null))
    }
}
