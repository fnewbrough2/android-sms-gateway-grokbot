"""Tool operations used by the MCP server. Each one returns a JSON object."""

import logging
from collections.abc import Mapping
from typing import Any

from sms_gateway_mcp.attachments import MAX_RAW_ATTACHMENT_BYTES, prepare_attachments
from sms_gateway_mcp.errors import GatewayError
from sms_gateway_mcp.gateway import GatewayClient
from sms_gateway_mcp.gbconfig import list_bots as read_bots

logger = logging.getLogger("sms_gateway_mcp.service")


def send_sms(
    phone_numbers: list[str],
    text: str,
    wait_for_sent: bool = True,
    timeout_seconds: int = 30,
    message_id: str | None = None,
    sim_number: int | None = None,
    schedule_at: str | None = None,
    *,
    client: GatewayClient | None = None,
) -> dict[str, Any]:
    try:
        gateway = client or GatewayClient.from_env()
        return gateway.send_sms(
            phone_numbers, text, wait_for_sent, timeout_seconds, message_id, sim_number, schedule_at
        )
    except GatewayError as exc:
        return {"ok": False, "error": str(exc)}
    except Exception:  # noqa: BLE001 -- the message may contain a credential
        logger.warning("send_sms failed")
        return {"ok": False, "error": "The request could not be completed."}


def send_mms(
    phone_numbers: list[str],
    text: str,
    attachment_paths: list[str],
    subject: str | None = None,
    wait_for_sent: bool = True,
    timeout_seconds: int = 45,
    message_id: str | None = None,
    *,
    client: GatewayClient | None = None,
    attachment_limit: int = MAX_RAW_ATTACHMENT_BYTES,
    env: Mapping[str, str] | None = None,
) -> dict[str, Any]:
    try:
        attachments = prepare_attachments(attachment_paths, max_bytes=attachment_limit, env=env)
        gateway = client or GatewayClient.from_env()
        return gateway.send_mms(
            phone_numbers,
            text,
            attachments,
            subject,
            wait_for_sent,
            timeout_seconds,
            message_id,
        )
    except GatewayError as exc:
        return {"ok": False, "error": str(exc)}
    except Exception:  # noqa: BLE001 -- the message may contain a credential
        logger.warning("send_mms failed")
        return {"ok": False, "error": "The request could not be completed."}


def get_message_status(message_id: str, *, client: GatewayClient | None = None) -> dict[str, Any]:
    try:
        gateway = client or GatewayClient.from_env()
        return gateway.get_message(message_id)
    except GatewayError as exc:
        return {"ok": False, "error": str(exc)}
    except Exception:  # noqa: BLE001 -- the message may contain a credential
        logger.warning("get_message_status failed")
        return {"ok": False, "error": "The request could not be completed."}


def reply_to_conversation(
    text: str,
    conversation_key: str | None = None,
    phone_number: str | None = None,
    conversation_title: str | None = None,
    *,
    client: GatewayClient | None = None,
) -> dict[str, Any]:
    try:
        gateway = client or GatewayClient.from_env()
        return gateway.reply_to_conversation(text, conversation_key, phone_number, conversation_title)
    except GatewayError as exc:
        return {"ok": False, "error": str(exc)}
    except Exception:  # noqa: BLE001 -- the message may contain a credential
        logger.warning("reply_to_conversation failed")
        return {"ok": False, "error": "The request could not be completed."}


def list_inbox(
    conversation_key: str | None = None,
    sender: str | None = None,
    limit: int = 20,
    since: str | None = None,
    until: str | None = None,
    *,
    client: GatewayClient | None = None,
) -> dict[str, Any]:
    try:
        gateway = client or GatewayClient.from_env()
        return gateway.list_inbox(conversation_key, sender, limit, since, until)
    except GatewayError as exc:
        return {"ok": False, "error": str(exc)}
    except Exception:  # noqa: BLE001 -- the message may contain a credential
        logger.warning("list_inbox failed")
        return {"ok": False, "error": "The request could not be completed."}


def get_health(*, client: GatewayClient | None = None) -> dict[str, Any]:
    try:
        gateway = client or GatewayClient.from_env()
        return gateway.get_health()
    except GatewayError as exc:
        return {"ok": False, "error": str(exc)}
    except Exception:  # noqa: BLE001 -- the message may contain a credential
        logger.warning("get_health failed")
        return {"ok": False, "error": "The request could not be completed."}


def list_bots(*, env: Mapping[str, str] | None = None) -> dict[str, Any]:
    try:
        return read_bots(env)
    except GatewayError as exc:
        return {"ok": False, "error": str(exc)}
    except Exception:  # noqa: BLE001 -- the message may contain a credential
        logger.warning("list_bots failed")
        return {"ok": False, "error": "The config could not be read."}
