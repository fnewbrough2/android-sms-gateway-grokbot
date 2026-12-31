import unittest

from sms_gateway_mcp.otp import is_otp


class OtpTest(unittest.TestCase):
    """The same cases as OtpDetectorTest.kt."""

    def test_codes_are_recognized(self):
        for sender, text in (
            ("72345", "Your verification code is 482913"),
            ("72345", "G-482913 is your Google verification code."),
            ("72345", "482 913 is your login code. Don't share it."),
            ("72345", "Your code: 4829"),
            ("Uber", "Your Uber code is 4829. Never share this code."),
            ("+15555550134", "Use 482913 to verify your account. Your one-time passcode expires in 10 minutes."),
            ("+15555550134", "AT&T: your security code is 48291384"),
            ("+15555550134", "Your 2FA code is 7KX2P9"),
            ("+15555550167", "Your code is 482913\n\n@example.com #482913"),
            ("Atlas", "Your verification code is 482913"),
            (None, "Your verification code is 482913"),
        ):
            with self.subTest(text):
                self.assertTrue(is_otp(sender, text))

    def test_real_messages_are_not_mistaken_for_codes(self):
        for sender, text in (
            ("+15555550167", "The gate code is 4829, see you at 6"),
            ("+15555550167", "Atlas: call me at 5555550167 about the zip code"),
            ("+15555550167", "My flight lands at 1830, gate 22"),
            ("+15555550167", "Can you verify the invoice total of $4829 for me?"),
            ("+15555550167", "What's the wifi password?"),
            ("72345", "Your package arrives on 12/22/2026"),
            ("72345", "Your bill of $482.13 is due"),
            ("+15555550167", ""),
            ("Atlas", "The gate code is 4829, see you at 6"),
            ("Juno Smith", "pin 4829 on the board please"),
            ("72345", None),
            (None, "Your code: 4829"),
        ):
            with self.subTest(text):
                self.assertFalse(is_otp(sender, text))


if __name__ == "__main__":
    unittest.main()
