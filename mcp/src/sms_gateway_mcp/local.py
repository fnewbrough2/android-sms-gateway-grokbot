"""Read the inbox and health answers of the Local Server, and check what is sent to it."""

import re
from datetime import UTC, datetime
from typing import Any

from sms_gateway_mcp.errors import GatewayError
from sms_gateway_mcp.otp import PLACEHOLDER, is_otp
from sms_gateway_mcp.redact import redact

MAX_REPLY = 4000
MAX_INBOX = 100
_MAX_FILTER = 512
_MAX_MESSAGE_TEXT = 2000


def build_reply_payload(
    text: str, conversation_key: str | None, conversation_title: str | None, phone_number: str | None
) -> dict[str, str]:
    if not isinstance(text, str) or not text.strip():
        raise GatewayError("The reply text is empty.")
    if len(text.strip()) > MAX_REPLY:
        raise GatewayError(f"The reply text is longer than {MAX_REPLY} characters.")
    payload = {"text": text}
    for name, value in (
        ("conversationKey", optional_text(conversation_key, "conversation_key")),
        ("conversationTitle", optional_text(conversation_title, "conversation_title")),
        ("phoneNumber", optional_text(phone_number, "phone_number")),
    ):
        if value is not None:
            payload[name] = value
    if len(payload) == 1:
        raise GatewayError("Provide a conversation_key, a conversation_title, or a phone_number.")
    return payload


def build_inbox_query(
    conversation_key: str | None, sender: str | None, limit: int, since: str | None, until: str | None
) -> dict[str, str]:
    if isinstance(limit, bool) or not isinstance(limit, int) or not 1 <= limit <= MAX_INBOX:
        raise GatewayError(f"limit must be from 1 to {MAX_INBOX}.")
    query = {"limit": str(limit)}
    start = None if since is None else parse_time(since, "since")
    end = None if until is None else parse_time(until, "until")
    if start and end and start > end:
        raise GatewayError("since must not be after until.")
    for name, value in (
        ("from", start and format_time(start)),
        ("to", end and format_time(end)),
        ("conversationKey", optional_text(conversation_key, "conversation_key")),
        ("sender", optional_text(sender, "sender")),
    ):
        if value is not None:
            query[name] = value
    return query


def optional_text(value: str | None, name: str) -> str | None:
    if value is None:
        return None
    if not isinstance(value, str) or len(value) > _MAX_FILTER:
        raise GatewayError(f"{name} must be a text of at most {_MAX_FILTER} characters.")
    return value.strip() or None


def parse_time(value: str, name: str) -> datetime:
    try:
        parsed = datetime.fromisoformat(value.strip())
    except (AttributeError, ValueError):
        raise GatewayError(f"{name} must be an ISO 8601 time such as 2026-01-31T09:00:00-05:00.") from None
    if parsed.tzinfo is None:
        raise GatewayError(f"{name} needs a time zone, such as Z or -05:00.")
    try:
        return parsed.astimezone(UTC)
    except OverflowError:
        raise GatewayError(f"{name} is out of range.") from None


def format_time(value: datetime) -> str:
    """The only shape the app reads: milliseconds and a zone."""
    return f"{value:%Y-%m-%dT%H:%M:%S}.{value.microsecond // 1000:03d}Z"


def inbox_view(
    items: list[Any], conversation_key: str | None, sender: str | None, secrets: list[str]
) -> dict[str, Any]:
    """Messages without attachments, the phone's own number, or any one-time code.

    An app before 1.3.0 ignores the two filters, so they are applied here again.
    """
    messages = [item for item in items if isinstance(item, dict)]
    matching = [
        item
        for item in messages
        if (conversation_key is None or item.get("conversationKey") == conversation_key)
        and (sender is None or _same_sender(item.get("sender"), sender))
    ]
    result: dict[str, Any] = {
        "ok": True,
        "messages": [_message_view(item, secrets) for item in matching],
    }
    if len(matching) != len(messages):
        result["note"] = (
            "The app on the phone is older than 1.3.0 and ignored the filter, so this covers "
            "only its latest messages. Update the app, or set a time window."
        )
    return result


def _message_view(item: dict[str, Any], secrets: list[str]) -> dict[str, Any]:
    sender = _text(item, "sender", secrets)
    kind = _text(item, "type", secrets)
    raw = item.get("contentPreview")
    # A data SMS is a hex dump, where a code could not be recognized.
    text = None if kind == "DATA_SMS" or not isinstance(raw, str) else raw
    hidden = is_otp(item.get("sender") if isinstance(item.get("sender"), str) else None, text)
    if hidden:
        text = PLACEHOLDER
    elif text is not None:
        text = redact(text, secrets)
    view = {
        "id": _text(item, "id", secrets),
        "type": kind,
        "sender": sender,
        "text": text if text is None else text[:_MAX_MESSAGE_TEXT],
        "received_at": _text(item, "createdAt", secrets),
        "sim_number": item.get("simNumber") if type(item.get("simNumber")) is int else None,
        "conversation_key": _text(item, "conversationKey", secrets),
        "conversation_title": _text(item, "conversationTitle", secrets),
    }
    if hidden:
        view["redacted"] = True
    if text is not None and len(text) > _MAX_MESSAGE_TEXT:
        view["truncated"] = True
    return view


def health_view(body: dict[str, Any], secrets: list[str]) -> dict[str, Any]:
    status = body.get("status")
    checks = body.get("checks")
    if status not in {"pass", "warn", "fail"} or not isinstance(checks, dict):
        raise GatewayError("The gateway returned no health report.")
    return {
        "ok": True,
        "status": status,
        "version": _text(body, "version", secrets),
        "checks": {
            name: {
                "status": _text(check, "status", secrets),
                "value": check.get("observedValue") if type(check.get("observedValue")) in (int, float) else None,
                "unit": _text(check, "observedUnit", secrets),
                "description": _text(check, "description", secrets),
            }
            for name, check in checks.items()
            if isinstance(check, dict)
        },
    }


def _text(item: dict[str, Any], name: str, secrets: list[str]) -> str | None:
    value = item.get(name)
    return redact(value, secrets) if isinstance(value, str) and value else None


def _same_sender(value: object, wanted: str) -> bool:
    if not isinstance(value, str):
        return False
    if value.strip().casefold() == wanted.casefold():
        return True
    left, right = (re.sub(r"[\s().-]", "", text) for text in (value, wanted))
    if not re.fullmatch(r"\+?\d{10,}", left) or not re.fullmatch(r"\+?\d{10,}", right):
        return False
    return left[-10:] == right[-10:]
