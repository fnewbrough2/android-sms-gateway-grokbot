import unittest

from sms_gateway_mcp.errors import GatewayError
from sms_gateway_mcp.settings import DEFAULT_BASE_URL, load_settings


class LoadSettingsTest(unittest.TestCase):
    def test_defaults_and_split_login(self):
        settings = load_settings({"SMS_GATEWAY_USER": "example-user", "SMS_GATEWAY_PASS": "test-pass-value"})
        self.assertEqual(settings.base_url, DEFAULT_BASE_URL)
        self.assertEqual(settings.base_url, "https://api.sms-gate.app/3rdparty/v1")
        self.assertEqual(settings.username, "example-user")
        self.assertEqual(settings.password, "test-pass-value")
        self.assertIsNone(settings.gbconfig_path)
        self.assertNotIn("test-pass-value", repr(settings))

    def test_auth_wins_and_password_may_contain_a_colon(self):
        settings = load_settings(
            {
                "SMS_GATEWAY_AUTH": "example-user:pass:word",
                "SMS_GATEWAY_USER": "other-user",
                "SMS_GATEWAY_PASS": "other-pass",
                "SMS_GATEWAY_GBCONFIG_PATH": "bots.gbconfig.json",
                "SMS_GATEWAY_URL": "http://127.0.0.1:8080/",
            }
        )
        self.assertEqual(settings.username, "example-user")
        self.assertEqual(settings.password, "pass:word")
        self.assertEqual(settings.base_url, "http://127.0.0.1:8080")
        self.assertEqual(settings.gbconfig_path, "bots.gbconfig.json")

    def test_userinfo_and_query_in_the_url_are_dropped(self):
        settings = load_settings(
            {
                "SMS_GATEWAY_URL": "https://example-user:test-pass-value@api.sms-gate.app/3rdparty/v1?token=test-pass-value",
                "SMS_GATEWAY_AUTH": "other-user:other-pass",
            }
        )
        self.assertEqual(settings.base_url, "https://api.sms-gate.app/3rdparty/v1")
        self.assertEqual(settings.username, "other-user")
        self.assertNotIn("test-pass-value", settings.base_url)
        self.assertNotIn("test-pass-value", repr(settings))

    def test_errors_do_not_echo_a_partial_secret(self):
        cases = [
            {"SMS_GATEWAY_PASS": "test-pass-value"},
            {"SMS_GATEWAY_AUTH": "test-pass-value"},
            {"SMS_GATEWAY_AUTH": "example-user:test-pass-value", "SMS_GATEWAY_URL": "ftp://example.com"},
        ]
        for env in cases:
            with self.subTest(env):
                with self.assertRaises(GatewayError) as caught:
                    load_settings(env)
                self.assertNotIn("test-pass-value", str(caught.exception))


if __name__ == "__main__":
    unittest.main()
