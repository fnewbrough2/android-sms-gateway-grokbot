# Google Messages bridge

An optional companion for this gateway. It posts the SMS and RCS messages **you send** from the phone. The Android app remains the path for messages the phone **receives**. The app cannot see those outgoing texts, because Google Messages does not hand them to another app.

This companion is receive-only from the gateway's point of view: it never sends a text, and the gateway does not call it. If the bridge, the homeserver, or the relay stops, incoming messages keep arriving through the app. Only outgoing-text capture pauses.

The bridge program itself is [mautrix-gmessages](https://github.com/mautrix/gmessages) at commit `9c9295b99c3d9335878292286f6d8a11db81f003`. This repo does not vendor that program or its config. Upstream config example: [`example-config.yaml`](https://github.com/mautrix/gmessages/blob/9c9295b99c3d9335878292286f6d8a11db81f003/pkg/connector/example-config.yaml). The homeserver is [tuwunel](https://github.com/matrix-construct/tuwunel) v2.1.1. Upstream example: [`tuwunel-example.toml`](https://github.com/matrix-construct/tuwunel/blob/v2.1.1/tuwunel-example.toml).

## Risks

- The bridge stores the Google session cookies in **plaintext** in `data/bridge/`. A copy of `data/`, and every backup archive, is a live login to Messages. Keep the directory and the archives on that machine, mode `600`/`700`, and do not commit them.
- Pairing uses Google's private Messages for Web API. It is not a published API. Google can break it, or invalidate the session, without notice. `scripts/pair.py` says so when it runs.
- Use a **personal** Google account. Do not pair a work account.
- Do not open [messages.google.com](https://messages.google.com) in a browser while this bridge is paired. The bridge will take the session back, and the browser will fight it.
- The homeserver is local and federation is off. It is still a Matrix server that holds your outgoing texts and the contacts the bridge syncs. It listens on `127.0.0.1` only.

## What gets posted

Outgoing texts come from the double-puppet user in `.env`. Incoming text is counted and not posted: the Android gateway remains the source of inbound words, so a stopped bridge does not stop those texts. Pictures and files are the exception in both directions. One-time codes and short codes are not posted. A bare bridge placeholder (`m.notice`, such as "Waiting for attachment ...") is not posted. A catch-up after downtime, a re-pair, or the first chat sync is not posted: an event older than `MAX_EVENT_LAG` seconds (default 10 minutes), or more than that far behind the newest posted outgoing message, is skipped.

Edits of text are posted once, as edits. mautrix-gmessages turns a change to an existing Google message into a Matrix edit (`m.replace`, with the new text in `m.new_content`). The bridge also sets `com.beeper.dont_render_edited` on those events, including updates that did not change the words, so the relay looks at the text. In practice an edit has also arrived as a second ordinary message with the **same timestamp** and a new event id. The relay treats that as an edit of the earlier message in that room. A timestamp of zero is ignored for this guess, so a missing timestamp does not glue unrelated messages together. If the new text is the same as the text already posted, the edit is not posted.

Pictures and files are different. At the pinned bridge commit, a photo starts as an `m.notice` whose body is `Waiting for attachment <name>`. When the bytes are ready, the bridge sends an `m.replace` whose `m.new_content` is `m.image`, `m.video`, `m.audio`, or `m.file`, with an `mxc://` URL, `info.mimetype`, `info.size`, and the file name in `body` or `filename`. A caption, when the bridge merged one, is the body beside a separate `filename`. The same event can also arrive already as media, with no placeholder. The relay downloads that file and posts it once. Replacing a placeholder is a new message, not an edit, because the placeholder was never posted. `replacesPlaceholderId` is the notice's event id. The file is saved under `MEDIA_DIR` (default `data/media`, `/data/media` in Compose) as `YYYY-MM-DD/<event id>.<ext>`, mode `600`. Nothing larger than `MEDIA_MAX_BYTES` (default 25 MB) is kept. A failed or oversized download still posts, with `mediaPath` null and `mediaError` set. The download gives up after about 20 seconds. Files older than `MEDIA_RETENTION_DAYS` (default 14) are deleted at startup and once a day.

A contact's picture is the same download, posted as `gmessages:incoming-media` instead of `gmessages:outgoing`. A sticker arrives as `m.sticker` and uses that same post. Inbound text still posts nothing.

## Layout

| Path | What |
| --- | --- |
| `docker-compose.yml` | tuwunel, mautrix-gmessages, and the relay. Pinned images. Host networking. |
| `.env.example` | Every value you set. Copy to `.env`. |
| `tuwunel/tuwunel.toml` | Homeserver template. Federation off, `startup_netburst_keep = -1`. |
| `relay/relay.py` | Appservice proxy, outgoing filter, SQLite outbox. Python standard library only. |
| `worker/` | Cloudflare watchdog. One alert per outage. |
| `scripts/` | Configure, pair, manager, backup, status, update check. |

Flow: phone, Google, mautrix-gmessages, tuwunel. tuwunel delivers appservice transactions to the **relay**, which proxies them to the bridge. Only after the bridge accepts a transaction does the relay file an outgoing message and POST it.

`scripts/configure.py` generates the bridge config and the appservice registration the first time, with new random tokens. It also writes `data/tuwunel.toml` from the template and `.env`. Tokens stay on later runs. Nothing secret is printed.

Defaults, set before the first start:

- Federation off (`enable = false`, rooms do not federate, the admin room does not federate).
- `startup_netburst_keep = -1`.
- Bridge: `aggressive_reconnect` on, `hacky_stall_detect` off, backfill off, encryption off, logging `info`.
- Provisioning: `allow_matrix_auth` on, so mautrix-manager can use the local Matrix token.
- Every listener is `127.0.0.1`. Compose uses host networking because a user-defined Docker network depends on the host iptables FORWARD chain, and a DROP policy there stops containers from reaching each other.

Ports: tuwunel `18008`, bridge `29336`, relay `29337`.

Pinned images, also printed by `scripts/check_updates.py`:

- bridge `dock.mau.dev/mautrix/gmessages:9c9295b99c3d9335878292286f6d8a11db81f003-amd64` digest `sha256:bc0fe88638d124772cac967dcb18c295d4dfbc76bc770e592299652c5e2e238a` (includes the cookie-persistence fix from upstream PR 219)
- rollback bridge `dock.mau.dev/mautrix/gmessages:v0.2612.0` digest `sha256:41bc790326f43adc3a074b20ee42e4a01cd94dba5cbc51e4a830de13f8a6e7e1`
- tuwunel `ghcr.io/matrix-construct/tuwunel:v2.1.1` digest `sha256:9f6c4e472b63fb0be4c81ad346c32cd596adc9a4370e7b455a7d4c481d869c42`
- relay runtime `python:3.13-alpine` digest `sha256:2dafa4c95926379dcc636436837cce19e084c7c42cf65f141e011529febca06e`

There is no automatic upgrade.

## Setup

On a Linux machine with Docker. `PUID` and `PGID` in `.env` must be your user id (`id -u`, `id -g`).

```bash
cd companion/gmessages-bridge
cp .env.example .env
chmod 600 .env
# Set ROUTER_WEBHOOK_URL and ROUTER_WEBHOOK_SECRET. The secret is the webhook's HMAC key.
pip install -r requirements.txt   # PyYAML, for configure.py and pair.py only
python3 scripts/init.sh
```

`init.sh` writes the configs, starts the three containers, and registers the local Matrix user from `OWNER_LOCALPART` (default `owner`). There is no password. The user exists so the bridge can puppet outgoing messages as `@owner:gmbridge.local`.

Check:

```bash
sudo docker compose ps
curl -s http://127.0.0.1:29337/_relay/health
python3 scripts/pair.py --status
```

## Pairing

**On the phone, open Messages first.** Then the profile picture or the three dots, **Device pairing**, and turn on pairing with the Google account you will use. Keep the phone unlocked and Messages open. Only then sign in through mautrix-manager. If you sign in first, login fails with `PAIR_NO_DEVICES`. Cancel it and start again with the phone ready.

Google removed QR pairing. Pairing is a Google account login plus an emoji you tap on the phone.

mautrix-manager is the upstream login app. A build that can complete Google's browser check is the Linux artifact from [mautrix/manager](https://github.com/mautrix/manager) main at `b95f1cb` (GitHub Actions run `49044058165`, artifact "Linux amd64"). Release v0.2.1 does not include that check.

```bash
# unzip the artifact, then:
sudo chown root:root chrome-sandbox && sudo chmod 4755 chrome-sandbox
# put the binary path in .env as MAUTRIX_MANAGER_BIN
scripts/manager.sh
```

The window opens logged into the local homeserver, with this bridge listed.

1. Phone unlocked, online, Messages open, Device pairing already on.
2. In mautrix-manager: **Google Messages**, then **Google Account**. Sign in with the personal account.
3. The manager shows an emoji. Messages on the phone asks to confirm. Tap the **same emoji**.
4. `python3 scripts/pair.py --status` should show the login connected. The phone lists the bridge under Device pairing, using `BRIDGE_DEVICE_NAME` (default "GrokBot Bridge").

After pairing, the bridge creates rooms for the 10 most recent chats. Nothing old is posted.

The manager only logs in. It does not send Matrix messages, so it is not treated as an outgoing text.

**Cookie fallback**, if the manager cannot run. In a private Firefox window (Chrome's device-bound cookies die within about two hours), open `https://accounts.google.com/AccountChooser?continue=https://messages.google.com/web/config`, copy that request as cURL (bash), save it to a file, and run `python3 scripts/pair.py that-file`. The script shreds the file after submitting it. If Google asks for BotGuard, this path cannot continue; use the manager.

On the phone: leave the Messages beta off, set the app battery to Unrestricted, and keep Messages as the default SMS app.

## Runbook

Restart the bridge when a send stops showing up. That fixes most stalls:

```bash
sudo docker compose restart bridge
curl -s http://127.0.0.1:29337/_relay/health
```

`sudo docker compose logs --tail 50 bridge` (or `relay`, or `tuwunel`). `sudo docker compose stop` keeps `data/`. Start again with `sudo docker compose up -d`.

Re-pair when status says `BAD_CREDENTIALS` or `LOGGED_OUT`. Do the phone step again, then sign in through the manager. `python3 scripts/pair.py --logout` logs the bridge out first if you want a clean login.

**Roll back an image only.** Change the bridge image line in `docker-compose.yml` to the previous digest, then `sudo docker compose up -d bridge`. Do not put an older `data/` back. Migrations do not reverse, and an old database against a new or old binary is how a login gets stuck.

**Kill switch.** On the phone: Messages, Device pairing, remove the bridge device. Optionally `python3 scripts/pair.py --logout` first. Then `sudo docker compose down` and delete `data/bridge/` (the cookies) and `data/manager/` if you used the manager. Deleting `data/` removes the homeserver too. Delete backup archives as well; they hold the same cookies. Unpairing on the phone does not wipe the cookies on disk.

`python3 scripts/check_updates.py` prints whether upstream main or the latest tuwunel release has moved. It does not pull or upgrade.

While the containers are paused for a backup, Docker may mark them unhealthy for about a minute. That is the missed health check, not a failed bridge.

## Backup

`scripts/backup.sh` pauses the containers, writes `gmessages-bridge-YYYY-MM-DD_HHMMSS.tar.zst` under `BACKUP_DIR` (default `~/gmessages-bridge-backups`), checks the archive with `zstd -t`, and keeps the newest 7. The archive is mode `600`. It contains `.env`, the Google session, and `data/media` (the saved pictures and files). Set `BACKUP_EXCLUDE_MEDIA=1` to leave `data/media` out. Do not commit an archive, and do not put it somewhere shared.

Restore onto a new directory, then `sudo docker compose up -d` and `python3 scripts/pair.py --status`. If the cookies were rotated, status shows `BAD_CREDENTIALS`. Re-pair. Do not use a restore as a version rollback.

## Watchdog

`worker/` is a Cloudflare Worker. A Durable Object alarm fires 20 minutes after the last heartbeat and POSTs the outage alert **once**. The next heartbeat produces one recovery notice. Failed deliveries retry for about an hour, then stop. There is no cron trigger.

From `worker/`, after `npx wrangler login`:

```bash
npx wrangler deploy
npx wrangler secret put HEARTBEAT_SECRET
npx wrangler secret put ROUTER_URL
```

`HEARTBEAT_SECRET` is the same string as in `.env`. `ROUTER_URL` is the same webhook URL the relay uses. The webhook secret stays on the relay machine: each heartbeat carries an alert body that the relay has already signed, and the Worker posts those bytes unchanged.

Set `HEARTBEAT_URL` in `.env` to the deployed URL ending in `/v1/heartbeat`, then `sudo docker compose up -d relay`. `python3 scripts/watchdog_status.py` shows the last heartbeat the Worker stored.

The Worker has no account id in the repo. `worker/wrangler.toml` binds the Durable Object only. The hostname comes from the account you logged into when you deployed.

If you remove the companion but leave the Worker, it sends one "no heartbeat" alert and then stays quiet. Delete the Worker when you do not want that.

`node --test logic.test.mjs` in `worker/` checks the one-alert state machine without deploying it.

## Webhook payload

The body is compact JSON. The signature is `X-Hub-Signature-256: sha256=` plus the hex HMAC-SHA256 of the **raw body**, using `ROUTER_WEBHOOK_SECRET`. That is the gateway's `GROKBOT_HMAC` mode. `X-SMSGate-Delivery` is a random id per attempt. Verify the signature before trusting the body.

Outgoing text, event `gmessages:outgoing`:

```json
{
  "id": "7c9e6679-7425-40de-944b-e07fc1f90ae7",
  "webhookId": "gmessages-bridge",
  "deviceId": "gmessages-bridge",
  "event": "gmessages:outgoing",
  "payload": {
    "messageId": "$matrix_event_id",
    "direction": "outgoing",
    "source": "gmessages-bridge",
    "sender": "me",
    "recipient": "+15555550100",
    "recipients": ["+15555550100"],
    "conversationTitle": "Ada",
    "isGroup": false,
    "message": "On my way",
    "msgType": "m.text",
    "hasMedia": false,
    "sentAt": "2026-12-28T18:04:01Z"
  }
}
```

`recipient` is omitted unless the room has exactly one phone number. `recipients` is omitted when none were found. An edit of text adds `"edited": true` and `"replacesMessageId"` set to the `messageId` of the message it changes. The `message` is the new text. A self-test body contains `[bridge relay self-test]` and then `selfTest` is true.

Outgoing picture or file, still `gmessages:outgoing`. `message` is the caption, or `""` when there is none. This is not `edited`, because the placeholder was never posted:

```json
{
  "id": "7c9e6679-7425-40de-944b-e07fc1f90ae7",
  "webhookId": "gmessages-bridge",
  "deviceId": "gmessages-bridge",
  "event": "gmessages:outgoing",
  "payload": {
    "messageId": "$media_event",
    "direction": "outgoing",
    "source": "gmessages-bridge",
    "sender": "me",
    "conversationId": "!room:gmbridge.local",
    "conversationTitle": "Ada",
    "isGroup": false,
    "message": "",
    "msgType": "m.image",
    "hasMedia": true,
    "mimetype": "image/jpeg",
    "fileName": "photo.jpg",
    "sizeBytes": 4,
    "mediaPath": "/data/media/2026-12-28/media_event.jpg",
    "sentAt": "2026-12-28T18:04:11Z",
    "originServerTs": 1766945051000,
    "googleMessageAt": "2026-12-28T18:04:01Z",
    "replacesPlaceholderId": "$notice_event"
  }
}
```

`replacesPlaceholderId` is omitted when the media event was not an edit of a placeholder. On failure, `mediaPath` is null and `mediaError` is `too large`, `HTTP 404`, `download timed out`, or `download failed`.

Incoming picture or file, event `gmessages:incoming-media`. Inbound text does not use this event.

```json
{
  "id": "7c9e6679-7425-40de-944b-e07fc1f90ae7",
  "webhookId": "gmessages-bridge",
  "deviceId": "gmessages-bridge",
  "event": "gmessages:incoming-media",
  "payload": {
    "messageId": "$media_event",
    "direction": "incoming",
    "source": "gmessages-bridge",
    "sender": "+15555550100",
    "senderName": "Ada",
    "conversationId": "!room:gmbridge.local",
    "conversationTitle": "Ada",
    "isGroup": false,
    "caption": "Look",
    "msgType": "m.image",
    "hasMedia": true,
    "mimetype": "image/jpeg",
    "fileName": "photo.jpg",
    "sizeBytes": 4,
    "mediaPath": "/data/media/2026-12-28/media_event.jpg",
    "sentAt": "2026-12-28T18:05:02Z",
    "originServerTs": 1766945102000,
    "googleMessageAt": "2026-12-28T18:04:40Z",
    "replacesPlaceholderId": "$notice_event"
  }
}
```

`sender` is the phone number the bridge put on the ghost (`tel:`). `senderName` is the ghost's display name. `sentAt` and `originServerTs` are the Matrix event time. `googleMessageAt` is the phone's message time when the bridge copied it onto the event, or the placeholder's time when the file arrived as an edit. Give `gmessages:incoming-media` to the same agent as the gateway's inbound post for that person. Match `sender` or `senderName` and a timestamp within about two minutes of the gateway's `receivedAt`. The gateway stays the source of the words. The Android app already includes MMS attachment bytes on `mms:downloaded` (Base64, omitted above 1 MiB). An RCS photo or file is only `hasMedia: true` on `sms:received` with `source: rcs_notification`, without the file. This event is the file for that RCS message, and a second copy of an MMS file. If the bridge is down, the gateway text still arrives and this file does not.

Alert, event `bridge:alert`:

```json
{
  "id": "7c9e6679-7425-40de-944b-e07fc1f90ae7",
  "webhookId": "gmessages-bridge",
  "deviceId": "gmessages-bridge",
  "event": "bridge:alert",
  "payload": {
    "type": "bridge-alert",
    "kind": "bridge-logged-out",
    "source": "gmessages-bridge",
    "message": "Google Messages bridge is logged out.",
    "detectedAt": "2026-12-28T18:20:00Z",
    "bridgeState": "BAD_CREDENTIALS"
  }
}
```

`kind` is one of `bridge-logged-out`, `bridge-reconnected`, `heartbeat-missing`, `heartbeat-recovered`. Logged-out is sent once after 15 minutes in `BAD_CREDENTIALS` or `LOGGED_OUT`, and reconnected once when the bridge is `CONNECTED` again. `heartbeat-missing` is posted by the Worker, not by the relay.

The outbox retries with exponential backoff up to one hour and drops an item after 48 hours.

## Tests

From the repository root:

```bash
python3 -m unittest discover -s companion/gmessages-bridge/tests -v
(cd companion/gmessages-bridge/worker && node --test logic.test.mjs)
ruff check companion/gmessages-bridge
```

The relay tests use a fake bridge and a fake webhook on `127.0.0.1`. They do not post anywhere else.
