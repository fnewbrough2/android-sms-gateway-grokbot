# MMS support

The gateway can **send** and **receive** multimedia messages (MMS) carrying
images, audio, video, and arbitrary binary attachments, in addition to SMS
and Data SMS.

This document covers:
- Enabling MMS on the device
- The `POST /message` shape for sending MMS
- Webhook events for received MMS
- Fetching attachments from a received MMS
- Limits, gotchas, and carrier notes

## Contents

- [MMS support](#mms-support)
  - [Contents](#contents)
  - [Requirements](#requirements)
  - [Setup](#setup)
    - [Grant the default SMS app role](#grant-the-default-sms-app-role)
  - [Sending MMS](#sending-mms)
    - [API](#api)
    - [Attachment sources](#attachment-sources)
    - [Example: send an image](#example-send-an-image)
  - [Receiving MMS](#receiving-mms)
    - [Flow](#flow)
    - [Webhook: `mms:received`](#webhook-mmsreceived)
    - [Webhook: `mms:downloaded`](#webhook-mmsdownloaded)
    - [Message ID and deduplication](#message-id-and-deduplication)
    - [MMS groups](#mms-groups)
    - [Fetching attachment bytes](#fetching-attachment-bytes)
  - [Inbox API](#inbox-api)
  - [Cloud mode](#cloud-mode)
  - [Limits and carrier behavior](#limits-and-carrier-behavior)
  - [Replying into an RCS or MMS group](#replying-into-an-rcs-or-mms-group)
  - [Troubleshooting](#troubleshooting)

## Requirements

- Android 8.0 (API 26) or newer. Android 10+ is recommended.
- A SIM with an MMS-capable plan and a working MMS APN.
- `SEND_SMS`, `READ_PHONE_STATE`, `RECEIVE_MMS`, `RECEIVE_WAP_PUSH` permissions
  granted. These are the same permissions the app already needs for SMS.
- To actively download inbound MMS, the app must be the **default SMS app**
  (see below).

## Setup

### Grant the default SMS app role

Sending MMS from a non-default app is allowed by the platform but many US
carriers (Verizon notably) silently drop those messages. The gateway should
be the default SMS app on any device that is expected to send or receive
real MMS traffic.

From inside the app:

1. Open the **Settings** tab.
2. Tap **Default SMS app**.
3. Accept the Android prompt to change the default.

The same preference shows whether the role is currently held. To hand the
role back to another app (Google Messages, Verizon Messages, etc.) use
Android's own Default apps screen.

Under the hood the app now declares the manifest receivers, activity, and
service required to qualify for the `android.app.role.SMS` role, so the
system can grant it without further configuration.

## Sending MMS

### API

The existing `POST /message` endpoint gains a new mutually-exclusive
content field, `mmsMessage`. Exactly one of `textMessage`, `dataMessage`,
`mmsMessage`, or the deprecated `message` string must be present.

```json
{
  "phoneNumbers": ["+15555550167"],
  "mmsMessage": {
    "subject": "Optional subject line",
    "text": "Optional text body shown alongside attachments",
    "attachments": [
      {
        "contentType": "image/jpeg",
        "name": "photo.jpg",
        "data": "<base64-encoded bytes>"
      }
    ]
  },
  "simNumber": 1,
  "withDeliveryReport": true,
  "priority": 100
}
```

Field reference:

| Field                       | Type           | Required    | Notes                                                                    |
| --------------------------- | -------------- | ----------- | ------------------------------------------------------------------------ |
| `phoneNumbers`              | `string[]`     | yes         | Recipient MSISDNs. E.164 format strongly recommended.                    |
| `mmsMessage.subject`        | `string`       | no          | Optional MMS subject.                                                    |
| `mmsMessage.text`           | `string`       | no          | Optional text/plain body part. Can coexist with attachments.             |
| `mmsMessage.attachments[]`  | `Attachment[]` | conditional | At least one of `text` or `attachments` must be present.                 |
| `attachments[].contentType` | `string`       | yes         | e.g. `image/jpeg`, `image/png`, `audio/amr`, `video/mp4`.                |
| `attachments[].name`        | `string`       | no          | Suggested filename, forwarded as Content-Location + Content-Type `name`. |
| `attachments[].data`        | `string`       | yes         | Base64-encoded bytes.                                                    |

Other top-level message fields (`simNumber`, `withDeliveryReport`,
`priority`, `ttl`/`validUntil`, `isEncrypted`, `id`) behave the same way
they do for SMS.

Response is the same `Accepted` shape as SMS, with the request echoed back
including the stored `mmsMessage` content:

```json
{
  "id": "PyDmBQZZXYmyxMwED8Fzy",
  "deviceId": "...",
  "state": "Pending",
  "isEncrypted": false,
  "mmsMessage": { "...": "..." },
  "recipients": [
    { "phoneNumber": "+15555550167", "state": "Pending", "error": null }
  ],
  "states": {}
}
```

### Attachment sources

Attachments are provided inline as `data` (base64-encoded bytes):

- `data`: inline base64 bytes. For very large payloads, consider hosting the
  media elsewhere and sending it as a single-part text message containing a
  link, or keep the payload under a few hundred KB.

### Example: send an image

```sh
B64=$(base64 -w0 < photo.jpg)
curl -u "<user>:<pass>" -H 'Content-Type: application/json' \
  -d "{
    \"phoneNumbers\":[\"+15555550167\"],
    \"mmsMessage\":{
      \"text\":\"Say hi\",
      \"attachments\":[{
        \"contentType\":\"image/jpeg\",
        \"name\":\"photo.jpg\",
        \"data\":\"$B64\"
      }]
    }
  }" \
  http://<device_ip>:8080/message
```

## Receiving MMS

### Flow

1. The carrier delivers a WAP-push notification over SMS. The app
   parses it and emits the `mms:received` webhook (metadata only — the
   message body is not yet downloaded).
2. If the app is the default SMS app, it calls
   `SmsManager.downloadMultimediaMessage()` to fetch the full PDU from the
   carrier's MMSC over the dedicated MMS APN.
3. Once the PDU is downloaded and parsed, the gateway:
   - Saves each non-SMIL attachment to private storage under
     `<appData>/files/mms-in/<sha256(inbox message id)>/<partId>`.
   - Inserts an `incoming_messages` row (type `MMS_DOWNLOADED`).
   - Emits the `mms:downloaded` webhook carrying part metadata and, for
     parts within the inline limit, the base64 bytes.

If the app is *not* the default SMS app, step 2 is handled by whichever
app is default; once that app writes the message into `content://mms`,
the gateway's content observer picks it up and step 3 runs as usual.

### Webhook: `mms:received`

Fired on the incoming WAP-push notification, before the content has been
downloaded.

```json
{
  "event": "mms:received",
  "payload": {
    "messageId": "mms-header:a1b2c3d4e5f60718293a4b5c",
    "sender": "+15555550199",
    "recipient": "+15555550167",
    "simNumber": 1,
    "transactionId": "T0123abcd",
    "subject": "Photos",
    "size": 43210,
    "contentClass": "IMAGE_BASIC",
    "receivedAt": "2026-04-20T17:31:00.000+00:00"
  }
}
```

### Webhook: `mms:downloaded`

Fired once the content has been retrieved and stored. Attachments are
included inline as base64 (`data`) when they are within the inline limit
(see [Limits and carrier behavior](#limits-and-carrier-behavior)); larger
attachments are reported with their metadata only and must be fetched from
the gateway.

```json
{
  "event": "mms:downloaded",
  "payload": {
    "messageId": "mms:9f86d081884c7d659a2feaa0c55ad015a1b2",
    "sender": "+15555550199",
    "recipient": "+15555550167",
    "simNumber": 1,
    "subject": "Photos",
    "body": "Hi! Here's the photo.",
    "attachments": [
      {
        "partId": 3,
        "contentType": "image/jpeg",
        "name": "photo.jpg",
        "size": 38421,
        "data": "<base64>"
      }
    ],
    "receivedAt": "2026-04-20T17:31:14.000+00:00"
  }
}
```

### Message ID and deduplication

`mms:received` and `mms:downloaded` build their ids from the same key, and only the prefix differs:

1. **Carrier `Message-ID`**, hashed when the MMS carries it.
2. **`transaction-id`**, hashed when the `Message-ID` is absent.
3. **Content digest**, when neither header is present. For `mms:downloaded` it is the first 16 bytes of the SHA-256 of the sender, timestamp, subject, body, sorted recipients, sorted attachment metadata (type, name and size) and the Android thread id. Attachment bytes, the provider row id and part ids are left out. Recipients include To and Cc, because both are members of the conversation. The thread id keeps two conversations apart when they share a second and the same text. For `mms:received` it is the first 12 bytes of the SHA-256 of the sender, timestamp, subject, size, content class and SIM subscription id. Two notifications compare equal only when these ids match.

| Event | Prefix | Key | Total length |
| --- | --- | --- | --- |
| `mms:received` | `mms-header:` | 24 hex digits | 35 characters |
| `mms:downloaded` with a carrier key | `mms:` | 24 hex digits | 28 characters |
| `mms:downloaded` with a content digest | `mms:` | 32 hex digits | 36 characters |

When the notification and the downloaded row carry the same carrier `Message-ID`, the hex after `mms-header:` and `mms:` matches, so the two events can be paired. Pairing is unavailable when either side falls back. The same string is the webhook `messageId`, the cloud upload id, the `id` from `GET /inbox`, and the attachment key.

Deduplicate on `deviceId` plus `messageId`. The content digest is a hash, not a unique identity: two different MMS with the same sender, recipients, timestamp, subject, body and attachment metadata collide, and the second is treated as already processed. Messages saved before 1.8.0 keep their older `mms:<hash>` id. Attachment downloads still accept that older id.

### MMS groups

An MMS with more than one other person belongs to a group. `mms:downloaded` then also has:

| Field | Meaning |
| --- | --- |
| `conversationKey` | `mms-thread:` and the thread number of Android's message store. It stays the same for the group on this phone. |
| `conversationTitle` | The names of the members from your contacts, or their numbers, in alphabetical order, for example `Ada, Ben`. |
| `isGroupConversation` | `true` |
| `replyCapable` | `true` when a reply into the group is possible right now. |

A group [routing rule](../README.md#routing-rules) matches this key or title, like for an RCS group.

The name that you gave the group is not in the MMS, only in the notification of the messaging app. With RCS from Google Messages turned on, the app compares the two. Once two messages in a row came both ways with the same number and text, it knows which conversation the MMS group is. From the next message on, a rule with the group's own name matches too, and [replies](#replying-into-an-rcs-or-mms-group) with the `mms-thread:` key go into the group. When someone sends the same text to several groups at once, that message doesn't count.

The app needs the phone's own number to tell a group of three from a chat with one person. If the SIM card doesn't know it, a message with only one recipient counts as a chat with one person.

### Fetching attachment bytes

To avoid base64-inflated webhook payloads you can fetch attachments on
demand. Authenticate with the same credentials used for the rest of the
API.

```sh
curl -u "<user>:<pass>" \
  http://<device_ip>:8080/inbox/<messageId>/attachments/<partId> \
  -o photo.jpg
```

`<messageId>` is the `messageId` from the `mms:downloaded` payload. That is
also the `id` from `GET /inbox` and the id used by the cloud inbox upload.
Messages saved before 1.8.0 remain addressable by their earlier `mms:<hash>` id.

`Content-Type` reflects the attachment's MIME type; `Content-Disposition`
carries the original filename when one was present.

This is also the only way to get the bytes of an attachment that exceeds the
inline limit: those are stored on the device, but not inlined into the
webhook payload.

Required auth scope: `inbox:read`.

## Inbox API

`GET /inbox` — list received messages with optional attachment metadata.

Query parameters:

| Parameter            | Type      | Default | Description                                                      |
|----------------------|-----------|---------|------------------------------------------------------------------|
| `type`               | `string`  | —       | Filter by message type (`SMS`, `MMS`, `MMS_DOWNLOADED`, etc.).   |
| `limit`              | `integer` | `50`    | Max results (1–500).                                             |
| `offset`             | `integer` | `0`     | Result offset for pagination.                                    |
| `from`               | `string`  | epoch   | ISO-8601 start of date range.                                    |
| `to`                 | `string`  | now     | ISO-8601 end of date range.                                      |
| `deviceId`           | `string`  | —       | Must match the device's own ID if provided.                      |
| `includeAttachments` | `boolean` | `false` | When `true`, includes per-message attachment metadata (partId, name, size, contentType). |

By default attachment metadata is omitted to avoid unnecessary I/O on large
result sets. Attachments are always available individually via the
dedicated endpoint below.

Default response (attachments excluded):

```json
[
  {
    "id": "mms:9f86d081884c7d659a2feaa0c55ad015a1b2",
    "type": "MMS_DOWNLOADED",
    "sender": "+15555550199",
    "recipient": "+15555550167",
    "simNumber": 1,
    "contentPreview": "Hi! Here's the photo.",
    "createdAt": "2026-04-20T17:31:14.000+00:00",
    "attachments": []
  }
]
```

Pass `?includeAttachments=true` to include attachment metadata:

```json
[
  {
    "id": "mms:9f86d081884c7d659a2feaa0c55ad015a1b2",
    "type": "MMS_DOWNLOADED",
    "sender": "+15555550199",
    "recipient": "+15555550167",
    "simNumber": 1,
    "contentPreview": "Hi! Here's the photo.",
    "createdAt": "2026-04-20T17:31:14.000+00:00",
    "attachments": [
      {
        "partId": 3,
        "name": "photo.jpg",
        "size": 38421,
        "contentType": "image/jpeg"
      }
    ]
  }
]
```

- `GET /inbox/{messageId}/attachments/{partId}` — raw attachment bytes.

All endpoints are available in both Local and Cloud modes.

## Cloud mode

The cloud pull protocol (`GET /message`) accepts the same `mmsMessage`
object inside a `Message` payload. When the device pulls a cloud-queued
MMS, it composes the PDU locally and sends it via the same code path used
for local-server requests. State transitions (Processed / Sent / Failed)
are reported back to the cloud identically to SMS.

## Limits and carrier behavior

- **Inline attachment limit.** A received attachment is inlined (base64) into
  the `mms:downloaded` webhook payload and into cloud inbox uploads only when
  it is not larger than the *Max inline attachment size* setting — 1 MiB by
  default, `0` disables inlining completely. Change it in
  *Settings → Inbox*, or through the API:
  `PATCH /settings {"receiver":{"mms_max_inline_attachment_bytes":1048576}}`
  (scope `settings:write`; the value is the maximum **raw** size of a part,
  the inlined base64 is about 4/3 of it). Larger attachments are stored on
  the device, reported with their metadata only, and must be fetched with
  `GET /inbox/<messageId>/attachments/<partId>`. In cloud mode they are not
  uploaded to the server at all.
- **Request limit of a bot.** Bots also have a limit for the whole request, 1 MiB by
  default. When a request would be larger, the largest attachments are sent
  without `data` and with `"dataOmitted": true`.
- **PDU format.** The gateway composes PDUs with AOSP's reference
  `PduComposer` (ported from klinker-apps's `pdu_alt`, Apache-2.0), so
  the output matches Google Messages' format and is accepted by every
  MMSC we've tested.
- **Body type.** `multipart/related` is used automatically; Content-Type
  parameters `type` and `start` reference the first text part so recipient
  clients render text + attachments correctly even without SMIL.
- **Size.** Carriers impose per-message PDU limits, typically 300 KB to
  1.2 MB. Verizon accepts up to ~1.2 MB in practice; T-Mobile and AT&T
  are similar. Large attachments (video) should be downscaled before
  sending.
- **From.** The gateway uses the WSP `insert-address-token` so the MMSC
  fills in the sender's MSISDN — the approach AOSP and Google Messages
  both use. If your carrier rejects insert-address-token, pass an
  explicit From via `SubscriptionsHelper.getPhoneNumber()` and the sender
  will fall back to that MSISDN.
- **Self-send.** Some carriers (Verizon included) silently drop MMS
  addressed to the sender's own MSISDN. Use a second number for
  round-trip testing.
- **Recipient parser.** Once a recipient's messaging app rejects a
  malformed PDU, some MMSCs enter a backoff window (5–60 min) before
  re-pushing. If you're iterating on PDU issues, test against multiple
  recipient numbers/carriers to avoid getting stuck on one backoff.

## Replying into an RCS or MMS group

Google Messages and Samsung Messages put a Reply action on a conversation notification. While that notification is still posted, the app keeps the reply action in memory. It is not written to disk, and it is dropped when the notification is removed or after 30 minutes, whichever comes first.

The inbound webhook for that message includes:

| Field | Meaning |
| --- | --- |
| `conversationTitle` | The thread title. A group title matches a routing rule ignoring case and extra spaces. |
| `isGroupConversation` | `true` for a group thread. |
| `conversationKey` | Stable id for this notification, usually the conversation shortcut. |
| `replyCapable` | `true` when a direct reply is cached right now. |

These fields are added only when the app has them. Older fields (`sender`, `message`, `isGroup`, `groupName`, and the rest) stay as they are. The request is still signed with HMAC-SHA256 over the exact body.

There are two ways to reply. In both, the reply is typed into the notification on the phone.

### In the bot's answer

This works in every mode, also with only the Cloud server on. Turn on **Let this bot reply** in the bot's settings, or set `"autoReplyEnabled": true` in the config file. It is off by default. The bot then answers the webhook request itself with a 2xx status and JSON:

```json
{ "reply": "On my way" }
```

```json
{ "reply": { "text": "On my way", "smsFallback": true } }
```

- The text goes into the conversation that the message came from. The bot can't choose another conversation or number.
- `smsFallback` is optional. With `true`, the text is sent as an SMS to the sender when the conversation has no open reply, for example because the message was a plain SMS. That never happens in a group, or for a sender without a phone number.
- The answer can have up to 16 KB, and the text up to 4000 characters. Every other answer is ignored: another status, no JSON, an empty reply, or a larger body.
- A reply is tried once. The log in the app says whether it was sent, without its text.
- The bot has to answer the request it got, within its time limit of 30 seconds. An answer that comes later needs the Local Server call below.

### With the Local Server

Reply with the local server (Settings > Advanced). Cloud mode does not carry this call.

```sh
curl -u "<user>:<pass>" -H 'Content-Type: application/json' \
  -d '{"text":"On my way","conversationKey":"conv-family"}' \
  http://<device_ip>:8080/messages/reply
```

`POST /message/reply` is the same call. The scope is `messages:send`.

| Field | Required | Notes |
| --- | --- | --- |
| `text` | yes | Up to 4000 characters. |
| `conversationKey` | no | From the webhook. When you send it, the title is not used to find the conversation. |
| `conversationTitle` | no | Used when you have no key. `Family` and ` family ` match. It has to match one open conversation only. |
| `phoneNumber` | no | Used only when the notification reply is missing or has expired. |

Answers:

| HTTP | `status` | `via` | When |
| --- | --- | --- | --- |
| 200 | `sent` | `remote_input` | The text was typed into the open notification. |
| 200 | `sent` | `sms` | There was no live reply handle, and `phoneNumber` was a real 1:1 number, so the text was queued as an SMS. |
| 400 | `invalid` | | The text is missing, or you gave no key, title or number. |
| 409 | `ambiguous` | | You gave only a title, and several open conversations have it. Send the `conversationKey`. |
| 410 | `expired` | | The handle is gone (dismissed, replaced, or older than 30 minutes) and there is no 1:1 number to fall back to. A group title alone cannot be sent as SMS. |
| 500 | `failed` | | The SMS fallback could not be queued. |

```json
{ "status": "sent", "message": "Sent into the open conversation.", "via": "remote_input", "conversationKey": "conv-family" }
```

```json
{ "status": "expired", "message": "The reply handle for this conversation has expired or the notification was dismissed." }
```

## Troubleshooting

- **Send reports `Sent` but recipient never gets the message.** The MMSC
  accepted our HTTP POST (that's what `Sent` means) but may have dropped
  the message later. Confirm the app is the default SMS app, the
  recipient isn't the sender's own number, and the recipient hasn't
  blocked the sender.
- **`MMS_ERROR_IO_ERROR` on send.** The MMS APN was not available or the
  MMSC returned a non-200. Check mobile data is up and that the active
  APN has type `mms`. The carrier's own SMS app will surface APN
  misconfiguration errors that our app cannot — use it as a sanity
  check first.
- **`MMS_ERROR_INVALID_APN` / `MMS_ERROR_NO_DATA_NETWORK`.** No
  MMS-typed APN configured. Add one through Android's Mobile network →
  Access point names settings, or install the carrier's config profile.
- **Inbound MMS shows as `mms:received` but never transitions to
  `mms:downloaded`.** The app likely isn't the default SMS app, or the
  device dropped the MMS APN while downloading. Check the app's log
  screen for `MMS download failed` entries.
- **An MMS disappears while the webhook says it was delivered.** A dedupe keyed on `messageId` alone can drop a different message whose content hash collides, including one from another phone. Key dedupe on `deviceId` and `messageId`. See [Message ID and deduplication](#message-id-and-deduplication).
- **A large attachment is missing from the `mms:downloaded` payload.** The
  part is larger than the *Max inline attachment size* setting, so only its
  metadata is reported. The bytes are kept on the device — fetch them with
  `GET /inbox/<messageId>/attachments/<partId>` — and the app log screen
  holds a `MMS attachment exceeds the inline limit and was skipped` entry.
- **Inspecting the outgoing PDU for debugging.** With USB debugging
  enabled:
  ```sh
  adb shell run-as me.capcom.smsgateway.grokbot ls files/mms-out
  adb shell run-as me.capcom.smsgateway.grokbot cat files/mms-out/<id>.pdu > out.pdu
  xxd out.pdu | head
  ```
  PDU files are deleted automatically after the `mms:sent` state fires;
  to retain them across sends, flip the cleanup flag in
  `MessagesService.processStateIntent`.
