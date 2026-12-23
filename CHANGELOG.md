# Changelog

The first release of SMS Gateway (Grok Bot). Changes compared to upstream [capcom6/android-sms-gateway](https://github.com/capcom6/android-sms-gateway) at commit `7c56ca2` (after v1.80.3). Upstream's own history is in [docs/UPSTREAM_CHANGELOG.md](docs/UPSTREAM_CHANGELOG.md).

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
