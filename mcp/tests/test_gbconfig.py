import json
import tempfile
import unittest
from pathlib import Path

from sms_gateway_mcp.gbconfig import list_bots
from sms_gateway_mcp.service import list_bots as list_bots_tool

ROOT = Path(__file__).resolve().parents[2]
FIXTURE = ROOT / "schemas" / "fixtures" / "valid" / "v1-with-routes.json"
SCHEMA = ROOT / "schemas" / "gbconfig.v1.schema.json"
SECRET = "synth-webhook-key-0100"
WEBHOOK = "https://example.com/hooks/secret-token-value"


def write_config(directory: str, payload: object) -> Path:
    path = Path(directory) / "bots.gbconfig.json"
    path.write_text(json.dumps(payload), encoding="utf-8")
    return path


class ListBotsTest(unittest.TestCase):
    def test_packaged_schema_matches_the_repo(self):
        packaged = Path(list_bots.__code__.co_filename).resolve().parent / "gbconfig.v1.schema.json"
        self.assertEqual(packaged.read_bytes(), SCHEMA.read_bytes())

    def test_valid_fixture_returns_names_prefixes_and_the_default_flag(self):
        result = list_bots(env={"SMS_GATEWAY_GBCONFIG_PATH": str(FIXTURE)})
        self.assertTrue(result["ok"])
        self.assertEqual(
            result["bots"],
            [
                {"id": "atlas", "name": "Atlas", "prefix": "atlas:", "is_default": True, "enabled": True, "has_avatar": False, "has_voice_intro": False},
                {"id": "juno", "name": "Juno", "prefix": "juno:", "is_default": False, "enabled": True, "has_avatar": False, "has_voice_intro": False},
            ],
        )
        self.assertEqual(
            result["routes"],
            [
                {
                    "type": "contact",
                    "bot": "atlas",
                    "phone": "+1-555-555-0100",
                    "label": "Example Contact",
                    "title": None,
                    "conversation_key": None,
                    "enabled": False,
                },
                {
                    "type": "group",
                    "bot": "juno",
                    "phone": None,
                    "label": None,
                    "title": "Example Group",
                    "conversation_key": "example-group-1",
                    "enabled": True,
                },
            ],
        )
        self.assertEqual(
            result["filters"],
            {
                "allowed_senders": [],
                "blocked_senders": None,
                "blocked_keywords": None,
                "required_prefixes": None,
                "required_keywords": None,
                "drop_short_codes": None,
                "drop_otp": True,
                "dedup_window_seconds": 30,
                "unmatched_policy": None,
                "ignore_self_echo": None,
                "rules": None,
            },
        )
        dumped = json.dumps(result)
        self.assertNotIn("example.com", dumped)
        self.assertNotIn("webhook", dumped.lower())
        self.assertNotIn("secret", dumped.lower())

    def test_filter_rules_are_listed(self):
        rules = FIXTURE.with_name("v1-with-filter-rules.json")
        filters = list_bots(env={"SMS_GATEWAY_GBCONFIG_PATH": str(rules)})["filters"]
        self.assertEqual(filters["unmatched_policy"], "drop_unmatched")
        self.assertEqual(len(filters["rules"]), 4)
        self.assertEqual(set(filters["rules"][0]), {"action", "match", "value", "label", "enabled"})

    def test_only_says_whether_a_bot_has_a_picture(self):
        pictures = FIXTURE.with_name("v1-with-avatars.json")
        result = list_bots(env={"SMS_GATEWAY_GBCONFIG_PATH": str(pictures)})
        self.assertEqual([bot["has_avatar"] for bot in result["bots"]], [True, True, True, False, False, False])
        self.assertEqual([bot["has_voice_intro"] for bot in result["bots"]], [False, False, False, False, False, False])
        dumped = json.dumps(result)
        self.assertNotIn("base64", dumped)
        for bot in json.loads(pictures.read_text("utf-8"))["bots"][:3]:
            self.assertNotIn(bot["avatar"].partition(",")[2][:20], dumped)

    def test_a_broken_picture_is_not_quoted(self):
        broken = FIXTURE.parents[1] / "invalid" / "avatar-bad-base64.json"
        result = list_bots_tool(env={"SMS_GATEWAY_GBCONFIG_PATH": str(broken)})
        self.assertFalse(result["ok"])
        self.assertIn("bots/0/avatar", result["error"])
        self.assertNotIn("UklGR", result["error"])

    def test_a_file_without_routes_and_filters_says_so(self):
        plain = FIXTURE.with_name("v1-bots-only.json")
        result = list_bots(env={"SMS_GATEWAY_GBCONFIG_PATH": str(plain)})
        self.assertIsNone(result["routes"])
        self.assertIsNone(result["filters"])

    def test_keys_and_addresses_are_removed_from_every_field(self):
        config = {
            "version": 1,
            "bots": [{"id": "atlas", "name": f"Atlas {SECRET}", "webhookUrl": WEBHOOK, "secret": SECRET}],
            "routes": [
                {"type": "contact", "phone": "+15555550100", "bot": "atlas", "label": WEBHOOK, "note": SECRET}
            ],
            "filters": {"rules": [{"action": "block", "match": "keyword", "value": SECRET, "x": SECRET}], "y": SECRET},
        }
        with tempfile.TemporaryDirectory() as directory:
            path = write_config(directory, config)
            result = list_bots_tool(env={"SMS_GATEWAY_GBCONFIG_PATH": str(path)})
        self.assertTrue(result["ok"])
        dumped = json.dumps(result)
        self.assertNotIn(SECRET, dumped)
        self.assertNotIn("example.com", dumped)

    def test_strips_webhook_urls_and_secrets(self):
        config = {
            "version": 1,
            "bots": [
                {
                    "id": "atlas",
                    "name": "Atlas",
                    "prefix": "atlas:",
                    "webhookUrl": WEBHOOK,
                    "secret": SECRET,
                    "authMode": "bearer",
                    "enabled": True,
                    "isDefault": True,
                    "apiKey": SECRET,
                }
            ],
        }
        with tempfile.TemporaryDirectory() as directory:
            path = write_config(directory, config)
            result = list_bots_tool(env={"SMS_GATEWAY_GBCONFIG_PATH": str(path)})
        dumped = json.dumps(result)
        self.assertTrue(result["ok"])
        self.assertEqual(
            set(result["bots"][0]),
            {"id", "name", "prefix", "is_default", "enabled", "has_avatar", "has_voice_intro"},
        )
        self.assertNotIn(SECRET, dumped)
        self.assertNotIn("example.com", dumped)
        self.assertNotIn("secret-token-value", dumped)
        self.assertNotIn("webhookUrl", dumped)

    def test_schema_errors_do_not_include_values(self):
        config = {
            "version": 1,
            "bots": [
                {
                    "id": "atlas",
                    "prefix": "atlas:",
                    "webhookUrl": "http://example.com/secret-token-value",
                    "secret": SECRET,
                }
            ],
        }
        with tempfile.TemporaryDirectory() as directory:
            path = write_config(directory, config)
            result = list_bots_tool(env={"SMS_GATEWAY_GBCONFIG_PATH": str(path)})
        self.assertFalse(result["ok"])
        self.assertIn("gbconfig v1", result["error"])
        self.assertNotIn(SECRET, result["error"])
        self.assertNotIn("secret-token-value", result["error"])
        self.assertNotIn("example.com", result["error"])

    def test_broken_json_does_not_quote_the_file(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "bots.gbconfig.json"
            path.write_text('{"secret": "' + SECRET, encoding="utf-8")
            result = list_bots_tool(env={"SMS_GATEWAY_GBCONFIG_PATH": str(path)})
        self.assertEqual(result["error"], "The config file is not valid JSON.")
        self.assertNotIn(SECRET, result["error"])

    def test_encrypted_file_is_refused(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "bots.gbconfig.enc"
            path.write_text(json.dumps({"format": "gbconfig-enc", "ciphertext": SECRET}), encoding="utf-8")
            result = list_bots_tool(env={"SMS_GATEWAY_GBCONFIG_PATH": str(path)})
        self.assertIn("encrypted", result["error"])
        self.assertNotIn(SECRET, result["error"])

    def test_a_bot_without_a_prefix_is_listed(self):
        with tempfile.TemporaryDirectory() as directory:
            path = write_config(
                directory,
                {"version": 1, "bots": [{"id": "atlas", "name": "Atlas", "webhookUrl": WEBHOOK}]},
            )
            result = list_bots(env={"SMS_GATEWAY_GBCONFIG_PATH": str(path)})
        self.assertEqual(result["bots"][0]["name"], "Atlas")
        self.assertNotIn("example.com", json.dumps(result))

    def test_message_events_are_accepted_and_unknown_events_are_not(self):
        fixtures = FIXTURE.parents[1]
        legacy = list_bots_tool(env={"SMS_GATEWAY_GBCONFIG_PATH": str(fixtures / "valid" / "v1-legacy-events.json")})
        fresh = list_bots_tool(env={"SMS_GATEWAY_GBCONFIG_PATH": str(fixtures / "valid" / "v1-message-events.json")})
        mixed = list_bots_tool(env={"SMS_GATEWAY_GBCONFIG_PATH": str(fixtures / "valid" / "v1-mixed-events.json")})
        unknown = list_bots_tool(env={"SMS_GATEWAY_GBCONFIG_PATH": str(fixtures / "invalid" / "unknown-event.json")})
        self.assertTrue(legacy["ok"])
        self.assertTrue(fresh["ok"])
        self.assertTrue(mixed["ok"])
        self.assertEqual(legacy["bots"][0]["id"], "atlas")
        self.assertFalse(unknown["ok"])
        self.assertIn("sms:batch:received", unknown["error"])
        self.assertIn("Message sent", unknown["error"])
        self.assertIn("Older: SMS sent", unknown["error"])
        self.assertLess(unknown["error"].index("Message sent"), unknown["error"].index("Older:"))
        self.assertNotIn("example.com", unknown["error"])

    def test_missing_path(self):
        result = list_bots_tool(env={})
        self.assertIn("SMS_GATEWAY_GBCONFIG_PATH", result["error"])


if __name__ == "__main__":
    unittest.main()
