"""Golden .gbconfig fixtures shared with the Android unit tests.

Run with: python3 -m unittest discover -s tools -v
"""

import base64
import json
import unittest
from pathlib import Path

import gbconfig_gen as gen
from jsonschema import Draft202012Validator
from jsonschema.exceptions import ValidationError

ROOT = Path(__file__).resolve().parent.parent
FIXTURES = ROOT / "schemas" / "fixtures"
SCHEMA_PATH = ROOT / "schemas" / "gbconfig.v1.schema.json"


class SchemaFixturesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.schema = json.loads(SCHEMA_PATH.read_text("utf-8"))
        Draft202012Validator.check_schema(cls.schema)
        cls.validator = Draft202012Validator(cls.schema)
        cls.manifest = json.loads((FIXTURES / "manifest.json").read_text("utf-8"))

    def load(self, relative):
        return json.loads((FIXTURES / relative).read_text("utf-8"))

    def test_schema_matches_the_generator(self):
        version = self.schema["properties"]["version"]
        self.assertEqual(version["const"], gen.VERSION)
        self.assertEqual(self.schema["$defs"]["bots"]["maxItems"], gen.MAX_BOTS)
        self.assertEqual(self.schema["$defs"]["routes"]["maxItems"], gen.MAX_ROUTES)

        bot = self.schema["$defs"]["bot"]["properties"]
        self.assertEqual(
            {mode for mode in bot["authMode"]["enum"] if mode is not None},
            set(gen.AUTH_MODES),
        )
        route = self.schema["$defs"]["route"]["properties"]
        self.assertEqual(set(route["type"]["enum"]), set(gen.ROUTE_TYPES))
        filters = self.schema["$defs"]["filters"]["properties"]
        window = filters["dedupWindowSeconds"]
        self.assertEqual((window["minimum"], window["maximum"]), gen.DEDUP_WINDOW_RANGE)
        self.assertEqual(
            {policy for policy in filters["unmatchedPolicy"]["enum"] if policy is not None},
            set(gen.UNMATCHED_POLICIES),
        )
        self.assertEqual(filters["rules"]["maxItems"], gen.MAX_FILTER_RULES)
        rule = self.schema["$defs"]["filterRule"]["properties"]
        self.assertEqual(set(rule["action"]["enum"]), set(gen.FILTER_ACTIONS))
        self.assertEqual(set(rule["match"]["enum"]), set(gen.FILTER_MATCHES))
        for name in ("version", "bots", "filters", "routes", "replyRelay"):
            self.assertIn(name, self.schema["properties"])
        relay = self.schema["properties"]["replyRelay"]
        self.assertEqual(relay["required"], ["url"])
        self.assertFalse(relay["additionalProperties"])
        for name in ("allowedSenders", "dropOtp", "dedupWindowSeconds", "unmatchedPolicy", "ignoreSelfEcho", "rules"):
            self.assertIn(name, filters)
        for name in ("action", "match", "value", "label", "enabled"):
            self.assertIn(name, rule)
        for name in ("id", "name", "prefix", "webhookUrl", "authMode", "enabled", "isDefault", "secret", *gen.BOT_FLAGS, *gen.BOT_LISTS):
            self.assertIn(name, bot)
        self.assertEqual(tuple(bot["events"]["items"]["enum"]), gen.BOT_EVENTS)
        for kind in gen.AVATAR_TYPES:
            self.assertRegex(f"data:image/{kind};base64,AAAA", bot["avatar"]["pattern"])
        largest = base64.b64encode(bytes(gen.AVATAR_MAX_BYTES)).decode()
        self.assertEqual(bot["avatar"]["maxLength"], len(f"data:image/jpeg;base64,{largest}"))
        for kind in gen.VOICE_TYPES:
            self.assertRegex(f"data:audio/{kind};base64,AAAA", bot["voiceIntro"]["pattern"])
        self.assertEqual(bot["voiceIntro"]["maxLength"], len(f"data:audio/mpeg;base64,{largest}"))
        self.assertEqual(gen.VOICE_MAX_BYTES, gen.AVATAR_MAX_BYTES)
        for name in (*gen.FILTER_LISTS, *gen.FILTER_FLAGS):
            self.assertIn(name, filters)
        for name, limits in gen.BOT_NUMBERS.items():
            self.assertEqual((bot[name]["minimum"], bot[name]["maximum"]), limits)
        for name in ("type", "bot", "phone", "label", "title", "conversationKey", "enabled"):
            self.assertIn(name, route)

    def test_valid_fixtures(self):
        files = [case["file"] for case in self.manifest["valid"]]
        self.assertIn("valid/v1-bots-only.json", files)
        self.assertIn("valid/v1-without-routes.json", files)
        self.assertIn("valid/v1-with-routes.json", files)
        self.assertIn("valid/v1-with-filter-rules.json", files)
        self.assertIn("valid/v1-with-bot-options.json", files)
        self.assertIn("valid/v1-with-avatars.json", files)
        self.assertIn("valid/v1-with-voice-intros.json", files)
        self.assertIn("valid/v1-with-reply-relay.json", files)
        self.assertIn("valid/v1-exported.json", files)
        self.assertIn("valid/v1-legacy-events.json", files)
        self.assertIn("valid/v1-message-events.json", files)
        self.assertIn("valid/v1-mixed-events.json", files)
        for case in self.manifest["valid"]:
            with self.subTest(case["name"]):
                config = self.load(case["file"])
                self.validator.validate(config)
                gen.validate(config)
                if case["file"].endswith("v1-bots-only.json"):
                    self.assertNotIn("filters", config)
                    self.assertNotIn("routes", config)
                if case["file"].endswith("v1-without-routes.json"):
                    self.assertNotIn("routes", config)
                    self.assertNotIn("rules", config["filters"])
                if case["file"].endswith("v1-with-filter-rules.json"):
                    self.assertEqual(config["filters"]["unmatchedPolicy"], "drop_unmatched")
                    self.assertTrue(config["filters"]["ignoreSelfEcho"])
                    self.assertEqual(
                        [(rule["action"], rule["match"]) for rule in config["filters"]["rules"]],
                        [("block", "sender"), ("block", "keyword"), ("allow", "prefix"), ("allow", "sender")],
                    )
                    self.assertEqual(config["filters"]["rules"][0]["value"], "55501")
                    self.assertEqual(config["filters"]["rules"][3]["value"], "+1-555-555-0102")
                if case["file"].endswith("v1-with-routes.json"):
                    self.assertEqual([route["type"] for route in config["routes"]], ["contact", "group"])
                    self.assertEqual(config["routes"][0]["bot"], "atlas")
                    self.assertEqual(config["routes"][0]["phone"], "+1-555-555-0100")
                    self.assertEqual(config["routes"][1]["bot"], "juno")
                    self.assertEqual(config["routes"][1]["title"], "Example Group")
                    self.assertEqual(config["routes"][1]["conversationKey"], "example-group-1")
                if case["file"].endswith("v1-with-reply-relay.json"):
                    self.assertEqual(config["replyRelay"]["url"], "https://example.com/reply-relay")
                    self.assertEqual(config["replyRelay"]["secret"], "relay-secret")
                    self.assertNotIn("replyRelay", self.load("valid/v1-bots-only.json"))

    def test_event_names_accept_both_families_and_reject_unknown(self):
        legacy = self.load("valid/v1-legacy-events.json")
        fresh = self.load("valid/v1-message-events.json")
        mixed = self.load("valid/v1-mixed-events.json")
        unknown = self.load("invalid/unknown-event.json")
        for config in (legacy, fresh, mixed):
            self.validator.validate(config)
            gen.validate(config)
        self.assertEqual(
            legacy["bots"][0]["events"],
            ["sms:received", "sms:sent", "sms:delivered", "sms:failed", "sms:cancelled"],
        )
        self.assertEqual(
            fresh["bots"][0]["events"],
            ["sms:received", "message:sent", "message:delivered", "message:failed", "message:cancelled"],
        )
        self.assertEqual(mixed["bots"][0]["events"], ["sms:received", "sms:sent", "message:delivered"])
        self.assertEqual(gen.duplicate_event_notes(legacy), [])
        version_note = (
            "Note: Atlas uses {names}. This file imports fine here. "
            "That only matters if the file goes back to a phone with version 1.7, "
            "which will refuse those names."
        )
        self.assertEqual(
            gen.duplicate_event_notes(fresh),
            [version_note.format(
                names="Message sent · Message delivered · Message failed, with the reason · Message cancelled"
            )],
        )
        self.assertEqual(
            gen.duplicate_event_notes(mixed),
            [version_note.format(names="Message delivered")],
        )
        both = {
            "version": 1,
            "bots": [{
                "id": "atlas",
                "name": "Atlas",
                "webhookUrl": "https://example.com/hooks/atlas",
                "events": ["sms:sent", "message:sent", "sms:failed", "message:delivered"],
            }],
        }
        gen.validate(both)
        self.assertEqual(
            gen.duplicate_event_notes(both),
            [
                (
                    "Note: Atlas gets two notifications when a message is sent, "
                    "from Message sent and SMS sent (older name). "
                    "Keep one of those. The person who received the text is not notified twice."
                ),
                version_note.format(names="Message sent · Message delivered"),
            ],
        )
        self.assertIn("sms:batch:received", unknown["bots"][0]["events"])
        with self.assertRaises(gen.ConfigError) as caught:
            gen.validate(unknown)
        message = str(caught.exception)
        self.assertIn("sms:batch:received", message)
        self.assertIn("Message sent", message)
        self.assertIn("Older: SMS sent", message)
        self.assertLess(message.index("Message sent"), message.index("Older:"))
        with self.assertRaises(ValidationError):
            self.validator.validate(unknown)

    def test_invalid_fixtures(self):
        self.assertGreaterEqual(len(self.manifest["invalid"]), 1)
        for case in self.manifest["invalid"]:
            with self.subTest(case["name"]):
                config = self.load(case["file"])
                with self.assertRaises(gen.ConfigError):
                    gen.validate(config)
                if case["schemaValid"]:
                    self.validator.validate(config)
                else:
                    with self.assertRaises(ValidationError):
                        self.validator.validate(config)


if __name__ == "__main__":
    unittest.main()
