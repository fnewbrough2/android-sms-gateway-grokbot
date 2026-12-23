"""Read bot names from a plain .gbconfig file.

Validation uses the packaged copy of schemas/gbconfig.v1.schema.json.
Webhook URLs, secrets, and any other field are left out of the result.
"""

import json
import os
from collections.abc import Mapping
from pathlib import Path

from jsonschema import Draft202012Validator
from jsonschema.exceptions import SchemaError

from sms_gateway_mcp.errors import GatewayError

_MAX_BYTES = 256 * 1024
_SCHEMA_PATH = Path(__file__).resolve().parent / "gbconfig.v1.schema.json"
_validator: Draft202012Validator | None = None

_BOT_TEXT = ("id", "name", "prefix")


def list_bots(config_path: str | None = None, env: Mapping[str, str] | None = None) -> dict:
    """Return id, name, prefix, and the default flag for each bot."""
    source = os.environ if env is None else env
    path = _resolve(config_path, source)
    data = _load(path)
    _validate(data)
    bots = data.get("bots") or []
    views = [_bot_view(bot) for bot in bots if isinstance(bot, dict)]
    return {"ok": True, "bots": views}


def _resolve(config_path: str | None, env: Mapping[str, str]) -> Path:
    chosen = config_path.strip() if isinstance(config_path, str) else ""
    if not chosen:
        chosen = str(env.get("SMS_GATEWAY_GBCONFIG_PATH", "")).strip()
    if not chosen:
        raise GatewayError("Pass a config path or set SMS_GATEWAY_GBCONFIG_PATH.")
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
        raise GatewayError("The config file is larger than 256 KB.")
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
    location = "/".join(str(part) for part in errors[0].absolute_path)
    if location:
        raise GatewayError(f"The config does not match gbconfig v1 at {location}.")
    raise GatewayError("The config does not match gbconfig v1.")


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
    return view
