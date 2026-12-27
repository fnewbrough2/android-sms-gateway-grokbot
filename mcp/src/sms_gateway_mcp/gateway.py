"""HTTP client for the messages API, and for the inbox, replies, and health of the Local Server.

The cloud base URL already contains /3rdparty/v1. The local server uses the
same paths at the origin, for example http://127.0.0.1:8080.

Every send carries an id chosen here. The gateway refuses a second message with the
same id, so a request whose answer was lost can be repeated without a second SMS.
"""

import logging
import re
import threading
import time
import uuid
from collections.abc import Callable
from typing import Any

import httpx

from sms_gateway_mcp import USER_AGENT, local
from sms_gateway_mcp.attachments import PreparedAttachment
from sms_gateway_mcp.errors import GatewayError
from sms_gateway_mcp.phones import normalize_numbers
from sms_gateway_mcp.redact import redact
from sms_gateway_mcp.settings import GatewaySettings, load_settings

logger = logging.getLogger("sms_gateway_mcp.gateway")

TERMINAL_STATES = frozenset({"Sent", "Delivered", "Failed", "Cancelled"})
_MAX_TEXT = 65535
_MAX_SIM = 3
_POLL_SECONDS = 0.5
_POLL_REQUEST_SECONDS = 10.0
_SEND_ATTEMPTS = 3
_SEND_RETRY_SECONDS = 0.5
_TRANSIENT_CODES = frozenset({408, 425, 429, 500, 502, 503, 504})
_MESSAGE_ID = re.compile(r"^[A-Za-z0-9_-]{1,36}$")
# What POST /messages/reply answers, see docs/MMS.md.
_REPLY_STATES = {
    200: ("sent", ""),
    400: ("invalid", ""),
    409: ("ambiguous", "Repeat it with the conversation_key."),
    410: ("expired", "A new message in that conversation opens it again."),
    500: ("failed", ""),
}
_KNOWN_STATES = TERMINAL_STATES | {"Pending", "Processed", "Cancelling"}


class TransientGatewayError(GatewayError):
    """The same request can work a moment later."""


class UnreachableGatewayError(TransientGatewayError):
    """No connection was made, so the gateway got nothing."""


class DuplicateMessageError(GatewayError):
    """The gateway already has a message with this id."""


def build_sms_payload(
    phone_numbers: list[str],
    text: str,
    sim_number: int | None = None,
    schedule_at: str | None = None,
) -> dict[str, Any]:
    numbers = normalize_numbers(phone_numbers)
    _check_text(text, allow_blank=False)
    payload: dict[str, Any] = {"phoneNumbers": numbers, "textMessage": {"text": text}}
    if sim_number is not None:
        if isinstance(sim_number, bool) or not isinstance(sim_number, int) or not 1 <= sim_number <= _MAX_SIM:
            raise GatewayError(f"sim_number must be from 1 to {_MAX_SIM}.")
        payload["simNumber"] = sim_number
    if schedule_at is not None:
        payload["scheduleAt"] = local.format_time(local.parse_time(schedule_at, "schedule_at"))
    return payload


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
    """One login and one base URL, with one HTTP client whose connections are reused."""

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
        self._http: httpx.Client | None = None
        self._http_lock = threading.Lock()

    @classmethod
    def from_env(cls) -> "GatewayClient":
        """Return the shared client. Tools run on worker threads, and httpx.Client is thread-safe."""
        global _shared
        settings = load_settings()
        with _shared_lock:
            if _shared is None or _shared._settings != settings:
                _shared = cls(settings)
            return _shared

    def close(self) -> None:
        with self._http_lock:
            if self._http is not None:
                self._http.close()
                self._http = None

    def send_sms(
        self,
        phone_numbers: list[str],
        text: str,
        wait_for_sent: bool = True,
        timeout_seconds: int = 30,
        message_id: str | None = None,
        sim_number: int | None = None,
        schedule_at: str | None = None,
    ) -> dict[str, Any]:
        self._check_wait(wait_for_sent, timeout_seconds)
        payload = {
            "id": _send_id(message_id),
            **build_sms_payload(phone_numbers, text, sim_number, schedule_at),
        }
        scheduled = payload.get("scheduleAt")
        # A scheduled message stays Pending until its time, so there is nothing to wait for.
        result = self._send(payload, wait_for_sent and scheduled is None, timeout_seconds, attachments=None)
        if scheduled is not None:
            result["scheduled_at"] = scheduled
        return result

    def send_mms(
        self,
        phone_numbers: list[str],
        text: str,
        attachments: list[PreparedAttachment],
        subject: str | None,
        wait_for_sent: bool = True,
        timeout_seconds: int = 45,
        message_id: str | None = None,
    ) -> dict[str, Any]:
        self._check_wait(wait_for_sent, timeout_seconds)
        payload = {
            "id": _send_id(message_id),
            **build_mms_payload(phone_numbers, text, attachments, subject),
        }
        return self._send(payload, wait_for_sent, timeout_seconds, attachments=attachments)

    def get_message(self, message_id: str) -> dict[str, Any]:
        checked = _check_message_id(message_id)
        payload = self._request("GET", f"messages/{checked}")
        return _status(payload, secrets=self._settings.secret_values())

    def reply_to_conversation(
        self,
        text: str,
        conversation_key: str | None = None,
        phone_number: str | None = None,
        conversation_title: str | None = None,
    ) -> dict[str, Any]:
        """Never repeated here: a reply has no id, so a second request could send the text twice."""
        payload = local.build_reply_payload(text, conversation_key, conversation_title, phone_number)
        self._require_local_server("reply_to_conversation")
        try:
            response = self._exchange("POST", "messages/reply", payload)
        except UnreachableGatewayError:
            raise
        except TransientGatewayError as exc:
            return {
                "ok": False,
                "status": "unknown",
                "error": f"{exc} The reply may have been sent. Check with the user before you repeat it.",
            }
        self._check_access(response)
        code = response.status_code
        if code == 404:
            raise GatewayError("This app version has no reply call. Update the app on the phone.")
        if code not in _REPLY_STATES:
            raise GatewayError(f"The gateway returned HTTP {code}.")
        if code == 200:
            body = _json_object(response)
            via = body.get("via")
            key = body.get("conversationKey")
            return {
                "ok": True,
                "status": "sent",
                "via": via if via in {"remote_input", "sms"} else None,
                "conversation_key": key if isinstance(key, str) else None,
            }
        status, hint = _REPLY_STATES[code]
        detail = _error_detail(response, self._settings.secret_values())
        return {"ok": False, "status": status, "http_status": code, "error": f"{detail} {hint}".strip()}

    def list_inbox(
        self,
        conversation_key: str | None = None,
        sender: str | None = None,
        limit: int = 20,
        since: str | None = None,
        until: str | None = None,
    ) -> dict[str, Any]:
        query = local.build_inbox_query(conversation_key, sender, limit, since, until)
        self._require_local_server("list_inbox")
        response = self._exchange("GET", "inbox", params=query)
        self._check_access(response)
        if response.status_code != 200:
            detail = _error_detail(response, self._settings.secret_values())
            raise GatewayError(detail or f"The gateway returned HTTP {response.status_code}.")
        try:
            items = response.json()
        except ValueError:
            items = None
        if not isinstance(items, list):
            raise GatewayError("The gateway returned a response that was not a list of messages.")
        result = local.inbox_view(
            items, query.get("conversationKey"), query.get("sender"), self._settings.secret_values()
        )
        total = response.headers.get("x-total-count", "")
        if total.isdecimal() and "note" not in result:
            result["total"] = int(total)
        return result

    def get_health(self) -> dict[str, Any]:
        self._require_local_server("get_health")
        response = self._exchange("GET", "health")
        self._check_access(response)
        # HTTP 500 is how the app reports a failed check, with the same body.
        if response.status_code not in {200, 500}:
            raise GatewayError(f"The gateway returned HTTP {response.status_code}.")
        return local.health_view(_json_object(response), self._settings.secret_values())

    def _require_local_server(self, tool: str) -> None:
        if self._settings.is_cloud:
            raise GatewayError(
                f"{tool} needs the Local Server on the phone. Turn it on in Settings > Advanced and set "
                "SMS_GATEWAY_URL to its address, such as http://192.0.2.10:8080, with its own login."
            )

    def _send(
        self,
        payload: dict[str, Any],
        wait_for_sent: bool,
        timeout_seconds: int,
        attachments: list[PreparedAttachment] | None,
    ) -> dict[str, Any]:
        started = self._clock()
        try:
            accepted = self._post(payload)
            message_id = _require_message_id(accepted)
        except GatewayError as exc:
            return {"ok": False, "error": str(exc), "message_id": payload["id"]}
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

    def _post(self, payload: dict[str, Any]) -> dict[str, Any]:
        attempt = 1
        while True:
            try:
                return self._request("POST", "messages", payload)
            except DuplicateMessageError:
                # An earlier attempt got through and only its answer was lost.
                return self._request("GET", f"messages/{payload['id']}")
            except TransientGatewayError:
                if attempt >= _SEND_ATTEMPTS:
                    raise
            self._sleeper(_SEND_RETRY_SECONDS * attempt)
            attempt += 1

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
        poll_error: str | None = None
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
                result = _status(
                    current,
                    secrets=self._settings.secret_values(),
                    started=started,
                    clock=self._clock,
                    polls=polls,
                    timed_out=True,
                    attachments=attachments,
                )
                if poll_error is not None:
                    result["poll_error"] = poll_error
                return result
            mark = self._clock()
            self._sleeper(min(self._poll_interval, remaining))
            if self._clock() <= mark:
                raise GatewayError("The status check could not wait for the gateway.")
            polls += 1
            budget = timeout_seconds - (self._clock() - started)
            try:
                current = self._request(
                    "GET", f"messages/{message_id}", timeout=min(_POLL_REQUEST_SECONDS, max(1.0, budget))
                )
                poll_error = None
            except TransientGatewayError as exc:
                poll_error = str(exc)

    def _request(
        self,
        method: str,
        path: str,
        payload: dict[str, Any] | None = None,
        timeout: float | None = None,
    ) -> dict[str, Any]:
        return self._read(self._exchange(method, path, payload, timeout))

    def _exchange(
        self,
        method: str,
        path: str,
        payload: dict[str, Any] | None = None,
        timeout: float | None = None,
        params: dict[str, str] | None = None,
    ) -> httpx.Response:
        options: dict[str, Any] = {} if timeout is None else {"timeout": timeout}
        try:
            response = self._client().request(method, path, json=payload, params=params, **options)
        except (httpx.ConnectError, httpx.ConnectTimeout):
            raise UnreachableGatewayError("The gateway could not be reached.") from None
        except httpx.TimeoutException:
            raise TransientGatewayError("The gateway did not respond in time.") from None
        except httpx.HTTPError:
            raise TransientGatewayError("The gateway could not be reached.") from None
        logger.info("%s %s -> HTTP %s", method, path, response.status_code)
        return response

    def _client(self) -> httpx.Client:
        with self._http_lock:
            if self._http is None:
                self._http = self._open()
            return self._http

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

    @staticmethod
    def _check_access(response: httpx.Response) -> None:
        if response.status_code in {301, 302, 303, 307, 308}:
            raise GatewayError("The gateway redirected the request. Check SMS_GATEWAY_URL.")
        if response.status_code in {401, 403}:
            raise GatewayError("The gateway refused the login. Check SMS_GATEWAY_AUTH.")

    def _read(self, response: httpx.Response) -> dict[str, Any]:
        self._check_access(response)
        if response.status_code == 404:
            raise GatewayError("The gateway has no message with that id.")
        if response.status_code == 409:
            raise DuplicateMessageError("A message with this id already exists.")
        if response.status_code == 503:
            raise TransientGatewayError("The gateway queue is full or the phone is offline.")
        if response.status_code >= 400:
            kind = TransientGatewayError if response.status_code in _TRANSIENT_CODES else GatewayError
            detail = _error_detail(response, self._settings.secret_values())
            if detail:
                raise kind(f"The gateway rejected the message: {detail}")
            raise kind(f"The gateway returned HTTP {response.status_code}.")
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


_shared: GatewayClient | None = None
_shared_lock = threading.Lock()


def _send_id(message_id: str | None) -> str:
    return uuid.uuid4().hex if message_id is None else _check_message_id(message_id)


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
