#!/usr/bin/env python3
"""Parser tests for scripts/check_updates.py. No network."""
import os
import sys
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "scripts"))
import check_updates

SAMPLE = """
services:
  tuwunel:
    image: ghcr.io/matrix-construct/tuwunel:v2.1.1@sha256:9f6c4e472b63fb0be4c81ad346c32cd596adc9a4370e7b455a7d4c481d869c42
  relay:
    image: python:3.13-alpine@sha256:2dafa4c95926379dcc636436837cce19e084c7c42cf65f141e011529febca06e
  bridge:
    image: dock.mau.dev/mautrix/gmessages:9c9295b99c3d9335878292286f6d8a11db81f003-amd64@sha256:bc0fe88638d124772cac967dcb18c295d4dfbc76bc770e592299652c5e2e238a
"""


class ParsePinsTests(unittest.TestCase):
    def test_pins_from_compose(self):
        pins = check_updates.parse_pins(SAMPLE)
        self.assertEqual(pins["bridge"]["commit"], "9c9295b99c3d9335878292286f6d8a11db81f003")
        self.assertEqual(
            pins["bridge"]["digest"],
            "sha256:bc0fe88638d124772cac967dcb18c295d4dfbc76bc770e592299652c5e2e238a",
        )
        self.assertEqual(pins["tuwunel"]["tag"], "v2.1.1")
        self.assertTrue(pins["tuwunel"]["digest"].startswith("sha256:9f6c4e47"))

    def test_repo_compose_matches_the_documented_pins(self):
        with open(os.path.join(ROOT, "docker-compose.yml"), encoding="utf-8") as handle:
            pins = check_updates.parse_pins(handle.read())
        self.assertEqual(pins["bridge"]["commit"], check_updates.PINNED_BRIDGE_COMMIT)
        self.assertEqual(pins["tuwunel"]["tag"], check_updates.PINNED_TUWUNEL_TAG)


if __name__ == "__main__":
    unittest.main(verbosity=2)
