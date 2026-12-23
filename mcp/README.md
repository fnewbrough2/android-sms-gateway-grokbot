# Android SMS Gateway MCP server

A small MCP server that sends SMS and MMS through the Android SMS Gateway and reads delivery status. It speaks to the [Cloud Server](https://api.sms-gate.app/3rdparty/v1) or to the Local Server on the phone (port 8080).

The tools are:

| Tool | What it does |
| --- | --- |
| `send_sms` | `POST /messages` with `textMessage`, then poll until Sent, Delivered, Failed, or Cancelled |
| `send_mms` | The same call with `mmsMessage.attachments` (`contentType`, base64 `data`, `name`) |
| `get_message_status` | `GET /messages/{id}` |
| `list_bots` | Names, prefixes, and the default flag from a plain `.gbconfig` file |

A 10-digit US number is sent as `+1` followed by those digits. `list_bots` checks the file against the version 1 config schema and does not return webhook URLs or secrets.

## Install

From a checkout of this repository, with Python 3.11 or newer:

```bash
python3 -m venv .venv
.venv/bin/pip install -e "./mcp[images]"
```

`images` installs Pillow so an MMS over the 900 KB raw limit can be resized. Without it, oversized images are refused and smaller files still send.

Run it directly:

```bash
.venv/bin/python -m sms_gateway_mcp
```

That uses stdio, which is what Cursor, Claude Desktop, and Claude Code launch. Nothing is printed, and the process waits for a client.

## Configuration

The server reads the connection only from the environment. Do not put the login in a file that you commit.

| Variable | Required | Meaning |
| --- | --- | --- |
| `SMS_GATEWAY_URL` | no | Cloud Server `https://api.sms-gate.app/3rdparty/v1` (the default), or Local Server `http://127.0.0.1:8080` |
| `SMS_GATEWAY_AUTH` | one of these | `user:pass`, the login from the Home tab or from Settings > Advanced > Local Server |
| `SMS_GATEWAY_USER` and `SMS_GATEWAY_PASS` | one of these | The same login as two variables. Ignored when `SMS_GATEWAY_AUTH` is set |
| `SMS_GATEWAY_GBCONFIG_PATH` | no | Plain `.gbconfig` or `.gbconfig.json` used when `list_bots` is called without a path |

A login written into `SMS_GATEWAY_URL` is ignored. Use `user:pass` in the example below only as a placeholder.

Requests send `User-Agent: android-sms-gateway-mcp/1.0`. The cloud API rejects the default Python client.

## stdio

This is the default. The client starts the process and talks on stdin and stdout.

```bash
SMS_GATEWAY_AUTH='user:pass' .venv/bin/python -m sms_gateway_mcp --transport stdio
```

## Streamable HTTP

```bash
SMS_GATEWAY_AUTH='user:pass' .venv/bin/python -m sms_gateway_mcp --transport streamable-http --host 127.0.0.1 --port 8000
```

The same switch is `SMS_GATEWAY_MCP_TRANSPORT=streamable-http`, `SMS_GATEWAY_MCP_HOST`, and `SMS_GATEWAY_MCP_PORT`. A flag wins over the environment. The endpoint is `http://127.0.0.1:8000/mcp`.

This listener has no login of its own. Anyone who can open that port can send a message. Keep it on `127.0.0.1`.

## Cursor

In the project `.cursor/mcp.json`, or in the user MCP config:

```json
{
  "mcpServers": {
    "android-sms-gateway": {
      "command": "/absolute/path/to/.venv/bin/python",
      "args": ["-m", "sms_gateway_mcp"],
      "env": {
        "SMS_GATEWAY_URL": "https://api.sms-gate.app/3rdparty/v1",
        "SMS_GATEWAY_AUTH": "user:pass"
      }
    }
  }
}
```

For a server you already started on Streamable HTTP:

```json
{
  "mcpServers": {
    "android-sms-gateway": {
      "url": "http://127.0.0.1:8000/mcp"
    }
  }
}
```

## Claude Desktop

Add the same `mcpServers` entry to `claude_desktop_config.json` (Claude's config directory: `~/Library/Application Support/Claude` on macOS, `%APPDATA%\Claude` on Windows, `~/.config/Claude` on Linux).

```json
{
  "mcpServers": {
    "android-sms-gateway": {
      "command": "/absolute/path/to/.venv/bin/python",
      "args": ["-m", "sms_gateway_mcp"],
      "env": {
        "SMS_GATEWAY_URL": "https://api.sms-gate.app/3rdparty/v1",
        "SMS_GATEWAY_AUTH": "user:pass"
      }
    }
  }
}
```

Restart Claude Desktop after saving.

## Claude Code

From a shell that can import the package:

```bash
claude mcp add android-sms-gateway \
  -e SMS_GATEWAY_URL=https://api.sms-gate.app/3rdparty/v1 \
  -e SMS_GATEWAY_AUTH='user:pass' \
  -- python -m sms_gateway_mcp
```

Streamable HTTP, after the server is listening:

```bash
claude mcp add --transport http android-sms-gateway http://127.0.0.1:8000/mcp
```

Any other MCP client that can launch a stdio command, including Grok Bot when it is given a local MCP server, uses the same `python -m sms_gateway_mcp` command and the same environment variables.

## What a tool returns

`send_sms` and `send_mms` return JSON. `ok` means the gateway accepted the call. `state` is the delivery state. `timed_out` means the poll stopped before a terminal state; `message_id` is still set, so `get_message_status` can check later.

```json
{
  "ok": true,
  "message_id": "msg0100",
  "state": "Sent",
  "terminal": true,
  "timed_out": false,
  "elapsed_seconds": 1.0,
  "polls": 2,
  "recipients": [
    {"phone_number": "+15555550100", "state": "Sent", "error": null}
  ]
}
```

MMS also lists each attachment's name, type, and size. It does not return the base64 payload. Combined raw attachment bytes must be at most 900 KB (921,600). Images larger than that are recompressed to JPEG when Pillow is installed. A single source file over 15 MB is refused.

`list_bots` returns only `id`, `name`, `prefix`, `is_default`, and `enabled`.

## Tests

```bash
.venv/bin/pip install -e "./mcp[images]"
.venv/bin/python -m unittest discover -s mcp/tests -v
ruff check mcp
```

The tests use `httpx.MockTransport`. They do not call the network.
