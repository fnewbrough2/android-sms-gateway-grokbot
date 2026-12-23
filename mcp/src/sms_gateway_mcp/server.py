"""MCP server. stdio is the default. Streamable HTTP is opt-in."""

import argparse
import logging
import os
import sys
from collections.abc import Mapping
from dataclasses import dataclass

from mcp.server import MCPServer

from sms_gateway_mcp import __version__
from sms_gateway_mcp.errors import GatewayError
from sms_gateway_mcp.service import get_message_status as fetch_status
from sms_gateway_mcp.service import list_bots as read_bot_list
from sms_gateway_mcp.service import send_mms as deliver_mms
from sms_gateway_mcp.service import send_sms as deliver_sms

INSTRUCTIONS = (
    "Send SMS and MMS through an Android SMS Gateway Cloud Server or Local Server, "
    "and read delivery status. A 10-digit US number is sent as +1. "
    "The login is already configured. Do not ask for it, repeat it, or invent one. "
    "For send_sms and send_mms, ok means the gateway accepted the message. "
    "Read state for Sent, Delivered, or Failed."
)

mcp = MCPServer(
    "android-sms-gateway",
    title="Android SMS Gateway",
    description="Send SMS and MMS through the gateway and check delivery status.",
    instructions=INSTRUCTIONS,
    version=__version__,
    debug=False,
    log_level="WARNING",
)


@mcp.tool()
def send_sms(
    phone_numbers: list[str],
    text: str,
    wait_for_sent: bool = True,
    timeout_seconds: int = 30,
) -> dict:
    """Send an SMS and, by default, wait until it is Sent, Delivered, or Failed.

    phone_numbers: one or more numbers. A 10-digit US number is sent as +1.
    text: the SMS body.
    wait_for_sent: when true, poll GET /messages/{id} until a terminal state.
    timeout_seconds: how long to poll, from 0 to 300. The default is 30.
    """
    return deliver_sms(phone_numbers, text, wait_for_sent, timeout_seconds)


@mcp.tool()
def send_mms(
    phone_numbers: list[str],
    text: str,
    attachment_paths: list[str],
    subject: str | None = None,
    wait_for_sent: bool = True,
    timeout_seconds: int = 45,
) -> dict:
    """Send an MMS with files from this computer.

    Attachments use the gateway mmsMessage shape: contentType, base64 data, and name.
    The combined raw size must be at most 900 KB. Oversized images are resized
    when Pillow is installed. timeout_seconds defaults to 45 and must be from 0 to 300.
    """
    return deliver_mms(phone_numbers, text, attachment_paths, subject, wait_for_sent, timeout_seconds)


@mcp.tool()
def get_message_status(message_id: str) -> dict:
    """Read one message with GET /messages/{id}. This does not send anything."""
    return fetch_status(message_id)


@mcp.tool()
def list_bots(config_path: str | None = None) -> dict:
    """List bots in a plain .gbconfig JSON file.

    The result has id, name, prefix, is_default, and enabled.
    Webhook URLs and secrets are not returned. config_path overrides
    SMS_GATEWAY_GBCONFIG_PATH. Encrypted .gbconfig.enc files are refused.
    """
    return read_bot_list(config_path)


@dataclass(frozen=True)
class ServeOptions:
    transport: str
    host: str
    port: int


def serve_options(argv: list[str] | None, env: Mapping[str, str]) -> ServeOptions:
    """Choose stdio or Streamable HTTP. A flag wins over the environment."""
    parser = argparse.ArgumentParser(
        prog="android-sms-gateway-mcp",
        description="MCP server for the Android SMS Gateway.",
    )
    parser.add_argument("--transport", choices=("stdio", "streamable-http"))
    parser.add_argument("--host", help="Streamable HTTP bind address. Default 127.0.0.1.")
    parser.add_argument("--port", type=int, help="Streamable HTTP port. Default 8000.")
    args = parser.parse_args(argv)
    return ServeOptions(_transport(args.transport, env), _host(args.host, env), _port(args.port, env))


def main(argv: list[str] | None = None) -> None:
    if argv is None:
        argv = sys.argv[1:]
    try:
        options = serve_options(argv, os.environ)
    except GatewayError as exc:
        print(str(exc), file=sys.stderr)
        raise SystemExit(1) from None
    logging.basicConfig(level=logging.INFO, stream=sys.stderr, format="%(name)s: %(message)s")
    logging.getLogger("sms_gateway_mcp").setLevel(logging.INFO)
    logging.getLogger("httpx").setLevel(logging.WARNING)
    logging.getLogger("httpcore").setLevel(logging.WARNING)
    if options.transport == "stdio":
        logger = logging.getLogger("sms_gateway_mcp.server")
        logger.info("starting transport=stdio")
        mcp.run(transport="stdio")
        return
    logging.getLogger("sms_gateway_mcp.server").info(
        "starting transport=streamable-http host=%s port=%s",
        options.host,
        options.port,
    )
    mcp.run(
        transport="streamable-http",
        host=options.host,
        port=options.port,
        stateless_http=True,
        json_response=True,
    )


def _transport(flag: str | None, env: Mapping[str, str]) -> str:
    raw = flag if flag is not None else env.get("SMS_GATEWAY_MCP_TRANSPORT", "stdio")
    transport = raw.strip().lower().replace("_", "-")
    if transport == "http":
        transport = "streamable-http"
    if transport not in {"stdio", "streamable-http"}:
        raise GatewayError("Transport must be stdio or streamable-http.")
    return transport


def _host(flag: str | None, env: Mapping[str, str]) -> str:
    raw = flag if flag is not None else env.get("SMS_GATEWAY_MCP_HOST", "127.0.0.1")
    host = raw.strip()
    if not host:
        raise GatewayError("SMS_GATEWAY_MCP_HOST is empty.")
    return host


def _port(flag: int | None, env: Mapping[str, str]) -> int:
    if flag is None:
        raw = env.get("SMS_GATEWAY_MCP_PORT", "8000").strip()
        if not raw.isdigit():
            raise GatewayError("SMS_GATEWAY_MCP_PORT must be a whole number.")
        flag = int(raw)
    if not 1 <= flag <= 65535:
        raise GatewayError("SMS_GATEWAY_MCP_PORT must be from 1 to 65535.")
    return flag
