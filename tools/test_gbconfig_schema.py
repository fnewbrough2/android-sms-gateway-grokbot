"""Golden .gbconfig fixtures shared with the Android unit tests.

Run with: python3 -m unittest discover -s tools -v
"""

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
        window = self.schema["$defs"]["filters"]["properties"]["dedupWindowSeconds"]
        self.assertEqual((window["minimum"], window["maximum"]), gen.DEDUP_WINDOW_RANGE)
        for name in ("version", "bots", "filters", "routes"):
            self.assertIn(name, self.schema["properties"])
        for name in ("id", "name", "prefix", "webhookUrl", "authMode", "enabled", "isDefault", "secret"):
            self.assertIn(name, bot)
        for name in ("type", "bot", "phone", "label", "title", "conversationKey", "enabled"):
            self.assertIn(name, route)

    def test_valid_fixtures(self):
        files = [case["file"] for case in self.manifest["valid"]]
        self.assertIn("valid/v1-without-routes.json", files)
        self.assertIn("valid/v1-with-routes.json", files)
        for case in self.manifest["valid"]:
            with self.subTest(case["name"]):
                config = self.load(case["file"])
                self.validator.validate(config)
                gen.validate(config)
                if case["file"].endswith("v1-without-routes.json"):
                    self.assertNotIn("routes", config)
                if case["file"].endswith("v1-with-routes.json"):
                    self.assertEqual([route["type"] for route in config["routes"]], ["contact", "group"])
                    self.assertEqual(config["routes"][0]["bot"], "atlas")
                    self.assertEqual(config["routes"][0]["phone"], "+1-555-555-0100")
                    self.assertEqual(config["routes"][1]["bot"], "juno")
                    self.assertEqual(config["routes"][1]["title"], "Example Group")
                    self.assertEqual(config["routes"][1]["conversationKey"], "example-group-1")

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
