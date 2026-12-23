"""HTTP client for POST /messages and GET /messages/{id}.

The cloud base URL already contains /3rdparty/v1. The local server uses the
same paths at the origin, for example http://127.0.0.1:8080.
"""

import logging
import re
import time
from collections.abc import Callable
from typing import Any

import httpx

from sms_gateway_mcp import USER_AGENT
from sms_gateway_mcp.attachments import PreparedAttachment
from sms_gateway_mcp.errors import GatewayError
from sms_gateway_mcp.phones import normalize_numbers
from sms_gateway_mcp.redact import redact
from sms_gateway_mcp.settings import GatewaySettings, load_settings

logger = logging.getLogger("sms_gateway_mcp.gateway")

TERMINAL_STATES = frozenset({"Sent", "Delivered", "Failed", "Cancelled"})
_MAX_TEXT = 65535
_POLL_SECONDS = 0.5
_MESSAGE_ID = re.compile(r"^[A-Za-z0-9_-]{1,36}$")
_KNOWN_STATES = TERMINAL_STATES | {"Pending", "Processed", "Cancelling"}


def build_sms_payload(phone_numbers: list[str], text: str) -> dict[str, Any]:
    numbers = normalize_numbers(phone_numbers)
    _check_text(text, allow_blank=False)
    return {"phoneNumbers": numbers, "textMessage": {"text": text}}


def build_mms_payload(
    phone_numbers: list[str],
    text: str,
    attachments: list[PreparedAttachment],
    subject: str | None,
) -> dict[str, Any]:
    numbers = normalize_numbers(phone_numbers)
    if not isinstance(text, str):
        raise GatewayError("The message text must be text.")
    if len(text) > _MAX_TEXT:
        raise GatewayError("The message text is longer than 65535 characters.")
    if not attachments:
        raise GatewayError("Provide at least one attachment path.")
    message: dict[str, Any] = {}
    if isinstance(subject, str) and subject.strip():
        message["subject"] = subject
    if text.strip():
        message["text"] = text
    message["attachments"] = [item.as_api() for item in attachments]
    return {"phoneNumbers": numbers, "mmsMessage": message}


class GatewayClient:
    """One login and one base URL. Each call opens a short-lived HTTP client."""

    def __init__(
        self,
        settings: GatewaySettings,
        transport: httpx.BaseTransport | None = None,
        clock: Callable[[], float] | None = None,
        sleeper: Callable[[float], None] | None = None,
        poll_interval: float = _POLL_SECONDS,
    ) -> None:
        self._settings = settings
        self._transport = transport
        self._clock = clock or time.monotonic
        self._sleeper = sleeper or time.sleep
        self._poll_interval = poll_interval

    @classmethod
    def from_env(cls) -> "GatewayClient":
        return cls(load_settings())

    def send_sms(
        self,
        phone_numbers: list[str],
        text: str,
        wait_for_sent: bool = True,
        timeout_seconds: int = 30,
    ) -> dict[str, Any]:
        self._check_wait(wait_for_sent, timeout_seconds)
        payload = build_sms_payload(phone_numbers, text)
        return self._send(payload, wait_for_sent, timeout_seconds, attachments=None)

    def send_mms(
        self,
        phone_numbers: list[str],
        text: str,
        attachments: list[PreparedAttachment],
        subject: str | None,
        wait_for_sent: bool = True,
        timeout_seconds: int = 45,
    ) -> dict[str, Any]:
        self._check_wait(wait_for_sent, timeout_seconds)
        payload = build_mms_payload(phone_numbers, text, attachments, subject)
        return self._send(payload, wait_for_sent, timeout_seconds, attachments=attachments)

    def get_message(self, message_id: str) -> dict[str, Any]:
        checked = _check_message_id(message_id)
        payload = self._request("GET", f"messages/{checked}")
        return _status(payload, secrets=self._settings.secret_values())

    def _send(
        self,
        payload: dict[str, Any],
        wait_for_sent: bool,
        timeout_seconds: int,
        attachments: list[PreparedAttachment] | None,
    ) -> dict[str, Any]:
        started = self._clock()
        accepted = self._request("POST", "messages", payload)
        message_id = _require_message_id(accepted)
        if not wait_for_sent or _is_terminal(accepted.get("state")):
            return _status(
                accepted,
                secrets=self._settings.secret_values(),
                started=started,
                clock=self._clock,
                polls=0,
                timed_out=False,
                attachments=attachments,
            )
        try:
            return self._poll(message_id, accepted, started, timeout_seconds, attachments)
        except GatewayError as exc:
            return {"ok": False, "error": str(exc), "message_id": message_id}

    def _poll(
        self,
        message_id: str,
        accepted: dict[str, Any],
        started: float,
        timeout_seconds: int,
        attachments: list[PreparedAttachment] | None,
    ) -> dict[str, Any]:
        current = accepted
        polls = 0
        while True:
            if _is_terminal(current.get("state")):
                return _status(
                    current,
                    secrets=self._settings.secret_values(),
                    started=started,
                    clock=self._clock,
                    polls=polls,
                    timed_out=False,
                    attachments=attachments,
                )
            remaining = timeout_seconds - (self._clock() - started)
            if remaining <= 0:
                return _status(
                    current,
                    secrets=self._settings.secret_values(),
                    started=started,
                    clock=self._clock,
                    polls=polls,
                    timed_out=True,
                    attachments=attachments,
                )
            mark = self._clock()
            self._sleeper(min(self._poll_interval, remaining))
            if self._clock() <= mark:
                raise GatewayError("The status check could not wait for the gateway.")
            current = self._request("GET", f"messages/{message_id}")
            polls += 1

    def _request(self, method: str, path: str, payload: dict[str, Any] | None = None) -> dict[str, Any]:
        headers = {"User-Agent": USER_AGENT, "Accept": "application/json"}
        try:
            with self._open() as http:
                response = http.request(method, path, json=payload, headers=headers)
        except httpx.TimeoutException:
            raise GatewayError("The gateway did not respond in time.") from None
        except httpx.HTTPError:
            raise GatewayError("The gateway could not be reached.") from None
        logger.info("%s %s -> HTTP %s", method, path, response.status_code)
        return self._read(response)

    def _open(self) -> httpx.Client:
        base = self._settings.base_url.rstrip("/") + "/"
        return httpx.Client(
            base_url=base,
            auth=(self._settings.username, self._settings.password),
            headers={"User-Agent": USER_AGENT, "Accept": "application/json"},
            transport=self._transport,
            timeout=httpx.Timeout(30.0, connect=10.0),
            follow_redirects=False,
        )

    def _read(self, response: httpx.Response) -> dict[str, Any]:
        if response.status_code in {301, 302, 303, 307, 308}:
            raise GatewayError("The gateway redirected the request. Check SMS_GATEWAY_URL.")
        if response.status_code in {401, 403}:
            raise GatewayError("The gateway refused the login. Check SMS_GATEWAY_AUTH.")
        if response.status_code == 404:
            raise GatewayError("The gateway has no message with that id.")
        if response.status_code == 409:
            raise GatewayError("A message with this id already exists.")
        if response.status_code == 503:
            raise GatewayError("The gateway queue is full or the phone is offline.")
        if response.status_code >= 400:
            detail = _error_detail(response, self._settings.secret_values())
            if detail:
                raise GatewayError(f"The gateway rejected the message: {detail}")
            raise GatewayError(f"The gateway returned HTTP {response.status_code}.")
        body = _json_object(response)
        return body

    @staticmethod
    def _check_wait(wait_for_sent: bool, timeout_seconds: int) -> None:
        if not isinstance(wait_for_sent, bool):
            raise GatewayError("wait_for_sent must be true or false.")
        if isinstance(timeout_seconds, bool) or not isinstance(timeout_seconds, int):
            raise GatewayError("timeout_seconds must be a whole number.")
        if not 0 <= timeout_seconds <= 300:
            raise GatewayError("timeout_seconds must be from 0 to 300.")


def _check_text(text: str, *, allow_blank: bool) -> None:
    if not isinstance(text, str):
        raise GatewayError("The message text must be text.")
    if len(text) > _MAX_TEXT:
        raise GatewayError("The message text is longer than 65535 characters.")
    if not allow_blank and not text.strip():
        raise GatewayError("The message text is empty.")


def _check_message_id(message_id: str) -> str:
    if not isinstance(message_id, str) or not _MESSAGE_ID.fullmatch(message_id):
        raise GatewayError("The message id is not valid.")
    return message_id


def _require_message_id(payload: dict[str, Any]) -> str:
    message_id = payload.get("id")
    if not isinstance(message_id, str) or not _MESSAGE_ID.fullmatch(message_id):
        raise GatewayError("The gateway response did not include a message id.")
    return message_id


def _is_terminal(state: object) -> bool:
    return isinstance(state, str) and state in TERMINAL_STATES


def _json_object(response: httpx.Response) -> dict[str, Any]:
    try:
        body = response.json()
    except ValueError:
        raise GatewayError("The gateway returned a response that was not JSON.") from None
    if not isinstance(body, dict):
        raise GatewayError("The gateway returned a response that was not JSON.")
    return body


def _error_detail(response: httpx.Response, secrets: list[str]) -> str:
    if "json" not in response.headers.get("content-type", ""):
        return ""
    try:
        body = response.json()
    except ValueError:
        return ""
    if not isinstance(body, dict):
        return ""
    message = body.get("message")
    if not isinstance(message, str):
        return ""
    cleaned = redact(message, secrets)
    cleaned = " ".join(cleaned.split())
    return cleaned[:240]


def _status(
    payload: dict[str, Any],
    *,
    secrets: list[str],
    started: float | None = None,
    clock: Callable[[], float] | None = None,
    polls: int | None = None,
    timed_out: bool | None = None,
    attachments: list[PreparedAttachment] | None = None,
) -> dict[str, Any]:
    state = payload.get("state") if isinstance(payload.get("state"), str) else ""
    result: dict[str, Any] = {
        "ok": True,
        "message_id": payload.get("id") if isinstance(payload.get("id"), str) else "",
        "state": state,
        "terminal": state in TERMINAL_STATES,
        "recipients": _recipients(payload, secrets),
    }
    history = _state_history(payload)
    if history:
        result["states"] = history
    if polls is not None and clock is not None and started is not None and timed_out is not None:
        result["timed_out"] = timed_out
        result["elapsed_seconds"] = round(clock() - started, 3)
        result["polls"] = polls
    if attachments is not None:
        result["attachments"] = [item.as_result() for item in attachments]
    return result


def _recipients(payload: dict[str, Any], secrets: list[str]) -> list[dict[str, Any]]:
    raw = payload.get("recipients")
    if not isinstance(raw, list):
        return []
    recipients = []
    for item in raw:
        if not isinstance(item, dict):
            continue
        phone = item.get("phoneNumber")
        state = item.get("state")
        error = item.get("error")
        if isinstance(error, str) and error.strip():
            shown: str | None = redact(error, secrets)
        else:
            shown = None
        recipients.append(
            {
                "phone_number": phone if isinstance(phone, str) else "",
                "state": state if isinstance(state, str) else "",
                "error": shown,
            }
        )
    return recipients


def _state_history(payload: dict[str, Any]) -> dict[str, str]:
    raw = payload.get("states")
    if not isinstance(raw, dict):
        return {}
    history = {}
    for key, value in raw.items():
        if isinstance(key, str) and isinstance(value, str) and key in _KNOWN_STATES:
            history[key] = value
    return history
