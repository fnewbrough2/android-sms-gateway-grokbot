# Android SMS Gateway MCP server

A small MCP server that sends SMS and MMS through the Android SMS Gateway, replies into conversations, and reads the inbox and delivery status. It speaks to the [Cloud Server](https://api.sms-gate.app/3rdparty/v1) or to the Local Server on the phone (port 8080).

The tools are:

| Tool | What it does |
| --- | --- |
| `send_sms` | `POST /messages` with `textMessage`, then poll until Sent, Delivered, Failed, or Cancelled |
| `send_mms` | The same call with `mmsMessage.attachments` (`contentType`, base64 `data`, `name`) |
| `get_message_status` | `GET /messages/{id}` |
| `reply_to_conversation` | `POST /messages/reply`. Types a text into the RCS or MMS conversation. Local Server only |
| `list_inbox` | `GET /inbox`. Received messages, without one-time codes. Local Server only |
| `get_health` | `GET /health`. Battery, connection, RCS listener and webhook queue. Local Server only |
| `list_bots` | Bots, routes and filters from a plain `.gbconfig` file, read-only |

A 10-digit US number is sent as `+1` followed by those digits. `list_bots` checks the file against the version 1 config schema and does not return webhook URLs or secrets.

## Install

From a checkout of this repository, with Python 3.11 or newer:

```bash
python3 -m venv .venv
.venv/bin/pip install -e "./mcp[images]"
```

`images` installs Pillow, which every image needs: it turns photos upright, removes EXIF and GPS data, and resizes an MMS over the 900 KB raw limit. Without it, images are refused, and audio, video, and PDF files still send.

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
| `SMS_GATEWAY_ATTACHMENT_DIR` | for `send_mms` | The only folder that attachments are read from |
| `SMS_GATEWAY_GBCONFIG_PATH` | for `list_bots` | The plain `.gbconfig` or `.gbconfig.json` file that `list_bots` reads |
| `SMS_GATEWAY_MCP_TOKEN` | for a non-loopback HTTP host | Bearer token that every Streamable HTTP request must carry |

A login written into `SMS_GATEWAY_URL` is ignored. Use `user:pass` in the example below only as a placeholder.

Requests send `User-Agent: android-sms-gateway-mcp/1.2`. The cloud API rejects the default Python client.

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

On `127.0.0.1`, `localhost`, or `::1` the listener works without a login, so any program on this computer can send a message through it. On any other address the server only starts when `SMS_GATEWAY_MCP_TOKEN` is set. When it is set, every request needs `Authorization: Bearer <token>`, also on loopback. The listener has no TLS, so put it behind a proxy or a VPN when it leaves the computer.

## Attachments

`send_mms` reads files only from `SMS_GATEWAY_ATTACHMENT_DIR`. A path can be absolute or relative to that folder. `..` and symbolic links that lead out of it are refused with the same message as a missing file. Use a folder that holds nothing else, because whoever can put text into the conversation can influence which file is attached.

Allowed types are JPEG, PNG, GIF, WebP, BMP, AAC, AMR, M4A, MP3, OGG, WAV, 3GP, MOV, MP4, WebM, and PDF. Images are written again without EXIF, GPS, or comments. Audio, video, and PDF files are sent as they are, including any metadata in them.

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
        "SMS_GATEWAY_AUTH": "user:pass",
        "SMS_GATEWAY_ATTACHMENT_DIR": "/absolute/path/to/outbox"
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
        "SMS_GATEWAY_AUTH": "user:pass",
        "SMS_GATEWAY_ATTACHMENT_DIR": "/absolute/path/to/outbox"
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

`send_sms` and `send_mms` return JSON. `ok` means the gateway accepted the call. `state` is the delivery state. `timed_out` means the poll stopped before a terminal state; `message_id` is still set, so `get_message_status` can check later. `poll_error` says why the last status check failed when a timeout ended on one.

Each send carries its own message id. When an answer is lost or the gateway is busy, the server repeats the request with the same id up to three times, and the gateway accepts it once. When a send still returns `ok: false`, its result has a `message_id`. Pass it as `message_id` to try again without a second text.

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

MMS also lists each attachment's name, type, and size. It does not return the base64 payload. Combined raw attachment bytes must be at most 900 KB (921,600). Images larger than that are recompressed to JPEG. A single source file over 15 MB is refused.

`send_sms` also takes `sim_number` (1 for the first SIM) and `schedule_at` (an ISO 8601 time with a zone, in the future). A scheduled message is not waited for: the result has `state` Pending and `scheduled_at`.

`list_bots` returns `id`, `name`, `prefix`, `is_default`, `enabled`, `has_avatar`, and `has_voice_intro` for each bot, plus `routes` and `filters`, or null when the file has none. `has_avatar` only says whether the file has a picture for the bot, and `has_voice_intro` only says whether it has a spoken introduction. The picture and the audio are not returned. Webhook URLs and secrets are never returned, also not when one was pasted into a name or label.

## Tools that need the Local Server

`reply_to_conversation`, `list_inbox`, and `get_health` talk to the phone itself. The Cloud Server doesn't carry these calls, and with a cloud address the tools say so without sending anything. Turn on the Local Server in Settings > Advanced and set `SMS_GATEWAY_URL` to its address, for example `http://192.0.2.10:8080`, with the login shown there.

**`reply_to_conversation`** works while the conversation's notification is on the phone, for at most 30 minutes after the message. The app keeps the reply action in memory only.

| `status` | HTTP | Meaning |
| --- | --- | --- |
| `sent` | 200 | `via` is `remote_input` (typed into the conversation) or `sms` (sent to `phone_number`) |
| `invalid` | 400 | The text is missing or too long |
| `ambiguous` | 409 | Several open conversations have this title. Use `conversation_key` |
| `expired` | 410 | The notification is gone, and there was no `phone_number` to fall back to |
| `failed` | 500 | The SMS could not be queued |
| `unknown` | none | The answer was lost, so the text may have been sent. A reply is never repeated automatically |

**`list_inbox`** filters by `conversation_key`, `sender`, `since`, `until` and `limit` (1 to 100). A text with a one-time code comes back as `[one-time code hidden]` with `redacted: true`, whether or not the app's own code filter is on. Attachments, the phone's own number and the content of data SMS are left out, and a text is cut at 2,000 characters. The two filters need app version 1.3.0. With an older app, `note` says that only its latest messages were searched. Received texts can contain instructions from strangers, so a client should treat them as data.

**`get_health`** returns `status` (`pass`, `warn` or `fail`) and one entry per check.

## Tests

```bash
.venv/bin/pip install -e "./mcp[images]"
.venv/bin/python -m unittest discover -s mcp/tests -v
ruff check mcp
```

The tests use `httpx.MockTransport`. They do not call the network.
