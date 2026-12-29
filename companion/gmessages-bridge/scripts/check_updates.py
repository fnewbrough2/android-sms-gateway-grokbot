#!/usr/bin/env python3
"""Compare the pinned bridge and homeserver with upstream. Does not upgrade anything.

Reads the image lines in docker-compose.yml and asks GitHub what mautrix-gmessages
main and the latest tuwunel release are. A difference is printed. Nothing is pulled
or rewritten.

    python3 scripts/check_updates.py
"""
import json
import os
import re
import sys
import urllib.error
import urllib.request

# These match docker-compose.yml. The test checks that the file still agrees.
PINNED_BRIDGE_COMMIT = "9c9295b99c3d9335878292286f6d8a11db81f003"
PINNED_TUWUNEL_TAG = "v2.1.1"

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
COMPOSE = os.path.join(ROOT, "docker-compose.yml")
BRIDGE_IMAGE = re.compile(
    r"dock\.mau\.dev/mautrix/gmessages:([0-9a-f]{7,64})-amd64@sha256:([0-9a-f]{64})"
)
TUWUNEL_IMAGE = re.compile(
    r"ghcr\.io/matrix-construct/tuwunel:(v[0-9][^@\s]*)@sha256:([0-9a-f]{64})"
)


def parse_pins(compose_text):
    images = re.findall(r"^\s*image:\s*(\S+)\s*$", compose_text, re.MULTILINE)
    bridge = next((img for img in images if "mautrix/gmessages:" in img), "")
    tuwunel = next((img for img in images if "matrix-construct/tuwunel:" in img), "")
    bridge_match = BRIDGE_IMAGE.search(bridge)
    tuwunel_match = TUWUNEL_IMAGE.search(tuwunel)
    if not bridge_match or not tuwunel_match:
        raise ValueError("docker-compose.yml is missing a pinned bridge or tuwunel image")
    return {
        "bridge": {"commit": bridge_match.group(1), "digest": "sha256:" + bridge_match.group(2), "ref": bridge},
        "tuwunel": {"tag": tuwunel_match.group(1), "digest": "sha256:" + tuwunel_match.group(2), "ref": tuwunel},
    }


def github_json(path):
    headers = {
        "Accept": "application/vnd.github+json",
        "User-Agent": "gmessages-bridge-check-updates",
    }
    token = os.environ.get("GITHUB_TOKEN")
    if token:
        headers["Authorization"] = "Bearer " + token
    req = urllib.request.Request("https://api.github.com" + path, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as err:
        if err.code == 404:
            return None
        detail = err.read().decode("utf-8", "replace")[:200]
        raise RuntimeError(f"GitHub HTTP {err.code} for {path} ({detail})") from err


def bridge_report(pins):
    commit = pins["bridge"]["commit"]
    lines = [
        "mautrix-gmessages",
        f"  pinned commit: {commit}",
        "  pinned digest: {}".format(pins["bridge"]["digest"]),
    ]
    main = github_json("/repos/mautrix/gmessages/commits/main")
    main_sha = (main or {}).get("sha") or ""
    if not main_sha:
        lines.append("  upstream main: unavailable")
    elif main_sha == commit:
        lines.append(f"  upstream main: {main_sha} (in sync)")
    else:
        compared = github_json(f"/repos/mautrix/gmessages/compare/{commit}...main")
        ahead = (compared or {}).get("ahead_by")
        if ahead is None:
            lines.append(f"  upstream main: {main_sha} (different from the pin)")
        else:
            lines.append(f"  upstream main: {main_sha} ({ahead} commits ahead of the pin)")
    release = github_json("/repos/mautrix/gmessages/releases/latest")
    if release and release.get("tag_name"):
        lines.append("  latest release: {}".format(release["tag_name"]))
    else:
        lines.append("  latest release: none published")
    lines.append("  upstream: https://github.com/mautrix/gmessages")
    return lines


def tuwunel_report(pins):
    tag = pins["tuwunel"]["tag"]
    lines = [
        "tuwunel",
        f"  pinned tag:    {tag}",
        "  pinned digest: {}".format(pins["tuwunel"]["digest"]),
    ]
    release = github_json("/repos/matrix-construct/tuwunel/releases/latest")
    latest = (release or {}).get("tag_name") or ""
    if not latest:
        lines.append("  latest release: unavailable")
    elif latest == tag:
        lines.append(f"  latest release: {latest} (in sync)")
    else:
        lines.append(f"  latest release: {latest} (different from the pin)")
    lines.append("  upstream: https://github.com/matrix-construct/tuwunel")
    lines.append(f"  example config: https://github.com/matrix-construct/tuwunel/blob/{tag}/tuwunel-example.toml")
    return lines


def main():
    with open(COMPOSE, encoding="utf-8") as handle:
        pins = parse_pins(handle.read())
    if pins["bridge"]["commit"] != PINNED_BRIDGE_COMMIT or pins["tuwunel"]["tag"] != PINNED_TUWUNEL_TAG:
        print("docker-compose.yml pins do not match scripts/check_updates.py constants", file=sys.stderr)
        return 1
    try:
        lines = bridge_report(pins) + [""] + tuwunel_report(pins)
    except (urllib.error.URLError, RuntimeError, TimeoutError) as err:
        print(f"could not reach GitHub: {err}", file=sys.stderr)
        return 1
    lines += ["", "No upgrade was applied. Change the image line in docker-compose.yml on purpose, then restart."]
    print("\n".join(lines))
    return 0


if __name__ == "__main__":
    sys.exit(main())
