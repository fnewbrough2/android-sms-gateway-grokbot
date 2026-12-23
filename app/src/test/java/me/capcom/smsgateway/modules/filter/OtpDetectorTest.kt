package me.capcom.smsgateway.modules.filter

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OtpDetectorTest {
    @Test
    fun `codes are recognized`() {
        listOf(
            "72345" to "Your verification code is 482913",
            "72345" to "G-482913 is your Google verification code.",
            "72345" to "482 913 is your login code. Don't share it.",
            "72345" to "Your code: 4829",
            "Uber" to "Your Uber code is 4829. Never share this code.",
            "+18005551234" to "Use 482913 to verify your account. Your one-time passcode expires in 10 minutes.",
            "+18005551234" to "AT&T: your security code is 48291384",
            "+18005551234" to "Your 2FA code is 7KX2P9",
            "+15551234567" to "Your code is 482913\n\n@example.com #482913",
            "Atlas" to "Your verification code is 482913",
        ).forEach { (sender, text) -> assertTrue(text, OtpDetector.isOtp(sender, text)) }
    }

    @Test
    fun `real messages are not mistaken for codes`() {
        listOf(
            "+15551234567" to "The gate code is 4829, see you at 6",
            "+15551234567" to "Atlas: call me at 5551234567 about the zip code",
            "+15551234567" to "My flight lands at 1830, gate 22",
            "+15551234567" to "Can you verify the invoice total of $4829 for me?",
            "+15551234567" to "What's the wifi password?",
            "72345" to "Your package arrives on 12/22/2026",
            "72345" to "Your bill of $482.13 is due",
            "+15551234567" to "",
            // RCS senders whose number isn't known have a name instead.
            "Atlas" to "The gate code is 4829, see you at 6",
            "Mum" to "What was the alarm code again, 4829 or 4892?",
            "Juno Smith" to "pin 4829 on the board please",
        ).forEach { (sender, text) -> assertFalse(text, OtpDetector.isOtp(sender, text)) }
    }

    @Test
    fun `missing text or sender is fine`() {
        assertFalse(OtpDetector.isOtp("72345", null))
        assertTrue(OtpDetector.isOtp(null, "Your verification code is 482913"))
        assertFalse(OtpDetector.isOtp(null, "Your code: 4829"))
    }
}
