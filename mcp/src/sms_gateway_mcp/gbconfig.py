"""Read bots, routes, and filters from a plain .gbconfig file.

Validation uses the packaged copy of schemas/gbconfig.v1.schema.json.
Webhook URLs, secrets, pictures, and any field that is not named here are left out of the result.
"""

import json
import os
from collections.abc import Mapping
from pathlib import Path

from jsonschema import Draft202012Validator
from jsonschema.exceptions import SchemaError

from sms_gateway_mcp.errors import GatewayError
from sms_gateway_mcp.redact import redact

_MAX_BYTES = 4 * 1024 * 1024
_SCHEMA_PATH = Path(__file__).resolve().parent / "gbconfig.v1.schema.json"
_validator: Draft202012Validator | None = None

_BOT_TEXT = ("id", "name", "prefix")
_ROUTE_FIELDS = {
    "type": "type",
    "bot": "bot",
    "phone": "phone",
    "label": "label",
    "title": "title",
    "conversationKey": "conversation_key",
    "enabled": "enabled",
}
_FILTER_FIELDS = {
    "allowedSenders": "allowed_senders",
    "blockedSenders": "blocked_senders",
    "blockedKeywords": "blocked_keywords",
    "requiredPrefixes": "required_prefixes",
    "requiredKeywords": "required_keywords",
    "dropShortCodes": "drop_short_codes",
    "dropOtp": "drop_otp",
    "dedupWindowSeconds": "dedup_window_seconds",
    "unmatchedPolicy": "unmatched_policy",
    "ignoreSelfEcho": "ignore_self_echo",
}
_RULE_FIELDS = {"action": "action", "match": "match", "value": "value", "label": "label", "enabled": "enabled"}


def list_bots(env: Mapping[str, str] | None = None) -> dict:
    """Return the bots with id, name, prefix, and flags, and the routes and filters.

    The path comes from the environment only. A path chosen by a caller would tell it
    which files exist on this computer.
    """
    source = os.environ if env is None else env
    path = _resolve(source)
    data = _load(path)
    _validate(data)
    bots = data.get("bots") or []
    views = [_bot_view(bot) for bot in bots if isinstance(bot, dict)]
    result = {"ok": True, "bots": views, "routes": _routes_view(data), "filters": _filters_view(data)}
    return _scrub(result, _private_values(bots))


def _resolve(env: Mapping[str, str]) -> Path:
    chosen = str(env.get("SMS_GATEWAY_GBCONFIG_PATH", "")).strip()
    if not chosen:
        raise GatewayError("Set SMS_GATEWAY_GBCONFIG_PATH to a plain .gbconfig file.")
    return Path(chosen)


def _load(path: Path) -> dict:
    name = path.name or "config"
    if name.endswith(".gbconfig.enc") or path.suffix == ".enc":
        raise GatewayError("This file is encrypted. list_bots reads a plain .gbconfig JSON file.")
    if not path.exists():
        raise GatewayError(f"The config file {name} was not found.")
    if not path.is_file():
        raise GatewayError("The config path is not a file.")
    try:
        size = path.stat().st_size
    except OSError:
        raise GatewayError(f"The config file {name} could not be read.") from None
    if size > _MAX_BYTES:
        raise GatewayError("The config file is larger than 4 MB.")
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, UnicodeError, json.JSONDecodeError):
        raise GatewayError("The config file is not valid JSON.") from None
    if isinstance(data, dict) and data.get("format") == "gbconfig-enc":
        raise GatewayError("This file is encrypted. list_bots reads a plain .gbconfig JSON file.")
    if not isinstance(data, dict):
        raise GatewayError("The config does not match gbconfig v1.")
    return data


def _validate(data: dict) -> None:
    validator = _schema_validator()
    errors = sorted(validator.iter_errors(data), key=lambda err: [str(part) for part in err.absolute_path])
    if not errors:
        return
    refusal = _event_refusal(errors[0])
    if refusal:
        raise GatewayError(refusal)
    location = "/".join(str(part) for part in errors[0].absolute_path)
    if location:
        raise GatewayError(f"The config does not match gbconfig v1 at {location}.")
    raise GatewayError("The config does not match gbconfig v1.")


def _event_refusal(err) -> str | None:
    """Name a rejected event and the ones a bot can get. Other values stay out of the message."""
    if err.validator != "enum" or "events" not in err.absolute_path:
        return None
    bad = err.instance
    allowed = err.validator_value
    if not isinstance(bad, str) or not bad or len(bad) > 80 or not isinstance(allowed, list):
        return None
    return f"{bad} is not an event a bot can get. Use one of: {_event_choices(allowed)}."


_EVENT_LABELS = {
    "sms:received": "SMS and RCS received",
    "mms:downloaded": "MMS received, with attachments",
    "mms:received": "MMS announced, before its download",
    "message:sent": "Message sent",
    "message:delivered": "Message delivered",
    "message:failed": "Message failed, with the reason",
    "message:cancelled": "Message cancelled",
    "sms:sent": "SMS sent",
    "sms:delivered": "SMS delivered",
    "sms:failed": "SMS failed",
    "sms:cancelled": "SMS cancelled",
    "sms:data-received": "Data SMS received",
    "system:ping": "Heartbeat",
    "app:started": "Gateway started",
}
_RECOMMENDED_EVENTS = (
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
_OLDER_EVENTS = ("sms:sent", "sms:delivered", "sms:failed", "sms:cancelled")


def _event_choices(allowed: list) -> str:
    """Recommended names first, then the four older outgoing names."""
    known = {str(item) for item in allowed}
    recommended = [name for name in _RECOMMENDED_EVENTS if name in known]
    older = [name for name in _OLDER_EVENTS if name in known]
    rest = [str(item) for item in allowed if str(item) not in recommended and str(item) not in older]
    labels = [_EVENT_LABELS.get(name, name) for name in recommended + rest]
    text = " · ".join(labels)
    if older:
        text += ". Older: " + " · ".join(_EVENT_LABELS.get(name, name) for name in older)
    return text


def _schema_validator() -> Draft202012Validator:
    global _validator
    if _validator is not None:
        return _validator
    try:
        schema = json.loads(_SCHEMA_PATH.read_text(encoding="utf-8"))
        Draft202012Validator.check_schema(schema)
    except (OSError, UnicodeError, json.JSONDecodeError, SchemaError):
        raise GatewayError("The gbconfig schema in this package could not be loaded.") from None
    _validator = Draft202012Validator(schema)
    return _validator


def _bot_view(bot: dict) -> dict:
    view: dict = {}
    for key in _BOT_TEXT:
        value = bot.get(key)
        view[key] = value if isinstance(value, str) and value else None
    default = bot.get("isDefault")
    enabled = bot.get("enabled")
    view["is_default"] = default is True
    view["enabled"] = enabled if isinstance(enabled, bool) else None
    view["has_avatar"] = bool((bot.get("avatar") or "").strip())
    view["has_voice_intro"] = bool((bot.get("voiceIntro") or "").strip())
    return view


def _routes_view(data: dict) -> list[dict] | None:
    routes = data.get("routes")
    return None if routes is None else [_pick(route, _ROUTE_FIELDS) for route in routes]


def _filters_view(data: dict) -> dict | None:
    filters = data.get("filters")
    if filters is None:
        return None
    rules = filters.get("rules")
    view = _pick(filters, _FILTER_FIELDS)
    view["rules"] = None if rules is None else [_pick(rule, _RULE_FIELDS) for rule in rules]
    return view


def _pick(data: dict, fields: dict[str, str]) -> dict:
    return {view_name: data.get(name) for name, view_name in fields.items()}


def _private_values(bots: list) -> list[str]:
    """Keys and addresses, which could also have been pasted into a label or a name."""
    values = [bot.get(name) for bot in bots if isinstance(bot, dict) for name in ("secret", "webhookUrl")]
    return [value.strip() for value in values if isinstance(value, str) and value.strip()]


def _scrub(value: object, private: list[str]) -> object:
    if isinstance(value, str):
        return redact(value, private)
    if isinstance(value, list):
        return [_scrub(item, private) for item in value]
    if isinstance(value, dict):
        return {key: _scrub(item, private) for key, item in value.items()}
    return value
