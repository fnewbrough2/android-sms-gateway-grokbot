# Agent notes

## Commit authorship

Commit as `fnewbrough2 <fnewbrough2@users.noreply.github.com>`. Do not use a personal name or a personal email address.

## Secrets and personal data

Do not commit personal phone numbers, names, emails, passphrases, real webhook URLs, device IDs, or signing keystores. Tests and docs use synthetic values: hosts under RFC 2606 (`example.com`) and phone numbers in the `555-01xx` range. Keystores (`*.jks`, `*.keystore`) and real `.gbconfig` files are gitignored.

## Checks

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
python3 -m unittest discover -s tools -v
python3 -m unittest discover -s mcp/tests -v
python3 -m unittest discover -s companion/gmessages-bridge/tests -v
(cd companion/gmessages-bridge/worker && node --test logic.test.mjs)
ruff check tools mcp companion/gmessages-bridge
```

`pip install -r tools/requirements.txt` installs what the config-tool tests import. `pip install -e "./mcp[images]"` installs the MCP server and Pillow, which the MMS resize tests need. `ruff` is the lint gate and is not a runtime dependency.

## Product and schema invariants

- Cloud Server is on by default after a new install. Its login is on the Home tab. An update from a build that had it off leaves it off.
- Local Server is off by default. Turn it on in Settings > Advanced.
- `.gbconfig` files are version 1. `schemas/gbconfig.v1.schema.json` is the contract, including `bots`, optional `filters`, and optional `routes`. `GbConfigReader` and `tools/gbconfig_gen.py` both enforce it. `schemas/fixtures/` is the shared golden set.
- The default config directory on the phone is `Documents/GrokBot/`.
- Do not move or retag a published release. `v1.0.0` and `v1.1.0` stay on the commits they already point at.

## CI

`.github/workflows/android-ci.yml` runs the checks above, a gitleaks scan, and the 16 KB alignment check. A `v*` tag calls `.github/workflows/reusable-android-release.yml` to build, verify, and publish a signed release APK. Do not create that tag for a release that already exists.
