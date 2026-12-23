"""Run with: python3 -m unittest discover -s tools"""

import base64
import contextlib
import importlib.util
import io
import json
import os
import stat
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import gbconfig_gen as gen

# The Kotlin tests read the same files.
SHARED = Path(__file__).parent.parent / "app/src/test/resources/gbconfig"

CONFIG = {
    "version": 1,
    "bots": [
        {"id": "atlas", "name": "Atlas", "prefix": "atlas:", "webhookUrl": "https://example.com/d", "authMode": "bearer"},
        {"id": "juno", "name": "Juno", "prefix": "juno:", "webhookUrl": "https://example.com/l"},
    ],
    "filters": {"allowedSenders": [], "dropOtp": True, "dedupWindowSeconds": 30},
}
PASSPHRASE = "correct horse battery"


class SharedFilesTest(unittest.TestCase):
    def test_vectors(self):
        for vector in json.loads((SHARED / "vectors.json").read_text("utf-8")):
            with self.subTest(vector["name"]):
                envelope = vector["envelope"]
                plaintext = vector["plaintext"].encode("utf-8")
                self.assertEqual(gen.decrypt(envelope, vector["passphrase"]), plaintext)
                again = gen.encrypt(
                    plaintext,
                    vector["passphrase"],
                    salt=base64.b64decode(envelope["salt"]),
                    iv=base64.b64decode(envelope["iv"]),
                )
                self.assertEqual(again, envelope)
                gen.validate(json.loads(plaintext))

    def test_cases(self):
        cases = json.loads((SHARED / "cases.json").read_text("utf-8"))
        for case in cases["valid"]:
            with self.subTest(case["name"]):
                gen.validate(case["config"])
        for case in cases["invalid"]:
            with self.subTest(case["name"]), self.assertRaises(gen.ConfigError):
                gen.validate(case["config"])


class EncryptionTest(unittest.TestCase):
    def test_envelope(self):
        envelope = gen.encrypt(b"{}", PASSPHRASE)
        self.assertEqual(
            list(envelope),
            ["format", "version", "kdf", "iterations", "salt", "cipher", "iv", "ciphertext"],
        )
        self.assertEqual(envelope["iterations"], 600_000)
        self.assertEqual(len(base64.b64decode(envelope["salt"])), 16)
        self.assertEqual(len(base64.b64decode(envelope["iv"])), 12)
        self.assertEqual(len(base64.b64decode(envelope["ciphertext"])), 2 + 16)

    def test_salt_and_iv_are_never_reused(self):
        first, second = gen.encrypt(b"{}", PASSPHRASE), gen.encrypt(b"{}", PASSPHRASE)
        self.assertNotEqual(first["salt"], second["salt"])
        self.assertNotEqual(first["iv"], second["iv"])

    def test_wrong_passphrase_and_changed_file(self):
        envelope = gen.encrypt(b"{}", PASSPHRASE)
        with self.assertRaisesRegex(gen.ConfigError, "Wrong passphrase"):
            gen.decrypt(envelope, PASSPHRASE + "x")
        data = bytearray(base64.b64decode(envelope["ciphertext"]))
        data[0] ^= 1
        with self.assertRaisesRegex(gen.ConfigError, "Wrong passphrase"):
            gen.decrypt({**envelope, "ciphertext": base64.b64encode(data).decode()}, PASSPHRASE)

    def test_damaged_envelope(self):
        envelope = gen.encrypt(b"{}", PASSPHRASE)
        for change in ({"iterations": 1000}, {"kdf": "scrypt"}, {"salt": "AAAA"}, {"iv": "%"}, {"version": 2}):
            with self.subTest(change), self.assertRaises(gen.ConfigError):
                gen.decrypt({**envelope, **change}, PASSPHRASE)


class CommandTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)
        patch = mock.patch.dict(os.environ, {gen.PASSPHRASE_ENV: PASSPHRASE})
        patch.start()
        self.addCleanup(patch.stop)

    def file(self, name, data=None):
        path = self.folder / name
        if data is not None:
            path.write_text(json.dumps(data), "utf-8")
        return str(path)

    def run_tool(self, *args):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = gen.main(list(args))
        return code, out.getvalue(), err.getvalue()

    def test_plain_leaves_keys_out(self):
        bots = [{**CONFIG["bots"][0], "secret": "whk_atlas"}]
        source = self.file("bots.json", {**CONFIG, "bots": bots})
        output = self.file("bots.gbconfig.json")

        code, _, err = self.run_tool("plain", source, "-o", output)

        self.assertEqual(code, 0)
        self.assertIn("keys were left out", err)
        text = Path(output).read_text("utf-8")
        self.assertNotIn("whk_atlas", text)
        self.assertEqual(json.loads(text)["bots"], [CONFIG["bots"][0]])

    def test_encrypt_and_verify(self):
        source = self.file("bots.json", CONFIG)
        secrets = self.file("keys.json", {"atlas": "whk_atlas"})
        output = self.file("bots.gbconfig.enc")

        code, _, err = self.run_tool("encrypt", source, "--secrets", secrets, "-o", output)
        self.assertEqual(code, 0, err)
        self.assertIn("no key for Juno", err)
        text = Path(output).read_text("utf-8")
        self.assertNotIn("whk_atlas", text)
        self.assertNotIn("atlas", text)
        plain = json.loads(gen.decrypt(json.loads(text), PASSPHRASE))
        self.assertEqual(plain["bots"][0]["secret"], "whk_atlas")
        self.assertNotIn("secret", plain["bots"][1])
        if os.name == "posix":
            self.assertEqual(stat.S_IMODE(os.stat(output).st_mode), 0o600)

        code, out, _ = self.run_tool("verify", output)
        self.assertEqual(code, 0)
        self.assertIn("Atlas: atlas:, has a key", out)
        self.assertNotIn("whk_atlas", out)

        with mock.patch.dict(os.environ, {gen.PASSPHRASE_ENV: "something else"}):
            code, _, err = self.run_tool("verify", output)
        self.assertEqual(code, 1)
        self.assertIn("Wrong passphrase", err)

    def test_mistakes_are_reported_without_a_traceback(self):
        source = self.file("bots.json", CONFIG)
        output = self.file("out")
        unknown = self.file("keys.json", {"hermes": "whk_hermes"})
        code, _, err = self.run_tool("encrypt", source, "--secrets", unknown, "-o", output)
        self.assertEqual((code, "hermes" in err, "whk_hermes" in err), (1, True, False))

        with mock.patch.dict(os.environ, {gen.PASSPHRASE_ENV: "short"}):
            code, _, err = self.run_tool("encrypt", source, "-o", output)
        self.assertEqual((code, "at least 12" in err), (1, True))

        self.assertEqual(self.run_tool("plain", self.file("missing.json"), "-o", output)[0], 1)
        self.assertFalse(Path(output).exists())

    @unittest.skipUnless(importlib.util.find_spec("qrcode"), "qrcode is not installed")
    def test_qr(self):
        source = self.file("bots.json", CONFIG)
        image = self.file("bots.png")
        code, _, err = self.run_tool("encrypt", source, "-o", self.file("out"), "--qr", image)
        self.assertEqual(code, 0, err)
        self.assertTrue(Path(image).read_bytes().startswith(b"\x89PNG"))

    def test_qr_too_large(self):
        bots = [{**CONFIG["bots"][0], "id": f"bot{i}", "prefix": f"bot{i}:"} for i in range(40)]
        source = self.file("bots.json", {**CONFIG, "bots": bots})
        code, _, err = self.run_tool("plain", source, "-o", self.file("out"), "--qr", self.file("x.png"))
        self.assertEqual((code, "don't fit" in err), (1, True))

    def test_qr_without_the_package(self):
        source = self.file("bots.json", CONFIG)
        with mock.patch.dict(sys.modules, {"qrcode": None}):
            code, _, err = self.run_tool("plain", source, "-o", self.file("out"), "--qr", self.file("x.png"))
        self.assertEqual((code, "pip install" in err), (1, True))


class RoutesTest(unittest.TestCase):
    def test_optional_and_matching_numbers(self):
        gen.validate(CONFIG)
        with_routes = {
            **CONFIG,
            "routes": [
                {"type": "contact", "phone": "+15555550100", "label": "Ada", "bot": "atlas"},
                {"type": "group", "title": " Family ", "bot": "juno", "enabled": False},
            ],
        }
        gen.validate(with_routes)
        self.assertTrue(gen.phones_match("+15555550100", "555-555-0100"))
        self.assertTrue(gen.phones_match("15555550100", "(555) 555-0100"))
        self.assertFalse(gen.phones_match("+15555550100", "+15555550199"))

    def test_rejects_a_broken_route(self):
        broken = {
            **CONFIG,
            "routes": [{"type": "contact", "phone": "ada", "bot": "atlas"}],
        }
        with self.assertRaises(gen.ConfigError) as caught:
            gen.validate(broken)
        self.assertIn("phone must contain a digit", str(caught.exception))

        unknown = {**CONFIG, "routes": [{"type": "group", "title": "Family", "bot": "nobody"}]}
        with self.assertRaises(gen.ConfigError):
            gen.validate(unknown)


if __name__ == "__main__":
    unittest.main()
