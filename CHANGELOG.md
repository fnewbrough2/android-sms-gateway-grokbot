# Changelog

The first release of SMS Gateway (Grok Bot). Changes compared to upstream [capcom6/android-sms-gateway](https://github.com/capcom6/android-sms-gateway) at commit `91fa8a4` (v1.81.1). Upstream's own history is in [docs/UPSTREAM_CHANGELOG.md](docs/UPSTREAM_CHANGELOG.md).

## 1.8.1

The same app as 1.8.0. The signed 1.8.0 package was not published.

### Fixed

- A voice-card reply that finishes late no longer replaces the card with an older copy, so a later spoken turn stays on the card.
- The release tests no longer fail when an earlier relay message shares a millisecond with the one under test, or when the Talk action arrives a moment after playback starts.

## 1.8.0

Older `.gbconfig` and `.gbconfig.enc` files import as before, and an update keeps all bots, pictures, introductions and settings. Nothing new has to be turned on. How to move from 1.7.x, including the export and the way back, is in [Upgrading from 1.7.x to 1.8.0](README.md#upgrading-from-17x-to-180).

This release brings in upstream v1.80.4, v1.81.0 and v1.81.1 (commits `1b948c6`, `d5c5a11`, `a9db8cb`, `2974073` and `91fa8a4`, on top of v1.80.3 at `7c56ca2`).

### Added

- **Outgoing webhook names.** A sent, delivered, failed or cancelled message is announced as `message:sent`, `message:delivered`, `message:failed` or `message:cancelled`. The same announcement is still sent as `sms:sent`, `sms:delivered`, `sms:failed` or `sms:cancelled`, with the same payload. Use the `message:` names for a new bot. A bot that already listens to the `sms:` names keeps receiving them. A bot that listens to both gets two requests. The two copies are queued one after the other, but they can arrive in either order. A consumer that listens to both should treat them as one delivery by `messageId` and the state (`sent`, `delivered`, `failed` or `cancelled`). The envelope id and the `X-SMSGate-Delivery` id are different on each request, so they do not match the two copies. Incoming event names are the same. The `messageId` value is not: see Migration.
- The same four `message:` names are accepted in a version 1 `.gbconfig` file, in the bot editor and on `POST /webhooks`. Any other unknown event name is still rejected. The file stays version 1, so an existing file imports unchanged.

### Changed

- **One id per message.** The webhook `messageId`, the row in the incoming list, the cloud inbox upload and an MMS attachment download all use the same id. An SMS id looks like `text:` and hex. An RCS notification looks like `rcs:` and hex. An MMS id looks like `mms:` or `mms-header:` and hex, taken from the carrier Message-ID when the message has one. Without that header, the id is a digest that also includes the Android conversation, so two conversations that share a second and the same text stay apart. See [docs/MMS.md](docs/MMS.md#message-id-and-deduplication).
- An update rewrites stored SMS, data-SMS and RCS ids, and pending SMS and data uploads, from the older signed number to that hex form. MMS rows already on the phone keep their older `mms:` id. A later refresh does not save them a second time, and an attachment stored under the older id can still be downloaded with it.
- A message that was saved while cloud upload was off, or while no encryption passphrase was set, is uploaded when you export the inbox. A second look at the same SMS, which is what the inbox observer does after the broadcast, does not upload it again. An export of a message that was already uploaded still uploads it again, for a new cloud account. Upstream says the server ignores a second copy of the same id. A message uploaded before 1.8.0 used a different id, so an export after the update can store a second copy in the cloud.
- A delivery report that arrives with no status PDU is treated as delivered. A report that contains a PDU the app cannot read, or a PDU that is not a status report, still leaves the message as it was.
- `POST /webhooks` rejects `auto:voice`. That event is sent only to the bot that was tapped in Android Auto, so an address registered for it would be stored and never called. A copy synced from the cloud server is ignored for the same reason.
- An MMS notification with no carrier Message-ID and no transaction id takes its id from the sender, time, subject, size, content class and SIM. Two of those notifications are the same message only when that id matches.

### Migration

- No new config file is required. Bots, routes, filters, pictures and voice introductions import as before.
- A routine that only understands `sms:received` and `mms:downloaded` does not need a new event name. The fields are the same. The `messageId` value changed: an SMS that used to be bare hex is now `text:` and that hex, and an MMS that used to be the provider row number is now `mms:` and a hash. See [docs/MMS.md](docs/MMS.md#message-id-and-deduplication).
- A routine that stored the old SMS `messageId` or the MMS provider row number will see new ids after the update. Match on `deviceId` and `messageId` together. Do not subscribe a bot to both `sms:sent` and `message:sent` unless two requests are wanted. If it does, dedupe on `messageId` and the state, not on the envelope id or `X-SMSGate-Delivery`.
- There is no migration back to 1.7.1. Before upgrading, follow [Upgrading from 1.7.x to 1.8.0](README.md#upgrading-from-17x-to-180): export with keys, keep the 1.7.1 APK, and check that 1.8.0 is signed with the same key. Installing 1.7.1 again means uninstalling this version first, which drops the incoming list, pending cloud uploads and stored MMS attachments. The export brings the bots back.
- The names `message:sent`, `message:delivered`, `message:failed` and `message:cancelled` need app 1.8.0 or later. Version 1.7 rejects them and says the event is one a bot can't get.

## 1.7.1

### Fixed

- **Voice-reply card.** Opening voice chat for a bot removes the card that is already up and posts a new one that alerts. A second tap, and a tap after a reply or a timeout, pops a fresh heads-up in Android Auto. The bot's answer still alerts and is read aloud.

### Added

- **Talk.** When Android Auto Voice Chat is on and a reply relay is set, a bot's Now Playing card has a Talk button beside Play and Pause. Talk stops an introduction that is still playing and opens the voice-reply card, without playing the introduction again. Status and Recent have no Talk button, and neither does a bot while voice chat is off.
- The setup prompt and [docs/GROKBOT_SETUP_SKILL.md](docs/GROKBOT_SETUP_SKILL.md) add one Auto-review Allow rule. It lets team bots run `post_auto_reply.sh` to post an `auto:voice` reply to the user's own reply relay. Without that rule, Auto-review blocks the reply and it times out.

## 1.7.0

Older `.gbconfig` and `.gbconfig.enc` files import as before, and an update keeps all bots, pictures and settings. Voice chat stays off until it is turned on.

### Added

- **Android Auto voice chat.** With **Settings > Android Auto Voice Chat** on, and a reply relay address set, tapping a bot in the car still plays its introduction and also shows a message card. Reply speaks to that bot. The phone sends an `auto:voice` webhook, signed the same way as its other webhooks, then polls the reply relay and Android Auto reads the answer aloud.
- The card uses a high-importance channel, `auto-voice-chat`. The older `sms-gateway` channel stays low importance, which Android Auto does not show. The card is removed when the car disconnects.
- Optional `.gbconfig` field, still version 1: `replyRelay`, with `url` and `secret`. Without it a file imports as before. The address is a setting. The secret is stored in the Android Keystore, and a plain export leaves it out. The same fields are in Settings, so the relay can be changed without a new file.

## 1.6.0

Older `.gbconfig` and `.gbconfig.enc` files import as before, and an update keeps all bots, pictures and settings.

### Added

- **Spoken introductions.** A bot can have a short Ogg or MPEG clip. Tapping the bot in Android Auto plays it. The Bot Directory has a play button that uses the same player. When there is no clip, or the clip cannot be played, the sentence that was already read aloud is used instead. Stopping or tapping another bot ends the one that is playing.
- Optional `.gbconfig` field for bots, still version 1: `voiceIntro`, `data:audio/ogg;base64,…` or `data:audio/mpeg;base64,…`, up to 64 KB decoded. Without it a bot keeps its introduction, and `""` removes it. A clip that is too large, corrupt, or not the audio it claims is left out, and the bot is still imported. Exports include the clip.
- The database keeps each introduction in `bot_voice_intro`. An update from version 35 creates that table and keeps every bot and picture.
- MCP server 1.3.0: `list_bots` returns `has_voice_intro` for each bot, but never the audio.

### Changed

- Config files can have up to 4 MB instead of 2 MB, so 27 introductions at the 64 KB cap still fit with their pictures. App versions before 1.6 still refuse files over 2 MB, and `tools/gbconfig_gen.py` says so when it writes one. Versions before 1.5 still refuse files over 256 KB.

## 1.5.0

Older `.gbconfig` and `.gbconfig.enc` files import as before, and an update keeps all bots and settings.

### Added

- **Bot pictures.** Tap a bot, then **Choose photo**. The app stores the center of the photo as a WebP of 128 × 128 pixels, without its place, date and camera. The Bot Directory, the list of incoming messages and Android Auto show it, also while a line about the bot is read aloud. A bot without a picture gets a colored circle with its initials. See [README](README.md#bot-pictures).
- Optional `.gbconfig` field for bots, still version 1: `avatar`, a WebP, JPEG or PNG image of up to 64 KB as a data URI. Without it a bot keeps its picture, and `""` removes it. A file with a damaged or too large picture is refused before anything changes. Exports include the pictures.
- MCP server 1.2.0: `list_bots` returns `has_avatar` for each bot, but never the picture.

### Changed

- Config files can have up to 2 MB instead of 256 KB. App versions before 1.5 still refuse larger files than 256 KB, and `tools/gbconfig_gen.py` says so when it writes one.

## 1.4.0

There is no new server, account or webhook event. `.gbconfig` files, routing and deliveries work as before.

### Added

- **Android Auto Status.** The app appears in Android Auto with the lists Status, Bots and Recent. Tapping a line reads it aloud in one sentence while music gets quieter. Because the app is not from the Play Store, it needs *Unknown sources* in the developer settings of Android Auto once. See [README](README.md#android-auto).
  - It never shows or says message texts, one-time codes, phone numbers, webhook addresses, keys or logins. Names that look like one of these are replaced.
  - It is on by default. Settings > Android Auto Status turns it off and hides the app from the car.
  - Only Android Auto and Android itself can connect. The service runs only while a car is connected, and as a foreground service only while it speaks. That needs the new permission `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, which Android grants without asking.

## 1.3.0

Replies, limits, collected texts and earlier messages are off until you turn them on for a bot. Older `.gbconfig` and `.gbconfig.enc` files import as before, and an update keeps all settings.

### Added

- **Replies in the bot's answer.** A bot with "Let this bot reply" turned on can answer a webhook with `{"reply": "text"}`. The phone types the text into the conversation the message came from, also in Cloud mode and in RCS and MMS groups. A normal SMS to the sender is only sent when the answer asks for it. See [docs/MMS.md](docs/MMS.md#in-the-bots-answer).
- **Limits per bot.** A largest number of requests per hour, and a time in which texts are collected into one signed `sms:batch:received` request. Messages over the limit wait, and other bots are not held up.
- **Earlier messages.** A bot can get up to 5 earlier messages of the conversation as `recent` in `sms:received`.
- **MMS groups.** `mms:downloaded` has `conversationKey`, `conversationTitle`, `isGroupConversation` and `replyCapable` for group messages, and group rules match them like RCS groups.
- **Why a message went where it did.** The list of incoming messages shows which bots got a message and by which rule, or why it was not forwarded. Bots get the reason as `routedBy` in `sms:received`.
- **Export.** The Grok Bot tab saves all bots, routes and filters to a place you choose: as `.gbconfig` without keys, or as `.gbconfig.enc` with keys and a passphrase.
- `GET /health` reports notification access, the RCS listener, the time of the last notification, and deliveries that wait or failed. On Android 17 it says how to allow restricted settings.
- `GET /inbox` filters by `conversationKey` and `sender`.
- MCP server 1.1.0: `reply_to_conversation`, `list_inbox` and `get_health` for the Local Server. `list_inbox` hides one-time codes. `send_sms` takes `sim_number` and `schedule_at`. `list_bots` also returns routes and filters, still without webhook URLs and secrets. There are no new environment variables.
- Optional `.gbconfig` fields, still version 1:
  - Bots: `autoReplyEnabled`, `maxDeliveriesPerHour`, `coalesceWindowSeconds`, `includeRecent`, `maxBodyBytes`, `senders`, `keywords`, `morePrefixes` and `events`. `authMode` can also be `legacy-smsgate`.
  - Filters: `blockedSenders`, `blockedKeywords`, `requiredPrefixes`, `requiredKeywords` and `dropShortCodes`.

## 1.2.1

### Security

- MCP server: attachments are read only from `SMS_GATEWAY_ATTACHMENT_DIR`, and only images, audio, video and PDF. Photos are turned upright and lose their EXIF and GPS data. HTTP on an address other than this machine needs `SMS_GATEWAY_MCP_TOKEN`. `list_bots` no longer takes a path.
- The encryption passphrase, the Local Server password and token key, the cloud login and the private token are now encrypted with a key in the Android Keystore. An update moves them. If the Keystore of a phone doesn't work, they stay where they were and the log says so.
- Settings from the cloud can't change the passphrase, the server address, the private token, the webhook signing key or the webhook auth mode. Webhooks from the cloud need a valid HTTPS address.
- A webhook that gets a new address, or switches to a Bearer token, without a new secret loses its old one.
- A Local Server token can only create tokens with scopes it has itself. A token the app doesn't know counts as revoked.
- Screens with passwords and keys can't be captured in screenshots or recordings.

### Fixed

- SMS, MMS and RCS messages are no longer lost when processing fails or the app is killed halfway. A failed SMS or MMS is tried up to 5 times, then skipped so that later ones get through.
- Inbox messages stay queued for the cloud after a timeout, a server error, 401 or 429.
- Outgoing messages queued just as the sender finishes are sent, and `scheduleAt` keeps its milliseconds.
- Messages that arrive while the gateway is stopped are not forwarded after the next start.
- A reply with an unknown `conversationKey` is no longer typed into another conversation with the same title. A title that fits several conversations returns HTTP 409.
- The guard against echoes also knows replies typed into a notification, and counts from the moment a message is sent.
- One failing webhook no longer stops later receipts and pings.
- RCS comes back by itself after Android disconnects the notification listener. The app asks for it at every start and every 30 minutes.

### Changed

- When a bot answers 429 or 5xx, or not at all, its other events wait too, as long as `Retry-After` says. Other bots are not held up.
- The app no longer keeps the phone awake all the time. Alarms take care of pings and of the connection to the cloud. Without the "unrestricted" battery setting, Android may delay pings while the phone sleeps.
- When the cloud server refuses the login, the app tries again after 5 minutes, then less and less often, up to 6 hours apart. A new login is used at once.

## 1.2.0

### Added

- Webhook filters on the Grok Bot tab. A blocklist or allowlist rule matches a sender (a phone number, short code, or name), a keyword, or a prefix, and each rule can be turned off. A blocklist drops the message before routing or webhook dispatch. Messages that match no prefix, contact or group rule, or allowlist still go to the default bot unless the unmatched policy is set to drop them. An optional guard ignores a text this phone just sent, so mapping your own number to a bot does not loop when the bot texts back. The same settings import from the optional `filters` object in a version 1 `.gbconfig` file. A file without `filters` imports as before.

## Unreleased

### Added

- An MCP server under `mcp/` that sends SMS and MMS through the Cloud Server or the Local Server and reads delivery status. Webhook URLs and bot secrets are left out of `list_bots`.

## 5

### Added

- Routing rules: a contact phone number or an RCS/MMS group thread can be mapped to a bot. A prefix still wins, then a rule, then the default bot. Rules can be turned off, and they can be imported from an optional `routes` list in a version 1 `.gbconfig` file. A file without `routes` imports as before.
- RCS and MMS notifications from Google Messages and Samsung Messages include `conversationTitle`, `isGroupConversation`, `conversationKey` and `replyCapable`. `POST /messages/reply` types a reply into the notification that is still on screen, and falls back to SMS for a 1:1 number when that handle has expired.

## 1.0.0

### Added

- Bot Directory: a tab with every bot, its prefixes, key status, last delivery, switch, default selection and test ping.
- Import of bots and filters from `.gbconfig` files, passphrase-encrypted `.gbconfig.enc` files and QR codes, with a preview. Stored keys are kept.
- Config Sync: the Bot Directory looks for new configs in `Documents/GrokBot` and, on request, at one HTTPS address. A banner offers new or changed files for review.
- "Copy Setup Prompt for Grok Bot", in the setup screen and the empty Bot Directory. It lets a Grok Bot create the webhook routine and the config file. [docs/GROKBOT_SETUP_SKILL.md](docs/GROKBOT_SETUP_SKILL.md) is the same as a reusable skill.
- The folder `Documents/GrokBot` with a `README.txt`, created at the first start (Android 10 and newer).
- `tools/gbconfig_gen.py` to make these files and codes.
- Webhook auth modes `GROKBOT_HMAC` (`X-Hub-Signature-256`), `BEARER` and `LEGACY_SMSGATE`, per webhook and per bot.
- Encrypted storage for webhook secrets with a key in the Android Keystore.
- Bots: named webhook targets with their own URL, mode, key, events, size limit and sender, prefix and keyword rules, plus a default bot.
- Filters on the phone: sender allowlist and blocklist, keywords and prefixes, short codes, one-time codes.
- RCS messages from Google Messages notifications, opt-in.
- Deduplication of SMS, MMS and RCS notifications over 30 seconds, adjustable from 10 to 600.
- Grok Bot setup screen with permission checks and a test ping.
- Delivery log with HTTP code, duration and error, and manual retry.
- `source`, `senderName`, `isGroup`, `groupName` and `hasMedia` in `sms:received`; `dataOmitted` in `mms:downloaded` attachments.
- `authMode` and `secret` for webhooks in the Local Server API.
- Tests for all of the above, and a CI workflow that builds debug and signed release APKs.

### Changed

- The Cloud server is on for new installs. An update leaves it off if it was never turned on.
- The Local server moved from the Home tab to Settings > Advanced and stays off by default.
- A bot without rules gets messages only while it is the default. Existing bots without rules got the sender rule `*` and still receive everything.
- A prefix matches whole words only: `atlas` no longer matches `atlases:`.
- Receivers for SMS and MMS accept broadcasts from the system only, also while the app is running.
- Texts from a contact name instead of a number count as one-time codes only when they clearly are one.
- App ID `me.capcom.smsgateway.grokbot`, name "SMS Gateway (Grok Bot)".
- `compileSdk` 37.2, `targetSdk` 37, `minSdk` 26 (was 23). Gradle 9, Android Gradle Plugin 9, Kotlin 2.5, Java 17, Ktor 3, OkHttp 5.
- Foreground services use the types `remoteMessaging`, `connectedDevice` and `specialUse` instead of `dataSync`, stop cleanly on a timeout, and start on boot without crashing when Android refuses.
- Each bot has a limit for the size of a request, 1 MiB by default. Attachments that don't fit are listed without their data.
- Screens draw edge to edge and keep clear of the system bars.
- Webhook requests don't follow redirects.
- The private SMSGate certificate authority is no longer trusted.
- Firebase is optional. Without `google-services.json` the app builds and uses the event stream.

### Removed

- Upstream's own CI and release workflows.
