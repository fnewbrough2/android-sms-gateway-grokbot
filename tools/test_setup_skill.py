"""Runs the script in docs/GROKBOT_SETUP_SKILL.md the way a Grok Bot would."""

import json
import os
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import gbconfig_gen as gen

SKILL = (Path(__file__).parent.parent / "docs/GROKBOT_SETUP_SKILL.md").read_text("utf-8")
PASSPHRASE = "correct horse battery"
SECRET = "whk_very_secret"


def code_block(language):
    blocks = re.findall(rf"^```{language}\n(.*?)^```$", SKILL, re.DOTALL | re.MULTILINE)
    assert len(blocks) == 1, f"{len(blocks)} {language} blocks"
    return blocks[0]


SCRIPT = code_block("python")
ROUTES = json.loads(re.search(r"<<'JSON'\n(.*?)^JSON$", code_block("bash"), re.DOTALL | re.MULTILINE).group(1))


class SetupSkillTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)
        self.output = self.folder / "bots.gbconfig.enc"

    def run_script(self, routes, **env):
        env = {"GBCONFIG_PASSPHRASE": PASSPHRASE, "GBCONFIG_WEBHOOK_SECRET": SECRET, **env}
        return subprocess.run(
            [sys.executable, "-c", SCRIPT],
            check=False,
            input=json.dumps(routes),
            env={**os.environ, **env},
            cwd=self.folder,
            capture_output=True,
            text=True,
        )

    def read_config(self):
        return json.loads(gen.decrypt(json.loads(self.output.read_text("utf-8")), PASSPHRASE))

    def test_front_matter(self):
        self.assertRegex(SKILL, r"\A---\nname: [a-z-]+\ndescription: .+\n---\n")

    def test_the_app_accepts_the_file(self):
        result = self.run_script(ROUTES)

        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertRegex(result.stdout.strip(), "OK$")
        config = self.read_config()
        gen.validate(config)
        self.assertEqual([bot["prefix"] for bot in config["bots"]], ["atlas:", "hermes:"])
        self.assertEqual([bot["isDefault"] for bot in config["bots"]], [True, False])
        self.assertEqual({bot["secret"] for bot in config["bots"]}, {SECRET})

    def test_the_secrets_stay_out_of_files_and_output(self):
        result = self.run_script(ROUTES)

        self.assertEqual([path.name for path in self.folder.iterdir()], [self.output.name])
        for text in (self.output.read_text("utf-8"), result.stdout, result.stderr):
            self.assertNotIn(SECRET, text)
            self.assertNotIn(PASSPHRASE, text)

    def test_without_the_webhook_secret(self):
        result = self.run_script(ROUTES, GBCONFIG_WEBHOOK_SECRET="")

        self.assertIn("WITHOUT", result.stdout)
        config = self.read_config()
        gen.validate(config)
        self.assertFalse(any("secret" in bot for bot in config["bots"]))

    def test_refuses_bad_input(self):
        atlas, hermes = ROUTES["bots"]
        cases = {
            "12 characters": (ROUTES, {"GBCONFIG_PASSPHRASE": "too short"}),
            "own id and prefix": ({**ROUTES, "bots": [atlas, {**hermes, "prefix": "Atlas"}]}, {}),
            "Exactly one": ({**ROUTES, "bots": [hermes]}, {}),
            "https": ({**ROUTES, "webhookUrl": "http://example.com"}, {}),
        }
        for message, (routes, env) in cases.items():
            with self.subTest(message):
                result = self.run_script(routes, **env)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(message, result.stderr)
                self.assertFalse(self.output.exists())


if __name__ == "__main__":
    unittest.main()
