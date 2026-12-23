import unittest

from sms_gateway_mcp.errors import GatewayError
from sms_gateway_mcp.phones import normalize_numbers, normalize_phone


class NormalizePhoneTest(unittest.TestCase):
    def test_ten_digit_us_numbers(self):
        cases = {
            "5555550100": "+15555550100",
            "555-555-0100": "+15555550100",
            "(555) 555-0100": "+15555550100",
            "555.555.0100": "+15555550100",
            "  555 555 0100  ": "+15555550100",
        }
        for raw, expected in cases.items():
            with self.subTest(raw):
                self.assertEqual(normalize_phone(raw), expected)

    def test_eleven_digits_and_e164(self):
        self.assertEqual(normalize_phone("15555550199"), "+15555550199")
        self.assertEqual(normalize_phone("1-555-555-0199"), "+15555550199")
        self.assertEqual(normalize_phone("+1 555 555 0100"), "+15555550100")
        self.assertEqual(normalize_phone("+447555550100"), "+447555550100")

    def test_rejects_bad_numbers(self):
        for raw in ("", "555555010", "5555550100x", "++15555550100", "abcdefghij"):
            with self.subTest(raw), self.assertRaises(GatewayError):
                normalize_phone(raw)

    def test_list_dedupes_and_limits_the_count(self):
        numbers = normalize_numbers(["555-555-0100", "+15555550100", "5555550199"])
        self.assertEqual(numbers, ["+15555550100", "+15555550199"])
        with self.assertRaisesRegex(GatewayError, "at least one"):
            normalize_numbers([])
        with self.assertRaisesRegex(GatewayError, "100"):
            normalize_numbers(["5555550100"] * 101)


if __name__ == "__main__":
    unittest.main()
