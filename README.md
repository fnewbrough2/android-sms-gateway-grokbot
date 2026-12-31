# SMS Gateway (Grok Bot)

Text your Grok Bots. This Android app sends the SMS, MMS and RCS messages your phone receives straight to Grok Bot webhooks, with no relay server in between.

- **One number, many bots.** `Atlas: book a table` goes to Atlas, `Juno: call me` to Juno, and everything else to your default bot. A contact or a group can also be mapped straight to a bot, and a prefix still wins inside that chat.
- **SMS, MMS and RCS.** RCS and MMS groups are read from Google Messages and Samsung Messages notifications, if you allow it. Each message is forwarded once. While that notification is on screen, a caller can reply into the thread.
- **A Grok Bot does the setup.** It creates the webhook routine and an encrypted config file with all your bots.
- **Keys stay encrypted**, with a key in the Android Keystore. Requests are signed with HMAC-SHA256 or carry a Bearer token.
- **Filters** on the phone for senders, keywords, short codes and one-time codes.
- **Retries and a log.** Failed deliveries are repeated, and the log shows each request.
- **Android Auto.** The car shows the gateway, your bots and the latest messages, and reads a line aloud when you tap it. With voice chat turned on, a tap also opens a reply card.

It is a modified version of **[SMS Gateway for Android](https://github.com/capcom6/android-sms-gateway)** by Aleksandr Soloshenko (capcom6) and contributors, used under the [Apache License 2.0](LICENSE). It keeps the original's Cloud and Local Server modes for sending messages. This is an independent project, not affiliated with the original's authors, xAI, Google or Samsung.

It installs on Android 8.0 and newer. It is built for Android 17 and was tested end to end on a Samsung Galaxy S23 Ultra with One UI 9.0.

## Quick start

1. **Install the APK** from the [latest release](../../releases/latest). On a Samsung phone, read [the notes on Android 17](#install-on-android-17) first.
2. **Tap Copy Setup Prompt for Grok Bot** on the Grok Bot tab, and paste it into a chat with any of your Grok Bots. The bot asks you for a passphrase, creates the routine and sends you `bots.gbconfig.enc`.
3. **Import `bots.gbconfig.enc`.** Save it to `Documents/GrokBot` on the phone. On the Grok Bot tab, tap **Set Config Folder**, choose that folder, tap **Import** and enter the passphrase.

Now open **Grok Bot setup** on the Home tab, allow access to your messages, send a test ping and tap **Start Service**. Then text the phone from another number, once by SMS and once by RCS, and compare with the **Delivery log**.

The bot's part is also available as [a skill you can install in Grok Bot](docs/GROKBOT_SETUP_SKILL.md).

## Upgrading from 1.7.x to 1.8.0

Your bots, pictures and settings stay when 1.8.0 installs over the app you already have. Do the export first, so you can go back.

1. **Export with keys.** On the Grok Bot tab, tap **Export bots, routes and filters** and choose **With keys, encrypted**. Type a passphrase twice, at least 12 characters. **Without keys** writes a file whose secrets are blank, so it is not a backup of your keys. The steps are under [Export](#export).
2. **Keep the 1.7.1 APK.** Download [sms-gateway-grokbot-v1.7.1.apk](../../releases/download/v1.7.1/sms-gateway-grokbot-v1.7.1.apk) from the [1.7.1 release](../../releases/tag/v1.7.1) and leave that file where you can find it. The app cannot move its data back to 1.7.1, so this file is the way back.
3. **Check the signing key before you install.** 1.8.0 has to be signed with the same key as the 1.7.1 already on the phone. A release APK from the [releases page](../../releases) uses that key. A debug APK from Actions has its own key unless [the signing key](#signing-key) is set up. Android then refuses to install it over 1.7.1. Uninstalling to get past that deletes the bots and their keys. If the keys differ, do not uninstall. Stay on 1.7.1 and get a 1.8.0 build signed with the same key. Only if you accept losing the list of incoming messages, anything waiting to upload, and stored attachments: uninstall, install that 1.8.0 build, and import the encrypted export from step 1. The bots come back from the file. The messages that were already on the phone do not. The same note is in [Install on Android 17](#install-on-android-17).
4. **Install 1.8.0** from the [releases page](../../releases) over the app that is already there. Do not uninstall first.
5. **Prove the upgrade before you import anything.** Open the app, send a test ping, and text the phone once. The bots that were already there should still answer. Import a config only after that works, and only if the file has something the phone does not. Re-importing updates a bot that is already on the phone when the file has the same id, or else the same prefix, such as `Atlas:`. It does not add a second copy of that bot, and it does not remove bots the file never mentions. A bot the phone has never seen is added beside the ones you already have.
6. **Go back if you need to.** Uninstall 1.8.0. That drops the list of incoming messages, anything waiting to upload, and stored attachments. Install the 1.7.1 APK you kept, then import the encrypted file from step 1, the one you made on 1.7.1 before upgrading. Keep that file. An export you make later from 1.8.0 can use the new Message names, and 1.7.1 will refuse those. There is no other way to undo the upgrade.

## Contents

- [Upgrading from 1.7.x to 1.8.0](#upgrading-from-17x-to-180)
- [Install on Android 17](#install-on-android-17)
- [Set up in detail](#set-up-in-detail)
- [Where your messages go](#where-your-messages-go)
- [Bots, rules and filters](#bots-rules-and-filters)
- [Config files and QR codes](#config-files-and-qr-codes)
- [Webhook authentication](#webhook-authentication)
- [What a webhook receives](#what-a-webhook-receives)
- [Delivery log and retries](#delivery-log-and-retries)
- [Android Auto](#android-auto)
- [Limits you should know](#limits-you-should-know)
- [Sending messages: Cloud and Local Server](#sending-messages-cloud-and-local-server)
- [Moving from a Cloudflare relay and MacroDroid](#moving-from-a-cloudflare-relay-and-macrodroid)
- [Companion: outgoing text capture](#companion-outgoing-text-capture)
- [Build and release](#build-and-release)
- [License and attribution](#license-and-attribution)

## Install on Android 17

The app is not in the Play Store, so Android asks a few extra questions:

1. **Auto Blocker (Samsung).** Turn it off while you install: Settings > Security and privacy > Auto Blocker. It blocks every app from outside the Play Store and Galaxy Store. Turn it on again afterwards.
2. **Unknown apps.** Open the APK in My Files or your browser, and allow that app to install unknown apps when Android asks.
3. **Restricted settings.** If a switch is grayed out later, or Android says "Restricted setting", tap the switch once. Then open App info, tap the menu at the top right, and choose **Allow restricted settings**. RCS usually needs this.

The app ID is `me.capcom.smsgateway.grokbot`, so it installs next to the original app. A new release installs over the old one and keeps your bots.

To try a build that isn't released yet, open Actions, choose a run of "Android CI" and download the `sms-gateway-grokbot-debug-…` artifact. Unless [the signing key](#signing-key) is set up, each of these builds has its own key. Android then refuses to install it over another one, and uninstalling deletes the bots and their keys.

## Set up in detail

At its first start, the app creates `Documents/GrokBot` with a short `README.txt` (Android 10 and newer). It needs no storage permission for that.

**Grok Bot setup** on the Home tab has four steps:

1. **Connect your bot.** An imported config file or QR code already did this, see [Config files and QR codes](#config-files-and-qr-codes). To do it by hand, open the routine in Grok Bot, add a webhook trigger, and copy its URL and key. "Paste URL and key from clipboard" also understands a whole `curl` command.
2. **Allow access.**

   | Check | Why |
   | --- | --- |
   | SMS and MMS | Receive and send messages |
   | Notifications | Shows that the gateway runs, or that it needs you |
   | Unrestricted battery | Otherwise Android delays messages while the phone sleeps |
   | Never sleeping apps (Samsung) | One UI's own list, on top of the Android setting |
   | RCS from Google Messages | Opt-in. Needs Notification Access |
   | Contacts (optional) | Finds the phone number behind a contact name in an RCS notification |

3. **Send a test ping.** This sends a real request, signed the same way as a message, and shows the HTTP status and the time it took. An active routine runs once.
4. **Start.** The Cloud server is on by default, so the first start asks you to create an account or sign in. No personal details are needed. If you only want to forward messages to your bots, turn off **Cloud server** on the Home tab and start without an account. The gateway forwards from now on, and after every restart of the phone.

## Where your messages go

- **To your bots:** each message goes from the phone directly to the webhook of the bots it matches. Messages that a filter drops are not sent anywhere.
- **To the Cloud server:** `api.sms-gate.app` belongs to the original project. While the Cloud server is on, the phone is registered there with its model name and, for each SIM, the last 4 characters of its number, carrier name and serial number. Texts that you send through its API pass through it. Incoming messages are uploaded only if you set a passphrase in Settings > Encryption, and then end-to-end encrypted. See its [privacy policy](https://docs.sms-gate.app/privacy/policy/).
- **To nobody else.** The app has no analytics and no ads.

## Bots, rules and filters

The **Grok Bot** tab is the Bot Directory. Each card shows the bot's prefixes, whether its key is stored (**Secured ✓** or **Needs secret**), and its last ping or delivery. On the card you can turn the bot on or off, make it the default, send a **Test Ping** and set a missing key. Tap the card to edit the rest. A webhook from an older version of this app is the first entry.

Each bot has a URL, an auth mode, a key and rules:

- *Text starts with*, for example `Atlas:` or `Juno:`
- *Text contains the word*
- *Sender*: a number, short code or name. End it with `*` to match the beginning.

If a bot has sender rules, the sender has to match. If it has text rules, one prefix or keyword has to match. Every bot whose rules match gets the message. The default bot gets what no other bot matched. A bot without rules gets messages only while it is the default. To copy every message to a bot, use `*` as its sender rule.

A prefix ends where its word ends: `atlas` matches `Atlas: hi` and `atlas, hi`, but not `atlases: hi`.

### Bot pictures

Each bot can have a picture. It shows in the Bot Directory, next to the bot in the list of incoming messages, and in [Android Auto](#android-auto). A bot without one gets a colored circle with its initials.

To set it, tap the bot's card, then **Choose photo** and **Save**. The app needs no permission for this, because Android's photo picker hands over only the photo you pick. It cuts out the center, scales it to 128 × 128 pixels and stores that as WebP, usually 4 to 12 KB. The place, date and camera in the photo are not kept. **Remove** brings the initials back. Deleting a bot deletes its picture.

A config file can bring pictures too, in the field [`avatar`](#make-a-config-file). They are never sent to a webhook or to the Cloud Server.

### Limits per bot

Both are off until you set them in the bot's **Options** or in the config file.

- **Largest number of requests per hour.** The bot gets at most this many requests in any 60 minutes. Test pings and retries count too. More messages wait in the queue and are sent when the hour allows it. Other bots are not held up. For Grok Bot, 180 stays below its [200 runs per hour](#limits-you-should-know).
- **Collect text messages for seconds.** The first text waits this long, up to 60 seconds. Texts for this bot that arrive in that time, SMS and RCS, go out together in one signed request, up to 100 and up to the bot's *Largest request*. You still choose **SMS and RCS received** for the bot. There is no extra event to turn on, and `sms:batch:received` is not one a bot can subscribe to. That is only the name on the combined request, and `payload.messages` is the list of texts. A text that arrives alone is still one `sms:received`. MMS are never collected. Texts that wait for the hourly limit are joined the same way.

A bot that only understands one text at a time ignores the combined request, so teach it that before you turn this on.

### Earlier messages

With **Send earlier messages along** in the bot's **Options**, `sms:received` gets a list `recent` with up to 5 earlier messages of the same conversation from the 24 hours before, oldest first:

```json
"recent": [{ "sender": "+15555550100", "text": "Are you free at 7?", "receivedAt": "2026-12-27T17:31:00.000+00:00" }]
```

It is off by default, because the bot then also sees messages that went to another bot. Messages that a filter dropped are never in it. Each text is cut to 300 characters. SMS and RCS messages of the same person are two conversations unless both came without a conversation key. When the request would exceed the bot's *Largest request*, the oldest entries are left out. `recent` is missing when there is nothing to send.

### Routing rules

Grok Bot > **Routing rules** maps a person or a group thread to one bot. The phone decides in this order, for every inbound SMS, MMS and RCS message:

1. **A prefix wins.** `Juno: hi` goes to Juno even when that contact, or that group, is mapped to Atlas.
2. **A contact or group rule.** The message goes straight to the bot on the rule, with no prefix. A phone number matches however it is written: `+15555550100`, `555-555-0100` and `15555550100` are the same number. A group title matches ignoring case and surrounding spaces. A conversation key, when you set one, matches that thread even if the title changes. In a group, the thread rule wins over a contact rule for someone in the group. MMS groups work too, see [MMS groups](docs/MMS.md#mms-groups) for their title and key.
3. **The default bot** gets what matched neither, unless Webhook filters is set to drop unmatched messages.

A rule can be turned off without deleting it. Off rules are ignored. Deleting a bot deletes its rules.

The same rules can live in a config file, as an optional `routes` list. A file that has no `routes` imports exactly as before and leaves the rules on the phone as they are. A file that has `routes` adds or updates those rules and does not delete the others.

### Webhook filters

Grok Bot > **Webhook filters** decides which inbound SMS, MMS and RCS messages wake a bot. The phone checks them in this order:

1. **Blocklist.** A sender (a number, short code or name) or a keyword or prefix drops the message before any webhook is sent. `promo` matches `Promo` and not `promotion`.
2. **Recent replies.** When **Ignore recent replies** is on, a message that repeats a text this phone sent in the last two minutes, to that same number, is dropped. That stops a loop when your own number is mapped to a bot and the bot texts back.
3. **Allowlist, prefix, or routing rule.** An allowlist entry, a bot prefix such as `Atlas:`, or a contact or group rule sends the message on. An allowlist entry with no other match goes to the default bot.
4. **Unmatched messages.** **Send them to the default bot** is the default and keeps the previous behavior. **Drop them** sends no webhook, so a personal or promo text that names no bot and matches no rule stays on the phone.

A rule can be turned off without deleting it. Off rules are ignored. The same settings can live in the optional `filters` object: `unmatchedPolicy` (`route_to_default_bot` or `drop_unmatched`), `ignoreSelfEcho`, and `rules`. A file with no `filters` imports exactly as before. A `filters` object that omits `rules` leaves the webhook filter rules on the phone as they are. `[]` adds none and deletes none.

**Message filters** (Grok Bot > Filters) still run before that and can drop one-time codes, short codes, and the sender and keyword lists saved there. Nothing is filtered until you turn it on. Dropped messages are still listed in the app, but no bot, webhook or cloud inbox gets them.

Prefer numbers to names in sender rules. An RCS sender who is not in your contacts can choose the name that the notification shows.

## Config files and QR codes

The **Grok Bot** tab imports a whole set of bots at once:

- **Import File** opens a `.gbconfig`, `.gbconfig.json` or `.gbconfig.enc` file.
- **Scan QR** reads the same content from a QR code. Only this button asks for the camera, and nothing else in the app uses it.
- You can also tap the file in Google Drive or My Files and choose this app.

A preview shows which bots are new or updated before anything changes. Every import is a merge:

- A bot in the file updates the bot with the same `id`, or else the one with the same prefix.
- A bot without a `secret` in the file keeps the key that is stored on the phone. If its address changes at the same time, the preview says so, because the stored key will be sent to, or used for, the new address.
- Bots and settings that the file doesn't mention stay as they are. Only the default moves when the file names another default bot.
- A bot without an `avatar` in the file keeps the picture that is on the phone.
- A new bot without a key is marked **Needs secret**. Tap **Set secret** to enter it.

### Export

**Export bots, routes and filters** on the Grok Bot tab writes a config with everything that this phone has, including the bot pictures. You choose the place in Android's file dialog, for example Google Drive. The app never exports by itself, and never into `Documents/GrokBot`.

- **Without keys** writes `grok-bots.gbconfig`. Every `secret` in it is empty. The file is still private: it has the webhook addresses, phone numbers, group names and filters in readable form.
- **With keys, encrypted** writes `grok-bots.gbconfig.enc` with the passphrase you type twice, at least 12 characters. Use it as a backup or to move to a new phone. The file has the format described under [Make a config file](#make-a-config-file), so `tools/gbconfig_gen.py verify` reads it too.

Imported on the same phone, an export updates the bots it came from. App versions before 1.3 import it as well, but ignore the fields that are new, and refuse a bot with the auth mode `legacy-smsgate`. Versions before 1.5 ignore pictures, and refuse files over 256 KB, which an export with many pictures can reach.

### Config Sync

The app can look for new configs itself. In the **Grok Bot** tab:

1. Tap **Set Config Folder**. Android's folder picker opens in `Documents/GrokBot`, which the app created at its first start. If you deleted the folder, create it again.
2. Tap **Use this folder** and allow the access. It is read-only and survives restarts.
3. Put `bots.gbconfig.enc` into the folder, by USB, a sync app or a download.

Each time you open the tab, the app reads the folder. If the file is new or changed, a banner says **Updated bot config found in Documents/GrokBot — Tap to review & import**. It leads to the passphrase and the preview described above. The **×** hides it until the file changes. **Sync Now** offers a hidden file again.

The gear opens the settings. There you can change the folder or save one **Config Sync URL**, a direct `https://` link to such a file. The app fetches it only when you tap **Sync Now**. The link is stored encrypted because it can contain a token. A link to a preview page, such as the normal share link of Google Drive, doesn't work.

Nothing is ever imported without your confirmation in the preview.

### The standard place for bot configs

Any Android app that works with these bots can use the same folder, so that one file sets up all of them:

| | |
| --- | --- |
| Folder | `Documents/GrokBot/` in the shared storage |
| Encrypted file | `bots.gbconfig.enc` |
| File without encryption | `bots.gbconfig.json`, for configs without keys |

An app that follows the convention:

1. Gets read access from the user with `ACTION_OPEN_DOCUMENT_TREE`, starting at `primary:Documents/GrokBot` (`EXTRA_INITIAL_URI`), and keeps it with `takePersistableUriPermission` and `FLAG_GRANT_READ_URI_PERMISSION`. It needs no storage permission.
2. Reads one file, the first that exists: `bots.gbconfig.enc`, `bots.gbconfig.json`, any other `*.gbconfig.enc`, any other `*.gbconfig.json`. Upper and lower case don't matter. Of several other names, the newest file counts. A copy that a download app renamed to `bots.gbconfig (1).enc` doesn't match.
3. Rejects files over 4 MB. Version 1.5 allowed 2 MB, and before that the limit was 256 KB.
4. Compares the SHA-256 of the file with the last import and stays quiet if it is the same.
5. Shows what would change and imports only after the user agrees. Other apps with storage access can write to this folder too, so a file in it is not trusted just because it is there.
6. Never changes a config in the folder. This app adds only a `README.txt`, once.

For a download address, the same limits apply, and only `https://` is allowed, also after a redirect.

### Make a config file

[`tools/gbconfig_gen.py`](tools/gbconfig_gen.py) needs Python 3. Write the bots into a JSON file:

```json
{
  "version": 1,
  "bots": [
    {
      "id": "atlas",
      "name": "Atlas",
      "prefix": "atlas:",
      "webhookUrl": "https://example.com/webhook",
      "authMode": "bearer",
      "enabled": true,
      "isDefault": false
    }
  ],
  "filters": {
    "allowedSenders": [],
    "dropOtp": false,
    "dedupWindowSeconds": 30,
    "unmatchedPolicy": "route_to_default_bot",
    "ignoreSelfEcho": false,
    "rules": [
      {"action": "block", "match": "keyword", "value": "promo"},
      {"action": "allow", "match": "sender", "value": "+15555550102", "label": "Example"}
    ]
  },
  "routes": [
    { "type": "contact", "phone": "+15555550100", "label": "Ada", "bot": "atlas" },
    { "type": "group", "title": "Family", "conversationKey": "conv-family", "bot": "atlas", "enabled": true }
  ]
}
```

`authMode` is `hmac-sha256`, `bearer` or `legacy-smsgate`. An empty `allowedSenders` allows everyone. `routes` and `filters.rules` are optional. `bot` is the bot's `id`. Leave `routes` or `filters` out and an older file still imports. The keys go into a second file, `{"atlas": "whk_…"}`.

A bot can have these optional fields. Without them, a new bot gets the default and a bot on the phone keeps its setting:

| Field | Default | Meaning |
| --- | --- | --- |
| `autoReplyEnabled` | `false` | [Types the reply in the bot's answer into the conversation](docs/MMS.md#in-the-bots-answer) |
| `maxDeliveriesPerHour` | `0`, no limit | [Requests in any 60 minutes](#limits-per-bot), up to 3600 |
| `coalesceWindowSeconds` | `0`, off | [Collects texts into one request](#limits-per-bot), up to 60 seconds |
| `includeRecent` | `false` | [Adds the last messages of the conversation](#earlier-messages) |
| `maxBodyBytes` | `1048576` | Largest request in bytes, 16384 to 52428800 |
| `events` | `sms:received`, `mms:downloaded` | What the bot gets. The [schema](schemas/gbconfig.v1.schema.json) lists all of them |
| `senders`, `keywords` | empty | The bot's [rules](#bots-rules-and-filters). `[]` removes the ones on the phone |
| `morePrefixes` | empty | Prefixes beside `prefix`. With this list, the bot has exactly these |
| `avatar` | none | The bot's [picture](#bot-pictures) as a data URI: `data:image/webp;base64,…`, `data:image/jpeg;base64,…` or `data:image/png;base64,…`, up to 64 KB before base64. The app scales it to 128 × 128 pixels. `""` removes the picture on the phone |
| `voiceIntro` | none | A spoken introduction, `data:audio/ogg;base64,…` or `data:audio/mpeg;base64,…`, up to 64 KB before base64. Android Auto plays it when the bot is tapped, and the Bot Directory has a preview button. Without a clip, or when the clip cannot be played, the same sentence is read aloud. `""` removes the introduction on the phone. A clip that is too large or not Ogg or MPEG is left out, and the bot is still imported |

`replyRelay` is optional and sits next to `bots`, not inside one. Without it, an older file imports as before. `url` is where the phone asks for the bot's answer after a spoken reply. `secret` is the key for that request. The app stores it in the Android Keystore. Settings has the same two fields, so a relay can be changed without a new file. The voice-reply card stays off until **Android Auto Voice Chat** is turned on.

A file with a damaged or too large `avatar` is refused as a whole, and nothing changes on the phone.

`filters` can also have the lists `blockedSenders`, `blockedKeywords`, `requiredPrefixes` and `requiredKeywords`, and `dropShortCodes`. They are the ones under Grok Bot > Filters. A list in the file replaces the one on the phone.

```bash
python3 -m venv .venv && .venv/bin/pip install -r tools/requirements.txt

# Without keys
.venv/bin/python tools/gbconfig_gen.py plain bots.json -o bots.gbconfig.json

# With keys, encrypted. Asks for a passphrase of at least 12 characters.
.venv/bin/python tools/gbconfig_gen.py encrypt bots.json --secrets keys.json -o bots.gbconfig.enc --qr bots.png

# Check a file like the app does
.venv/bin/python tools/gbconfig_gen.py verify bots.gbconfig.enc
```

Send the passphrase another way than the file, and delete `keys.json` afterwards. A QR code of an encrypted config is only as safe as its passphrase, since anyone can photograph it and try passphrases offline. A long one makes that hopeless. The tool warns when a code gets too dense to scan well. It leaves pictures and spoken introductions out of QR codes, because one is larger than a whole code.

The encrypted file is JSON: PBKDF2-HMAC-SHA256 with 600,000 rounds makes the key from the UTF-8 passphrase, and AES-256-GCM encrypts the config. The app and the tool are tested against [the same files](app/src/test/resources/gbconfig).

The app decrypts in memory, moves the keys into the encrypted storage and overwrites its buffers. Keys are never logged or written to disk in plain text. The text field and the JSON parser of Android make short-lived copies that no app can overwrite. They stay in the app's own memory until Android reuses it.

## Webhook authentication

Each bot and each registered webhook has its own mode. The default for webhooks registered through the API is under Settings > Webhooks.

| Mode | Headers | Use it for |
| --- | --- | --- |
| `GROKBOT_HMAC` (default) | `X-Hub-Signature-256: sha256=<hex HMAC-SHA256(body, key)>` | Receivers that check a GitHub-style signature. The key never leaves the phone. |
| `BEARER` | `Authorization: Bearer <key>` | Receivers that expect the key itself. HTTPS protects it on the way. |
| `LEGACY_SMSGATE` | `X-Signature`, `X-Timestamp` | Receivers written for the original app |

> **Grok Bot documents only the Bearer header.** [Its page on routine triggers](https://docs.grok.com/grok-bot/routine-triggers) (as of December 8, 2026) does not mention `X-Hub-Signature-256`. The test ping shows which one your routine takes: if the signature is refused with 401 or 403, choose **Bearer token** and send the ping again.

The signature covers the exact bytes of the request body. Redirects are not followed, so a key is never passed on to another address. Keys are encrypted with AES-256-GCM. The encryption key is in the Android Keystore and can't be copied off the phone, so backups don't contain usable secrets, and a new phone needs them entered or imported again. The encryption passphrase and the logins for the Cloud and Local Server are stored the same way.

## What a webhook receives

```json
{
  "deviceId": "SM-S918U",
  "event": "sms:received",
  "id": "Ey6ECgOkVVFjz3CL48B8C",
  "webhookId": "LreFUt-Z3sSq0JufY9uWB",
  "payload": {
    "messageId": "abc123",
    "message": "Atlas: are we still on for tonight?",
    "sender": "+15555550167",
    "phoneNumber": "+15555550167",
    "recipient": "+15555550121",
    "simNumber": 1,
    "receivedAt": "2026-12-22T19:07:03.000Z",
    "source": "sms_received",
    "routedBy": "prefix"
  }
}
```

- `deviceId` is the phone model, or the ID from Cloud or Local Server mode once you have used one of them.
- `source` is `sms_received` for SMS and `rcs_notification` for messages read from Google Messages or Samsung Messages.
- `routedBy` is why this bot got the message: `prefix`, `keyword_rule`, `sender_rule`, `contact_rule`, `group_rule`, `allowlist` or `default`. Webhooks registered through the API don't have it.
- RCS messages can also have `senderName`, `isGroup`, `groupName` and `hasMedia`. `sender` is the contact's name when no number is known.
- Group and RCS notifications add `conversationTitle`, `isGroupConversation`, `conversationKey` and `replyCapable`. They are omitted when the message has none of that. The signature is still HMAC-SHA256 over the bytes that are sent, including these fields when they are present. `conversationKey` is what you send to [reply into the thread](docs/MMS.md#replying-into-an-rcs-or-mms-group).
- `mms:downloaded` contains the text and the attachments as Base64. Two limits apply, and you can change both:
  - One attachment: 1 MiB (Settings > Inbox). A larger one is listed without its `data`.
  - One request: 1 MiB (*Largest request* in the bot). If it would be larger, the largest attachments lose their `data` and get `dataOmitted`. Base64 adds a third, so about 750 KB of photos fit.
- Other events: `mms:received`, `message:sent`, `message:delivered`, `message:failed` with a `reason`, `message:cancelled`, `sms:data-received`, `system:ping`, `app:started`. Choose them per bot.
- `message:sent`, `message:delivered`, `message:failed` and `message:cancelled` are the names to use for outgoing messages. The phone sends each of those states twice, once under the new name and once under the older name `sms:sent`, `sms:delivered`, `sms:failed` or `sms:cancelled`, with the same payload. A bot that listens to the older name keeps working. A bot that listens to both gets two requests. Incoming events are unchanged: an SMS or RCS message is still `sms:received`, and an MMS is still `mms:received` or `mms:downloaded`.
- `payload.messageId` is the same string as the message's `id` in the app and in `GET /inbox`, and the key for an MMS attachment. An SMS id looks like `text:` followed by hex. An RCS notification looks like `rcs:` followed by hex. An MMS id looks like `mms:` or `mms-header:` followed by hex. See [MMS](docs/MMS.md#message-id-and-deduplication).

**No doubles.** A plain SMS reaches the app as an SMS and as a Google Messages notification. The app compares sender and text over 30 seconds (Grok Bot > Filters) and forwards it once. The notification waits 3 to 8 seconds so that the SMS or MMS, which contains more, goes first. RCS messages therefore arrive a few seconds late.

## Delivery log and retries

The list of incoming messages shows under each message which bots it was forwarded to and by which rule, or why it was not forwarded: for example a filter, an echo, a second copy, or no bot that listens for it.

Grok Bot > Deliveries lists each request with its time, bot, event, HTTP code, duration and error. Entries are kept for 7 days.

A failed delivery is repeated after 5 s, 10 s, 20 s and so on, up to 6 hours apart and 15 times by default (Settings > Webhooks). Status codes that a repeat can't fix, such as 400 or 413, stop at once. When a bot answers 429 or 5xx, or not at all, its other events wait as well, and other bots go on. **Send again now** and **Retry all failed** start over by hand. The queue survives restarts of the app and the phone.

## Android Auto

The app appears in Android Auto as **Grok Bot Status**, with three lists:

| List | What it shows |
| --- | --- |
| **Status** | The Cloud Server connection, the RCS listener, how many deliveries are pending or failed, and when the last message was forwarded |
| **Bots** | Each bot with its [picture](#bot-pictures) or initials, whether it is on, its deliveries in the last 24 hours and when it was last active |
| **Recent** | The last 10 messages that were forwarded or dropped: the sender's name, the bot or the reason, and how long ago |

Tap a line and the phone reads it aloud in one sentence. Music gets quieter meanwhile, or pauses if its app prefers that. If the line is about a bot, its picture is shown while the phone speaks. A bot with a spoken introduction plays that clip instead, and the sentence is read only when the clip cannot be played. Tapping another line stops the one that is playing. The same button is on each bot in the Bot Directory.

Android Auto hides apps that don't come from the Play Store until you allow them once:

1. On the phone, open the Android Auto settings: Settings > Connected devices > Android Auto. The place differs between phones, so search the settings for "Android Auto".
2. Scroll to **Version** and tap it. Tap **Version and permission info** 10 times, and confirm that you want the developer settings.
3. Open the menu at the top right and choose **Developer settings**.
4. Turn on **Unknown sources**.
5. Disconnect the phone from the car and connect it again. If the app is still missing, look under **Customize launcher** in the Android Auto settings.

**What the status lists never show or say:** message texts, one-time codes, phone numbers, webhook addresses, keys, and the login or address of the server. A sender appears by the name in your contacts, if the app may read them, or by the name that came with the message. Otherwise it is "Unknown sender". A name that contains four or more digits, a web address or something like a key is replaced too, and such a bot is called "Bot 1", "Bot 2" and so on. Names are still visible and audible to everybody in the car, and so are the bot pictures you chose. The initials are made from the name after it was replaced. A voice-reply card is different: it shows the words you speak and the bot's answer, and Android Auto reads the answer aloud.

**Battery and background.** The status lists only run while Android Auto is connected. They read what is already on the phone. While a sentence is spoken, the phone shows a short notification, because Android 15 and newer let only a visible app or a foreground service speak. Only Android Auto and Android itself can connect to the media service.

**Voice chat** is separate and off until you turn on **Settings > Android Auto Voice Chat** and set a **Reply Relay URL**. Tapping a bot still plays its introduction. The phone also shows a message card in the car. Tap Reply, speak, and the words go to that bot as an `auto:voice` webhook. The phone then asks the reply relay for the answer and Android Auto reads it aloud. The relay key is kept in the Android Keystore. The card is removed when the car disconnects. Everybody in the car can hear the reply.

Turn the status lists off with **Settings > Android Auto Status**. The app then disappears from the car. Voice chat has its own switch.

This part has only been tested with automated tests so far, not in a car.

## Limits you should know

- **One-time codes can be 3 hours late, or missing.** Android 17 hides texts that contain a one-time code from apps like this one for 3 hours, and removes the code from the notification. Making this app the default SMS app avoids that, but then Google Messages and its RCS stop working. A normal text that Android mistakes for a code is delayed too.
- **RCS comes from notifications.** The app sees only what Google Messages shows:
  - Nothing arrives while that conversation is open on the screen, or if its notifications are off or hide their content.
  - Photos and files are reported as `hasMedia`, without the file.
  - Very long texts are cut off at about 1,000 characters.
- **Grok Bot limits** each routine to 200 runs per hour, and 300 across all routines. Filters and the [limits per bot](#limits-per-bot) help to stay below that.
- **QR codes** hold about 2,900 characters. That is enough for about seven bots with their keys. Use a file for more, or several codes. Pictures don't fit.
- **Force stop** ends everything until you open the app again. Android works that way.

## Sending messages: Cloud and Local Server

**Cloud server** works as in the original app and is on by default after a new install. Send through `api.sms-gate.app` with the login shown on the Home tab. An update from a version that had it off leaves it off. Push notifications need a Firebase project. This repository has none, so the app keeps a connection to the server open instead and also checks for new messages regularly.

**Local server** offers the same API on port 8080 of the phone. It is off by default. While the phone sleeps, it may answer late. Turn it on in **Settings > Advanced**. The addresses and the login are under "Local Server…" there. Android 17 needs a permission for that and asks for it when the gateway starts. It is worded as access to "nearby devices". The API is described in the app's own `/docs` page. New fields for webhooks are `authMode` and `secret`, which is never returned.

**MCP.** [mcp/README.md](mcp/README.md) is a Python server for Cursor, Claude Desktop, Claude Code, and other MCP clients. It sends SMS and MMS through the Cloud Server or the Local Server and reads delivery status. With the Local Server it also replies into conversations and reads the inbox and the health report. The login stays in environment variables.

**Replies in the bot's answer.** A bot with **Let this bot reply** turned on can answer a webhook with `{"reply": "text"}`. The phone types the text into the conversation that the message came from, also in Cloud mode and in RCS and MMS groups. It is off by default. See [MMS](docs/MMS.md#in-the-bots-answer).

`POST /messages/reply` (and `POST /message/reply`) types a reply into the RCS or MMS notification that is still on screen, using the `conversationKey` or `conversationTitle` from the webhook. The scope is `messages:send`. If that notification is gone, a `phoneNumber` on the request is sent as a normal SMS. A group with no open reply and no number returns HTTP 410. A title that fits several open conversations returns HTTP 409. See [MMS](docs/MMS.md#replying-into-an-rcs-or-mms-group).

`GET /health` reports the battery, the connection and failed messages. It also reports:

- `rcs:notificationAccess` and `rcs:listener`: whether notification access is allowed and Android has connected the listener. With RCS on, a problem is a `warn` with the steps to fix it, including *Allow restricted settings* on Android 17.
- `rcs:lastNotificationAt`: the time of the latest notification from a messaging app, in milliseconds since 1970.
- `webhooks:pending`, `webhooks:failed` and `webhooks:permanentlyFailed`: deliveries that wait, that will be repeated, and that were given up in the last hour.

It needs no login, like in the original app, and contains no messages, numbers or addresses.

For Tailscale, install Tailscale on the phone and use the phone's Tailscale address with port 8080. Only devices in your tailnet can reach that address. This setup has not been tested yet.

The original app trusts the SMSGate project's private certificate authority for every connection. This version doesn't, because it sends keys. If your webhook receiver uses a certificate from that authority, install the authority's certificate on the phone.

More: [MMS](docs/MMS.md), [API](docs/api), [upstream README](docs/UPSTREAM_README.md).

## Moving from a Cloudflare relay and MacroDroid

If you built the same thing with a Cloudflare Worker, MacroDroid or the original app, retire them after the test ping and both test messages have worked. Until then, everything arrives twice.

1. **MacroDroid:** turn off the macro that reads Google Messages. Uninstall MacroDroid if you use it for nothing else.
2. **Original SMS Gateway app:** delete the webhook that points to the Worker, then stop or uninstall the app. If you registered the webhook in your sms-gate.app account, delete it there too. Otherwise it is copied to this app as soon as you use Cloud mode with the same account, and the Worker gets every message again.
3. **Cloudflare:** delete the relay Worker and its secrets.
4. **Grok Bot key:** if the Worker or MacroDroid held the routine's key, create a new key and enter it in the **Grok Bot** tab: tap the bot and paste the key.

## Companion: outgoing text capture

The app forwards messages the phone receives. It does not see the SMS and RCS messages you send. [companion/gmessages-bridge](companion/gmessages-bridge/README.md) is an optional Linux companion that pairs with Google Messages and posts only those outgoing texts to a webhook signed the same way as this app. The gateway stays the path for incoming messages. If the companion stops, the gateway keeps working. It is off until you set it up. The risk notes, the phone-first pairing steps, and the payload are in that README.

## Build and release

| | |
| --- | --- |
| `compileSdk` | 37.2 (Android 17) |
| `targetSdk` | 37 |
| `minSdk` | 26 (Android 8.0) |
| Toolchain | Gradle 9.9.4, Android Gradle Plugin 9.5.3, Kotlin 2.5.0, Java 17 bytecode, JDK 21 |

```bash
sdkmanager "platforms;android-37.2" "build-tools;37.0.0"
./gradlew testDebugUnitTest lintDebug assembleDebug
python3 -m unittest discover -s tools
pip install -e "./mcp[images]"
python3 -m unittest discover -s mcp/tests
python3 -m unittest discover -s companion/gmessages-bridge/tests
(cd companion/gmessages-bridge/worker && node --test logic.test.mjs)
```

[Android CI](.github/workflows/android-ci.yml) runs the same commands for every pull request and every push to `main`, checks the 16 KB alignment of the APK and its native libraries, and uploads the debug APK. A tag that starts with `v` also builds a signed release APK and attaches it to a GitHub release.

### Signing key

Do this once on a computer with Java:

```bash
keytool -genkeypair -v -keystore keystore.jks -alias smsgateway \
  -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 keystore.jks > keystore.txt   # macOS: base64 -i keystore.jks -o keystore.txt
```

In the repository, open Settings > Secrets and variables > Actions, and add:

| Secret | Value |
| --- | --- |
| `KEYSTORE_BASE64` | The content of `keystore.txt` |
| `KEYSTORE_PASSWORD` | The keystore password |
| `KEY_ALIAS` | `smsgateway` |
| `KEY_PASSWORD` | The key password. Same as the keystore password unless you chose another one |

Keep `keystore.jks` and its password in a safe place and out of git. Without them you can't update the installed app. Debug and release builds from CI then use the same key, so each new build installs over the last one.

Release:

```bash
git tag v1.0.0
git push origin v1.0.0
```

## License and attribution

This project is a modified version of **[SMS Gateway for Android](https://github.com/capcom6/android-sms-gateway)**, Copyright (c) Aleksandr Soloshenko and contributors. It was imported from commit [`7c56ca2`](https://github.com/capcom6/android-sms-gateway/commit/7c56ca2) (after v1.80.3). Thank you to everybody who built it. Please report problems with this app here, not to the original project.

The original and the changes are licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE). The changes are listed in [CHANGELOG.md](CHANGELOG.md).
