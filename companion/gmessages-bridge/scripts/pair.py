#!/usr/bin/env python3
"""Fallback cookie pairing for the Google Messages bridge.

Prefer mautrix-manager (see the README). Google removed QR pairing, so this fallback
is: sign in with a personal Google account in a private Firefox window, copy the
messages.google.com/web/config request as cURL (bash), save that text to a file, and
pass the file here. The bridge then shows an emoji. Tap the same emoji in Messages
on the phone.

    python3 scripts/pair.py data/pairing/cookies.txt
    python3 scripts/pair.py --status
    python3 scripts/pair.py --logout

This talks to Google's private Messages for Web API, which is not a published API.
Cookie values are never printed. The cookie file is overwritten and deleted after a
successful submit. Progress is written to data/pairing/status.json without cookies.
"""
import json
import os
import re
import shlex
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

import yaml

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WANTED = ["SID", "HSID", "SSID", "OSID", "APISID", "SAPISID", "__Secure-1PSIDTS"]
REQUIRED = ["SID", "HSID", "SSID", "OSID", "APISID", "SAPISID"]
STATUS = os.path.join(ROOT, "data", "pairing", "status.json")


def config():
    with open(os.path.join(ROOT, "data", "bridge", "config.yaml"), encoding="utf-8") as handle:
        return yaml.safe_load(handle)


def owner_and_secret():
    loaded = config()
    admins = [mxid for mxid, role in (loaded["bridge"]["permissions"] or {}).items() if role == "admin"]
    if len(admins) != 1:
        raise SystemExit("bridge config must have exactly one admin user; run scripts/configure.py")
    return admins[0], loaded["provisioning"]["shared_secret"]


def call(method, path, body=None, timeout=60):
    user, secret = owner_and_secret()
    base = "http://127.0.0.1:{}/_matrix/provision/v3".format(os.environ.get("BRIDGE_PORT", "29336"))
    sep = "&" if "?" in path else "?"
    url = base + path + sep + "user_id=" + urllib.parse.quote(user, safe="")
    data = json.dumps(body).encode() if body is not None else (b"{}" if method == "POST" else None)
    req = urllib.request.Request(url, data=data, method=method, headers={
        "Authorization": "Bearer " + secret,
        "Content-Type": "application/json",
    })
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read() or b"{}")
    except urllib.error.HTTPError as err:
        try:
            payload = json.loads(err.read())
        except (json.JSONDecodeError, ValueError):
            payload = {}
        code = payload.get("errcode", "")
        message = payload.get("error", "")
        raise SystemExit(f"bridge said HTTP {err.code}: {code} {message}") from err


def note(state, **extra):
    os.makedirs(os.path.dirname(STATUS), exist_ok=True)
    extra.update(state=state, at=time.strftime("%Y-%m-%d %H:%M:%S %Z"))
    with open(STATUS, "w", encoding="utf-8") as handle:
        json.dump(extra, handle, ensure_ascii=False, indent=1)


def parse_cookies(text):
    text = text.strip()
    if text.startswith(("{", "[")):
        obj = json.loads(text)
        if isinstance(obj, list):
            obj = {item["name"]: item["value"] for item in obj if "name" in item and "value" in item}
        return {key: str(value) for key, value in obj.items()}
    raw = None
    try:
        tokens = shlex.split(text.replace("\\\n", " "))
    except ValueError:
        tokens = []
    for index, token in enumerate(tokens):
        if token in ("-b", "--cookie") and index + 1 < len(tokens):
            raw = tokens[index + 1]
        elif token in ("-H", "--header") and index + 1 < len(tokens) and tokens[index + 1].lower().startswith("cookie:"):
            raw = tokens[index + 1].split(":", 1)[1]
    if raw is None:
        match = re.search(r"cookie:\s*([^'\"\n]+)", text, re.IGNORECASE)
        raw = match.group(1) if match else text
    out = {}
    for part in raw.split(";"):
        if "=" in part:
            key, value = part.strip().split("=", 1)
            out[key.strip()] = value.strip()
    return out


def shred(path):
    try:
        size = os.path.getsize(path)
        with open(path, "r+b") as handle:
            handle.write(os.urandom(size))
            handle.flush()
            os.fsync(handle.fileno())
        os.remove(path)
        print("cookie file shredded")
    except OSError as err:
        print(f"could not shred the cookie file ({err}); delete it by hand")


def status():
    who = call("GET", "/whoami")
    logins = who.get("logins") or []
    if not logins:
        print("No Google login yet. The bridge is waiting to be paired.")
    for login in logins:
        state = login.get("state") or {}
        print("login {}: {} {}".format(login.get("id"), state.get("state_event"), state.get("error") or ""))
    return who


def logout():
    for login in call("GET", "/whoami").get("logins") or []:
        call("POST", "/logout/" + urllib.parse.quote(login["id"], safe=""))
        print("logged out", login["id"])


def pair(path):
    print(
        "This step uses Google's private Messages for Web API. "
        "It is not a published API and can stop working, or invalidate the session, without notice. "
        "Use a personal Google account."
    )
    with open(path, encoding="utf-8") as handle:
        cookies = parse_cookies(handle.read())
    picked = {key: cookies[key] for key in WANTED if key in cookies}
    missing = [key for key in REQUIRED if key not in picked]
    print("cookie names found:", ", ".join(sorted(picked)) or "none")
    if missing:
        raise SystemExit(
            "missing required cookies: {}. Copy the /web/config request again as cURL (bash) "
            "from a private Firefox window.".format(", ".join(missing))
        )
    if call("GET", "/whoami").get("logins"):
        print("a login already exists; this replaces it")
    step = call("POST", "/login/start/google")
    login_id = step["login_id"]
    if step.get("type") != "cookies":
        raise SystemExit("unexpected first step {}".format(step.get("step_id")))
    note("submitting-cookies")
    step = call("POST", "/login/step/{}/{}/cookies".format(login_id, step["step_id"]), picked, timeout=120)
    shred(path)
    if step.get("step_id") == "fi.mau.gmessages.botguard":
        call("POST", "/login/cancel/" + login_id)
        note("botguard-required")
        raise SystemExit(
            "Google asked for a BotGuard check. Cookie pairing cannot do that. "
            "Use mautrix-manager instead (see the README)."
        )
    if step.get("type") == "display_and_wait":
        display = step.get("display_and_wait") or {}
        emoji = display.get("data", "")
        image = display.get("image_url", "")
        note("waiting-for-emoji-tap", emoji=emoji)
        print(f"\nOn the phone, Google Messages is asking to confirm pairing. Tap this emoji: {emoji}\n")
        if image:
            print("emoji image:", image)
        print("waiting up to 5 minutes for the tap...")
        step = call("POST", "/login/step/{}/{}/display_and_wait".format(login_id, step["step_id"]), timeout=330)
    if step.get("type") == "complete":
        note("paired")
        print("PAIRED.", step.get("instructions") or "")
    else:
        note("unexpected-step", step=step.get("step_id"))
        print("unexpected step:", step.get("step_id"), step.get("instructions"))


if __name__ == "__main__":
    args = sys.argv[1:]
    if not args or args[0] in ("-h", "--help"):
        print(__doc__)
        sys.exit(0)
    if args[0] == "--status":
        status()
    elif args[0] == "--logout":
        logout()
    else:
        pair(args[0])
