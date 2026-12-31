#!/usr/bin/env python3
"""Make Grok Bot config files for SMS Gateway (Grok Bot).

    gbconfig_gen.py plain   bots.json -o bots.gbconfig.json
    gbconfig_gen.py encrypt bots.json --secrets keys.json -o bots.gbconfig.enc --qr bots.png
    gbconfig_gen.py verify  bots.gbconfig.enc

bots.json is a config as the app reads it:

    {
      "version": 1,
      "bots": [
        {"id": "atlas", "name": "Atlas", "prefix": "atlas:", "authMode": "bearer",
         "webhookUrl": "https://...", "enabled": true, "isDefault": false}
      ],
      "filters": {"allowedSenders": [], "dropOtp": true, "dedupWindowSeconds": 30},
      "routes": [
        {"type": "contact", "phone": "+15555550100", "label": "Ada", "bot": "atlas"},
        {"type": "group", "title": "Family", "conversationKey": "conv-family", "bot": "atlas"}
      ]
    }

`routes` is optional. A file without it imports exactly as before.
`replyRelay` is optional. A file without it imports exactly as before. It is
`{"url": "https://...", "secret": "..."}`. The app keeps the secret in the keystore.
`filters` is optional. A file without it imports exactly as before. Inside `filters`,
`rules`, `unmatchedPolicy` and `ignoreSelfEcho` are optional too.
A bot can have a picture in `avatar`, a data URI such as "data:image/webp;base64,...".
A bot can have a spoken introduction in `voiceIntro`, "data:audio/ogg;base64,..." or
"data:audio/mpeg;base64,...". A clip that is too large or not that audio is left out.

keys.json maps bot ids to webhook keys: {"atlas": "whk_..."}

`plain` never writes keys. `encrypt` needs the cryptography package, --qr the qrcode package:
pip install -r tools/requirements.txt
"""

import argparse
import base64
import getpass
import json
import os
import re
import sys
from pathlib import Path
from urllib.parse import urlsplit

VERSION = 1
FORMAT = "gbconfig-enc"
KDF = "PBKDF2WithHmacSHA256"
CIPHER = "AES/GCM/NoPadding"
ITERATIONS = 600_000
SALT_BYTES = 16
IV_BYTES = 12
TAG_BYTES = 16

# The app has the same limits, see GbConfigReader.kt and GbConfigEnvelope.kt.
MAX_BYTES = 4 * 1024 * 1024
# Before version 1.5.0 the app refused anything larger.
OLD_MAX_BYTES = 256 * 1024
# Version 1.5.0 raised the limit to 2 MB. 1.6.0 raises it to 4 MB.
V15_MAX_BYTES = 2 * 1024 * 1024
MAX_BOTS = 50
MAX_ROUTES = 200
MAX_FILTER_RULES = 200
ROUTE_TYPES = ("contact", "group")
FILTER_ACTIONS = ("block", "allow")
FILTER_MATCHES = ("sender", "keyword", "prefix")
UNMATCHED_POLICIES = ("route_to_default_bot", "drop_unmatched")
FILTER_VALUE_MAX = 200
FILTER_LABEL_MAX = 80
ITERATIONS_RANGE = (100_000, 2_000_000)
DEDUP_WINDOW_RANGE = (10, 600)
AUTH_MODES = ("hmac-sha256", "bearer", "legacy-smsgate")
BOT_FLAGS = ("autoReplyEnabled", "includeRecent")
BOT_NUMBERS = {
    "maxDeliveriesPerHour": (0, 3600),
    "coalesceWindowSeconds": (0, 60),
    "maxBodyBytes": (16 * 1024, 50 * 1024 * 1024),
}
BOT_LISTS = ("senders", "keywords", "morePrefixes")
AVATAR_MAX_BYTES = 64 * 1024
AVATAR_TYPES = {
    "webp": lambda data: data[:4] == b"RIFF" and data[8:12] == b"WEBP",
    "jpeg": lambda data: data.startswith(b"\xff\xd8\xff"),
    "png": lambda data: data.startswith(b"\x89PNG\r\n\x1a\n"),
}
VOICE_MAX_BYTES = 64 * 1024
VOICE_TYPES = {
    "ogg": lambda data: data.startswith(b"OggS"),
    "mpeg": lambda data: data.startswith(b"ID3") or (len(data) >= 2 and data[0] == 0xFF and data[1] & 0xE0 == 0xE0),
}
BOT_EVENTS = (
    "sms:received",
    "mms:downloaded",
    "mms:received",
    "message:sent",
    "message:delivered",
    "message:failed",
    "message:cancelled",
    "sms:sent",
    "sms:delivered",
    "sms:failed",
    "sms:cancelled",
    "sms:data-received",
    "system:ping",
    "app:started",
)
# The same outgoing state under the older name and the new name.
EVENT_PAIRS = (
    ("sms:sent", "message:sent"),
    ("sms:delivered", "message:delivered"),
    ("sms:failed", "message:failed"),
    ("sms:cancelled", "message:cancelled"),
)
# The same words as the checkboxes in the bot editor.
EVENT_TITLES = {
    "sms:received": "SMS and RCS received",
    "mms:downloaded": "MMS received, with attachments",
    "mms:received": "MMS announced, before its download",
    "message:sent": "Message sent",
    "message:delivered": "Message delivered",
    "message:failed": "Message failed, with the reason",
    "message:cancelled": "Message cancelled",
    "sms:sent": "SMS sent (older name)",
    "sms:delivered": "SMS delivered (older name)",
    "sms:failed": "SMS failed, with the reason (older name)",
    "sms:cancelled": "SMS cancelled (older name)",
    "sms:data-received": "Data SMS received",
    "system:ping": "Heartbeat",
    "app:started": "Gateway started",
}
STATE_WORDS = {
    "message:sent": "sent",
    "message:delivered": "delivered",
    "message:failed": "failed",
    "message:cancelled": "cancelled",
}
FILTER_LISTS = ("allowedSenders", "blockedSenders", "blockedKeywords", "requiredPrefixes", "requiredKeywords")
FILTER_FLAGS = ("dropShortCodes", "dropOtp", "ignoreSelfEcho")

MIN_PASSPHRASE = 12
PASSPHRASE_ENV = "GBCONFIG_PASSPHRASE"

# A QR code holds 2,953 bytes, but phones have trouble with a full one.
QR_MAX_BYTES = 2_953
QR_EASY_BYTES = 1_500


class ConfigError(Exception):
    """A problem with the input. The message never contains a key."""


# Checks


def event_choices():
    """Recommended names first, then the four older outgoing names."""
    recommended = (
        "sms:received",
        "mms:downloaded",
        "mms:received",
        "message:sent",
        "message:delivered",
        "message:failed",
        "message:cancelled",
        "sms:data-received",
        "system:ping",
        "app:started",
    )
    older = ("sms:sent", "sms:delivered", "sms:failed", "sms:cancelled")
    return (
        " · ".join(EVENT_TITLES[name] for name in recommended)
        + ". Older: "
        + " · ".join(EVENT_TITLES[name].split(" (")[0] for name in older)
    )


def _bot_label(bot, path):
    """The name a person gave the bot, so a note is not a field path."""
    return bot.get("name") or bot.get("id") or bot.get("prefix") or path.rstrip(".") or "This bot"


def duplicate_event_notes(config):
    """Notes for a bot that listens to both names of one outgoing state.

    The file is still valid. The bot gets two notifications, and the person who
    received the text does not.
    """
    notes = []
    for index, bot in enumerate(config.get("bots") or []):
        if not isinstance(bot, dict):
            continue
        events = _texts(bot, "events", f"bots[{index}].") or []
        name = _bot_label(bot, f"bots[{index}]")
        chosen = set(events)
        for legacy, modern in EVENT_PAIRS:
            if legacy in chosen and modern in chosen:
                notes.append(
                    f"Note: {name} gets two notifications when a message is {STATE_WORDS[modern]}, "
                    f"from {EVENT_TITLES[modern]} and {EVENT_TITLES[legacy]}. "
                    "Keep one of those. The person who received the text is not notified twice."
                )
        modern = [event for event in events if event.startswith("message:")]
        if modern:
            notes.append(
                f"Note: {name} uses {' · '.join(EVENT_TITLES[event] for event in modern)}. "
                "This file imports fine here. "
                "That only matters if the file goes back to a phone with version 1.7, "
                "which will refuse those names."
            )
    return notes


def validate(config):
    """Raise ConfigError for everything that the app would refuse."""
    if not isinstance(config, dict):
        raise ConfigError("The config must be a JSON object")
    version = _int(config, "version", "")
    if version != VERSION:
        raise ConfigError(f"version must be {VERSION}")

    bots = _typed(config, "bots", "", list, "a list") or []
    if len(bots) > MAX_BOTS:
        raise ConfigError(f"The config has more than {MAX_BOTS} bots")
    for index, bot in enumerate(bots):
        _validate_bot(bot, f"bots[{index}]")

    filters = _typed(config, "filters", "", dict, "an object")
    if filters is not None:
        _validate_filters(filters)
    if not bots and filters is None:
        raise ConfigError("The config contains no bots and no filters")

    routes = config.get("routes", None)
    if routes is not None:
        _validate_routes(routes, bots)

    if "replyRelay" in config and config.get("replyRelay") is not None:
        _validate_reply_relay(config["replyRelay"])

    _require_unique([bot["id"].strip() for bot in bots if bot.get("id")], "id")
    _require_unique([normalize_prefix(bot["prefix"]) for bot in bots if bot.get("prefix")], "prefix")
    if sum(bot.get("isDefault") is True for bot in bots) > 1:
        raise ConfigError("Only one bot can have isDefault")
    for note in duplicate_event_notes(config):
        print(note, file=sys.stderr)


def normalize_prefix(prefix):
    return prefix.strip().rstrip(":").rstrip().lower()


def phone_key(value):
    """Same key the app uses: digits only, and a leading 1 dropped from an 11-digit number."""
    digits = re.sub(r"\D", "", value or "")
    if len(digits) == 11 and digits.startswith("1"):
        return digits[1:]
    return digits


def phones_match(left, right):
    a = re.sub(r"\D", "", left or "")
    b = re.sub(r"\D", "", right or "")
    if not a or not b:
        return False
    if a == b or phone_key(left) == phone_key(right):
        return True
    return len(a) >= 10 and len(b) >= 10 and a[-10:] == b[-10:]


def _validate_routes(routes, bots):
    if not isinstance(routes, list):
        raise ConfigError("routes must be a list")
    if len(routes) > MAX_ROUTES:
        raise ConfigError(f"The config has more than {MAX_ROUTES} routes")
    ids = {bot.get("id") for bot in bots if bot.get("id")}
    seen = []
    for index, route in enumerate(routes):
        path = f"routes[{index}]."
        if not isinstance(route, dict):
            raise ConfigError(f"routes[{index}] must be an object")
        kind = _text(route, "type", path)
        if kind not in ROUTE_TYPES:
            raise ConfigError(f"{path}type must be contact or group")
        bot = _text(route, "bot", path)
        if not bot:
            raise ConfigError(f"{path}bot is missing")
        if bot not in ids:
            raise ConfigError(f"{path}bot is not a bot in this config")
        phone = _text(route, "phone", path)
        title = _text(route, "title", path)
        key = _text(route, "conversationKey", path)
        _text(route, "label", path)
        _typed(route, "enabled", path, bool, "true or false")
        if kind == "contact" and not phone_key(phone):
            raise ConfigError(f"{path}phone must contain a digit")
        if kind == "group" and not title and not key:
            raise ConfigError(f"{path}title or conversationKey is missing")
        for earlier in seen:
            same = earlier["type"] == kind and (
                phones_match(earlier.get("phone"), phone)
                if kind == "contact"
                else (earlier.get("title") or "").strip().lower() == (title or "").strip().lower()
                and (earlier.get("conversationKey") or "").strip() == (key or "").strip()
            )
            if same:
                raise ConfigError(f"routes[{index}] repeats an earlier route")
        seen.append(route)


def _validate_bot(bot, path):
    if not isinstance(bot, dict):
        raise ConfigError(f"{path} must be an object")
    path += "."

    bot_id = _text(bot, "id", path)
    if bot_id and not re.fullmatch(r"[A-Za-z0-9._-]{1,64}", bot_id):
        raise ConfigError(f"{path}id can have up to 64 letters, digits, dots, dashes and underscores")
    prefix = _text(bot, "prefix", path)
    if prefix and not normalize_prefix(prefix):
        raise ConfigError(f"{path}prefix needs a word before the colon")
    if not bot_id and not prefix:
        raise ConfigError(f"{path}id is missing")

    _text(bot, "name", path)
    url = _text(bot, "webhookUrl", path)
    if not url:
        raise ConfigError(f"{path}webhookUrl is missing")
    if not _is_valid_url(url):
        raise ConfigError(f"{path}webhookUrl must start with https://")
    if _text(bot, "authMode", path) not in (None, *AUTH_MODES):
        raise ConfigError(f"{path}authMode must be hmac-sha256, bearer or legacy-smsgate")
    _typed(bot, "enabled", path, bool, "true or false")
    _typed(bot, "isDefault", path, bool, "true or false")

    secret = _text(bot, "secret", path)
    if secret and not re.fullmatch(r"[!-~]+", secret):
        raise ConfigError(f"{path}secret can only have printable ASCII characters without spaces")
    for name in BOT_FLAGS:
        _typed(bot, name, path, bool, "true or false")
    for name, limits in BOT_NUMBERS.items():
        _int_in(bot, name, path, limits)
    for name in BOT_LISTS:
        _texts(bot, name, path)
    events = _texts(bot, "events", path) or []
    bad = next((event for event in events if event and event not in BOT_EVENTS), None)
    if bad:
        raise ConfigError(
            f"{_bot_label(bot, path)} has {bad}, which a bot can't get. "
            f"Use one of: {event_choices()}."
        )
    _validate_avatar(_text(bot, "avatar", path), path)
    # A bad introduction is left out. It does not refuse the bot.
    voice_intro(_text(bot, "voiceIntro", path))


def voice_intro(value):
    """The mime type and bytes of a usable introduction, or None when it should be left out.

    An empty text removes the introduction on the phone. Anything that is not Ogg or MPEG, or is
    larger than 64 KB, is ignored and the bot is still imported.
    """
    if not value:
        return None
    header = re.match(r"data:audio/(ogg|mpeg);base64,", value)
    if header is None:
        return None
    encoded = value[header.end() :]
    if len(encoded) > (VOICE_MAX_BYTES + 2) // 3 * 4 or len(encoded) % 4:
        return None
    try:
        data = base64.b64decode(encoded, validate=True)
    except ValueError:
        return None
    if len(data) > VOICE_MAX_BYTES or not VOICE_TYPES[header.group(1)](data):
        return None
    return ("audio/ogg" if header.group(1) == "ogg" else "audio/mpeg"), data


def _validate_avatar(avatar, path):
    """An empty text is fine, it removes the picture on the phone."""
    if not avatar:
        return
    header = re.match(r"data:image/(webp|jpeg|png);base64,", avatar)
    if header is None:
        raise ConfigError(f"{path}avatar must be a data URI with a WebP, JPEG or PNG image in base64")
    encoded = avatar[header.end() :]
    if len(encoded) > (AVATAR_MAX_BYTES + 2) // 3 * 4:
        raise ConfigError(f"{path}avatar is larger than {AVATAR_MAX_BYTES // 1024} KB")
    try:
        data = base64.b64decode(encoded, validate=True)
    except ValueError:
        raise ConfigError(f"{path}avatar is not valid base64") from None
    if len(data) > AVATAR_MAX_BYTES:
        raise ConfigError(f"{path}avatar is larger than {AVATAR_MAX_BYTES // 1024} KB")
    if not AVATAR_TYPES[header.group(1)](data):
        raise ConfigError(f"{path}avatar is not a {header.group(1)} image")


def _looks_like_phone(value):
    compact = re.sub(r"[\s().-]", "", value or "")
    return bool(compact) and re.fullmatch(r"\+?\d+", compact) is not None


def _filter_rule_key(rule):
    action = (rule.get("action") or "")
    match = (rule.get("match") or "")
    value = (rule.get("value") or "")
    if not isinstance(action, str) or not isinstance(match, str) or not isinstance(value, str):
        return (action, match, value)
    value = value.strip()
    if match.strip() == "sender" and _looks_like_phone(value):
        identity = phone_key(value)
    else:
        identity = value.casefold()
    return (action.strip(), match.strip(), identity)


def _validate_reply_relay(relay):
    if not isinstance(relay, dict):
        raise ConfigError("replyRelay must be an object")
    unknown = set(relay) - {"url", "secret"}
    if unknown:
        raise ConfigError("replyRelay has an unknown field")
    url = _text(relay, "url", "replyRelay.")
    if not url:
        raise ConfigError("replyRelay.url is missing")
    if not _is_valid_url(url):
        raise ConfigError("replyRelay.url must start with https://")
    secret = _text(relay, "secret", "replyRelay.")
    if secret is not None and secret != relay.get("secret"):
        # _text trims. A key must be stored exactly, so surrounding space is refused.
        raise ConfigError("replyRelay.secret must not have surrounding space")


def _validate_filters(filters):
    path = "filters."
    for name in FILTER_LISTS:
        _texts(filters, name, path)
    for name in FILTER_FLAGS:
        _typed(filters, name, path, bool, "true or false")
    _int_in(filters, "dedupWindowSeconds", path, DEDUP_WINDOW_RANGE)
    policy = _text(filters, "unmatchedPolicy", path)
    if policy not in (None, *UNMATCHED_POLICIES):
        raise ConfigError(f"{path}unmatchedPolicy must be route_to_default_bot or drop_unmatched")
    if "rules" in filters and filters.get("rules") is not None:
        _validate_filter_rules(filters["rules"])


def _validate_filter_rules(rules):
    if not isinstance(rules, list):
        raise ConfigError("filters.rules must be a list")
    if len(rules) > MAX_FILTER_RULES:
        raise ConfigError(f"The config has more than {MAX_FILTER_RULES} filter rules")
    seen = []
    for index, rule in enumerate(rules):
        path = f"filters.rules[{index}]."
        if not isinstance(rule, dict):
            raise ConfigError(f"filters.rules[{index}] must be an object")
        action = _text(rule, "action", path)
        if action not in FILTER_ACTIONS:
            raise ConfigError(f"{path}action must be block or allow")
        match = _text(rule, "match", path)
        if match not in FILTER_MATCHES:
            raise ConfigError(f"{path}match must be sender, keyword, or prefix")
        value = _text(rule, "value", path)
        if not value:
            raise ConfigError(f"{path}value is missing")
        if len(value) > FILTER_VALUE_MAX:
            raise ConfigError(f"{path}value is too long")
        label = _text(rule, "label", path)
        if label is not None and len(label) > FILTER_LABEL_MAX:
            raise ConfigError(f"{path}label is too long")
        _typed(rule, "enabled", path, bool, "true or false")
        key = _filter_rule_key(rule)
        if key in seen:
            raise ConfigError(f"filters.rules[{index}] repeats an earlier rule")
        seen.append(key)


def _is_valid_url(url):
    try:
        parts = urlsplit(url)
        _ = parts.port  # Raises ValueError when the port is not a number.
    except ValueError:
        return False
    if re.search(r"\s", url) or not parts.hostname:
        return False
    return parts.scheme == "https" or (parts.scheme == "http" and parts.hostname == "127.0.0.1")


def _typed(data, name, path, kind, description):
    value = data.get(name)
    if value is not None and not isinstance(value, kind):
        raise ConfigError(f"{path}{name} must be {description}")
    return value


def _text(data, name, path):
    value = _typed(data, name, path, str, "a text")
    if value is None:
        return None
    value = value.strip()
    if any(ord(char) < 32 or 127 <= ord(char) < 160 for char in value):
        raise ConfigError(f"{path}{name} must not contain line breaks")
    return value


def _texts(data, name, path):
    values = _typed(data, name, path, list, "a list") or []
    for index, value in enumerate(values):
        if value is None:
            raise ConfigError(f"{path}{name}[{index}] must be a text")
    return [_text({"": value}, "", f"{path}{name}[{index}]") for index, value in enumerate(values)]


def _int(data, name, path):
    value = data.get(name)
    if isinstance(value, float) and value.is_integer():
        value = int(value)
    # bool is a kind of int in Python.
    if value is not None and (isinstance(value, bool) or not isinstance(value, int)):
        raise ConfigError(f"{path}{name} must be a whole number")
    return value


def _int_in(data, name, path, limits):
    value = _int(data, name, path)
    low, high = limits
    if value is not None and not low <= value <= high:
        raise ConfigError(f"{path}{name} must be from {low} to {high}")


def _require_unique(values, field):
    for value in values:
        if values.count(value) > 1:
            raise ConfigError(f"Two bots have the {field} {value}")


# Content


def without_secrets(config):
    bots = [{key: value for key, value in bot.items() if key != "secret"} for bot in config.get("bots") or []]
    return {**config, "bots": bots}


def without_avatars(config):
    bots = [{key: value for key, value in bot.items() if key != "avatar"} for bot in config.get("bots") or []]
    return {**config, "bots": bots}


def without_voice_intros(config):
    bots = [{key: value for key, value in bot.items() if key != "voiceIntro"} for bot in config.get("bots") or []]
    return {**config, "bots": bots}


def with_secrets(config, secrets):
    """Add the keys of a {id: key} object to the bots."""
    if not isinstance(secrets, dict) or not all(isinstance(value, str) for value in secrets.values()):
        raise ConfigError("The secrets file must be an object of bot ids and keys")
    bots = config.get("bots") or []
    unknown = set(secrets) - {bot.get("id") for bot in bots}
    if unknown:
        raise ConfigError(f"The secrets file has keys for unknown bots: {', '.join(sorted(unknown))}")
    merged = [{**bot, "secret": secrets[bot["id"]]} if bot.get("id") in secrets else bot for bot in bots]
    return {**config, "bots": merged}


def dump(data, compact=False):
    if compact:
        # ASCII, because QR readers have to guess the encoding of anything else.
        return json.dumps(data, separators=(",", ":"), ensure_ascii=True)
    return json.dumps(data, indent=2, ensure_ascii=False) + "\n"


def parse(text):
    try:
        return json.loads(text)
    except ValueError as error:
        # The message has the position, not the content.
        raise ConfigError(f"Not valid JSON: {error}") from None


# Encryption


def _derive_key(passphrase, salt, iterations):
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.kdf.pbkdf2 import PBKDF2HMAC

    kdf = PBKDF2HMAC(algorithm=hashes.SHA256(), length=32, salt=salt, iterations=iterations)
    return kdf.derive(passphrase.encode("utf-8"))


def encrypt(plaintext, passphrase, salt=None, iv=None):
    """Encrypt bytes. Pass salt and iv only for test vectors, they must never repeat."""
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM

    salt = salt or os.urandom(SALT_BYTES)
    iv = iv or os.urandom(IV_BYTES)
    ciphertext = AESGCM(_derive_key(passphrase, salt, ITERATIONS)).encrypt(iv, plaintext, None)

    def encode(data):
        return base64.b64encode(data).decode("ascii")

    return {
        "format": FORMAT,
        "version": VERSION,
        "kdf": KDF,
        "iterations": ITERATIONS,
        "salt": encode(salt),
        "cipher": CIPHER,
        "iv": encode(iv),
        "ciphertext": encode(ciphertext),
    }


def encrypt_config(config, passphrase):
    return encrypt(dump(config, compact=True).encode("utf-8"), passphrase)


def decrypt(envelope, passphrase):
    from cryptography.exceptions import InvalidTag
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM

    expected = {"format": FORMAT, "version": VERSION, "kdf": KDF, "cipher": CIPHER}
    for name, value in expected.items():
        if envelope.get(name) != value:
            raise ConfigError(f"{name} must be {value}")
    iterations = _int(envelope, "iterations", "")
    if iterations is None or not ITERATIONS_RANGE[0] <= iterations <= ITERATIONS_RANGE[1]:
        raise ConfigError("iterations must be from {} to {}".format(*ITERATIONS_RANGE))

    def decode(name, is_valid_size):
        try:
            data = base64.b64decode(envelope[name], validate=True)
        except (KeyError, TypeError, ValueError):
            data = b""
        if not is_valid_size(len(data)):
            raise ConfigError(f"The file is damaged: {name}")
        return data

    salt = decode("salt", lambda size: size == SALT_BYTES)
    iv = decode("iv", lambda size: size == IV_BYTES)
    ciphertext = decode("ciphertext", lambda size: size > TAG_BYTES)
    try:
        return AESGCM(_derive_key(passphrase, salt, iterations)).decrypt(iv, ciphertext, None)
    except InvalidTag:
        raise ConfigError("Wrong passphrase, or the file is damaged") from None


# Files


def write_file(path, text):
    """Readable only for the owner, also when the file is already there."""
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    if hasattr(os, "fchmod"):
        os.fchmod(descriptor, 0o600)
    with open(descriptor, "w", encoding="utf-8", newline="\n") as file:
        file.write(text)


def write_config(path, text):
    size = len(text.encode("utf-8"))
    if size > MAX_BYTES:
        raise ConfigError("The config is too large for the app")
    if size > V15_MAX_BYTES:
        print("Note: app versions before 1.6.0 refuse files over 2 MB.", file=sys.stderr)
    elif size > OLD_MAX_BYTES:
        print("Note: app versions before 1.5.0 refuse files over 256 KB.", file=sys.stderr)
    write_file(path, text)


def for_qr(config):
    """The same config without pictures or spoken introductions. One of either is larger than a QR code."""
    bots = config.get("bots") or []
    has_pictures = any(bot.get("avatar") for bot in bots)
    has_voices = any(bot.get("voiceIntro") for bot in bots)
    if not has_pictures and not has_voices:
        return config
    if has_pictures:
        print("Note: the QR code has no pictures. The phone keeps the ones it has.", file=sys.stderr)
        config = without_avatars(config)
    if has_voices:
        print(
            "Note: the QR code has no spoken introductions. The phone keeps the ones it has.",
            file=sys.stderr,
        )
        config = without_voice_intros(config)
    return config


def write_qr(path, data):
    text = dump(data, compact=True)
    if len(text) > QR_MAX_BYTES:
        raise ConfigError(
            f"{len(text)} bytes don't fit into a QR code, which holds {QR_MAX_BYTES}. Import the file "
            "instead, or make one QR code for a few bots at a time."
        )
    try:
        import qrcode
    except ImportError:
        raise ConfigError("--qr needs the qrcode package: pip install -r tools/requirements.txt") from None

    code = qrcode.QRCode(error_correction=qrcode.constants.ERROR_CORRECT_L, box_size=8, border=4)
    code.add_data(text)
    code.make(fit=True)
    code.make_image().save(path)
    if len(text) > QR_EASY_BYTES:
        print(
            f"Note: this QR code is dense ({len(text)} bytes). Show it large on the screen.",
            file=sys.stderr,
        )


def read_passphrase(path, confirm):
    if path:
        passphrase = Path(path).read_text(encoding="utf-8").rstrip("\r\n")
    elif PASSPHRASE_ENV in os.environ:
        passphrase = os.environ[PASSPHRASE_ENV]
    else:
        passphrase = getpass.getpass("Passphrase: ")
        if confirm and getpass.getpass("Repeat it: ") != passphrase:
            raise ConfigError("The passphrases are different")
    if confirm and len(passphrase) < MIN_PASSPHRASE:
        raise ConfigError(f"The passphrase needs at least {MIN_PASSPHRASE} characters")
    return passphrase


def read_config(path):
    text = sys.stdin.read() if path == "-" else Path(path).read_text(encoding="utf-8-sig")
    return parse(text)


# Commands


def run_plain(args):
    config = read_config(args.config)
    validate(config)
    plain = without_secrets(config)
    if plain != config:
        print("Note: keys were left out. Use encrypt to include them.", file=sys.stderr)
    write_config(args.output, dump(plain))
    if args.qr:
        write_qr(args.qr, for_qr(plain))


def run_encrypt(args):
    config = read_config(args.config)
    if args.secrets:
        config = with_secrets(config, read_config(args.secrets))
    validate(config)
    missing = [bot.get("name") or bot.get("id") or bot["prefix"] for bot in config.get("bots") or [] if not bot.get("secret")]
    if missing:
        print(f"Note: no key for {', '.join(missing)}. The phone keeps the one it has.", file=sys.stderr)

    passphrase = read_passphrase(args.passphrase_file, confirm=True)
    envelope = encrypt_config(config, passphrase)
    write_config(args.output, dump(envelope))
    if args.qr:
        small = for_qr(config)
        write_qr(args.qr, envelope if small is config else encrypt_config(small, passphrase))


def run_verify(args):
    config = read_config(args.file)
    if isinstance(config, dict) and "format" in config:
        config = parse(decrypt(config, read_passphrase(args.passphrase_file, confirm=False)).decode("utf-8"))
    validate(config)
    for bot in config.get("bots") or []:
        key = "has a key" if bot.get("secret") else "no key"
        picture = ", picture" if bot.get("avatar") else ""
        voice = ", voice" if voice_intro(bot.get("voiceIntro")) else ""
        default = ", default" if bot.get("isDefault") else ""
        name = bot.get("name") or bot.get("id") or bot["prefix"]
        print(f"{name}: {bot.get('prefix') or 'no prefix'}, {key}{picture}{voice}{default}")
    print("OK")


def main(argv=None):
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    commands = parser.add_subparsers(required=True, metavar="command")

    def command(name, run, help_text):
        sub = commands.add_parser(name, help=help_text)
        sub.set_defaults(run=run)
        return sub

    def passphrase_option(sub):
        sub.add_argument(
            "--passphrase-file",
            help=f"file with the passphrase. Without it, {PASSPHRASE_ENV} or a prompt is used",
        )

    plain = command("plain", run_plain, "write a config without keys")
    encrypted = command("encrypt", run_encrypt, "write a config with keys, encrypted with a passphrase")
    for sub in (plain, encrypted):
        sub.add_argument("config", help="config as JSON, or - for standard input")
        sub.add_argument("-o", "--output", required=True, help="file to write")
        sub.add_argument("--qr", help="also write a QR code as PNG")
    encrypted.add_argument("--secrets", help="JSON file with bot ids and keys")
    passphrase_option(encrypted)

    verify = command("verify", run_verify, "check a file the way the app does")
    verify.add_argument("file")
    passphrase_option(verify)

    args = parser.parse_args(argv)
    try:
        args.run(args)
    except ConfigError as error:
        print(f"Error: {error}", file=sys.stderr)
        return 1
    except (OSError, UnicodeError) as error:
        print(f"Error: {error}", file=sys.stderr)
        return 1
    except ImportError as error:
        print(f"Error: {error}. Run: pip install -r tools/requirements.txt", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
