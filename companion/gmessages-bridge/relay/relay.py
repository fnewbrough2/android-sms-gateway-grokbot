#!/usr/bin/env python3
"""gmessages-bridge relay (stdlib only).

1. Transparent appservice proxy: tuwunel -> relay (127.0.0.1:29337) -> mautrix-gmessages (35 s budget).
2. After the bridge accepts a transaction, the owner's OUTGOING messages (sent by
   the double-puppet MXID) go into a durable SQLite outbox and are POSTed to the
   webhook, signed like the Android gateway (X-Hub-Signature-256).
   Inbound text from bridge ghosts only bumps a canary counter. Inbound media,
   including stickers, is saved and posted as gmessages:incoming-media.
3. Freshness filter + event-ID dedupe + high-water mark: catch-up after downtime,
   re-pairing or initial chat sync is never posted (no backlog flood).
4. Heartbeat to the Cloudflare watchdog every HEARTBEAT_INTERVAL seconds, carrying
   metadata only plus a pre-signed outage alert (the router secret never leaves this box).
The heartbeat and outbox loops log any error and keep running. Each of their HTTP
calls has a wall-clock deadline, because urlopen's socket timeout does not cover a
stuck DNS lookup or TLS handshake. Waits longer than 5 seconds are short sleeps:
a single 300s sleep has been seen not to return on this host. If a loop stops
ticking on the wall clock, the process exits so Docker restarts it, and
/_relay/health returns 503.
Failure of any part never blocks the proxy path; the bridge keeps working.
"""
import hashlib
import hmac
import json
import logging
import os
import re
import sqlite3
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from datetime import UTC, datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

VERSION = "1.0.0"
E = os.environ.get
BRIDGE_URL = E("BRIDGE_URL", "http://127.0.0.1:29336").rstrip("/")
HS_URL = E("HS_URL", "http://127.0.0.1:18008").rstrip("/")
HS_TOKEN = E("HS_TOKEN", "")
AS_TOKEN = E("AS_TOKEN", "")
OWNER_MXID = E("OWNER_MXID", "@owner:gmbridge.local")
GHOST_PREFIX = E("GHOST_PREFIX", "@gmessages_")
BOT_MXID = E("BOT_MXID", "@gmessagesbot:gmbridge.local")
ROUTER_URL = E("ROUTER_WEBHOOK_URL", "")
ROUTER_SECRET = E("ROUTER_WEBHOOK_SECRET", "")
HB_URL = E("HEARTBEAT_URL", "")
HB_SECRET = E("HEARTBEAT_SECRET", "")
HB_INTERVAL = int(E("HEARTBEAT_INTERVAL", "300"))
HEARTBEAT_HTTP_SECONDS = float(E("HEARTBEAT_HTTP_SECONDS", "15"))
OUTBOX_HTTP_SECONDS = float(E("OUTBOX_HTTP_SECONDS", "20"))
OUTBOX_INTERVAL = 2
STALE_FLOOR = 15 * 60
SUPERVISOR_INTERVAL = 30
# A single time.sleep(300) has stayed in hrtimer_nanosleep on this host.
# Sleeps of a few seconds keep waking, so no wait is longer than this.
MAX_SLEEP = 5
MAX_LAG = int(E("MAX_EVENT_LAG", "600"))          # seconds; older events are catch-up, not posted
STATE_ALERT_AFTER = int(E("STATE_ALERT_AFTER", "900"))
GIVE_UP_AFTER = int(E("OUTBOX_GIVE_UP_AFTER", str(48 * 3600)))
DB_PATH = E("RELAY_DB", "/data/relay.db")
PORT = int(E("PORT", "29337"))
BIND = E("BIND", "127.0.0.1")
TZ_NAME = E("REPORT_TZ", "America/New_York")
WEBHOOK_ID = "gmessages-bridge"
SELFTEST_MARK = "[bridge relay self-test]"
BAD_STATES = {"BAD_CREDENTIALS", "LOGGED_OUT"}
MEDIA_TYPES = {"m.image", "m.video", "m.audio", "m.file", "m.sticker"}
MEDIA_DIR = E("MEDIA_DIR", "data/media")
MEDIA_MAX_BYTES = int(E("MEDIA_MAX_BYTES", str(25 * 1024 * 1024)))
MEDIA_RETENTION_DAYS = int(E("MEDIA_RETENTION_DAYS", "14"))
MEDIA_FETCH_SECONDS = float(E("MEDIA_FETCH_SECONDS", "20"))
PLACEHOLDER_PREFIXES = ("Waiting for attachment", "Failed to transfer attachment")
_MIME_EXT = {
    "image/jpeg": ".jpg",
    "image/png": ".png",
    "image/gif": ".gif",
    "image/webp": ".webp",
    "image/heic": ".heic",
    "video/mp4": ".mp4",
    "video/webm": ".webm",
    "audio/mpeg": ".mp3",
    "audio/ogg": ".ogg",
    "audio/mp4": ".m4a",
    "application/pdf": ".pdf",
}
_last_media_prune = 0.0
_profile_cache = {}

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
log = logging.getLogger("relay")

try:
    from zoneinfo import ZoneInfo, ZoneInfoNotFoundError
    _TZ = ZoneInfo(TZ_NAME)
except ZoneInfoNotFoundError:  # tzdata missing: fall back to UTC labels
    _TZ = None


def iso(ts=None):
    return datetime.fromtimestamp(ts if ts is not None else time.time(), UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


def local_label(ts):
    if _TZ is None:
        return datetime.fromtimestamp(ts, UTC).strftime("%-I:%M %p UTC, %b %-d")
    d = datetime.fromtimestamp(ts, _TZ)
    return d.strftime("%-I:%M %p ") + (d.tzname() or "ET") + d.strftime(", %b %-d")


def sign_router(body: bytes) -> str:
    return "sha256=" + hmac.new(ROUTER_SECRET.encode(), body, hashlib.sha256).hexdigest()


def compact(obj) -> bytes:
    return json.dumps(obj, separators=(",", ":"), ensure_ascii=False).encode("utf-8")


# ---------------------------------------------------------------- storage
class Store:
    def __init__(self, path):
        self.lock = threading.Lock()
        self.db = sqlite3.connect(path, check_same_thread=False, isolation_level=None)
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("PRAGMA synchronous=NORMAL")
        self.db.executescript("""
        CREATE TABLE IF NOT EXISTS seen (event_id TEXT PRIMARY KEY, ts INTEGER, verdict TEXT, at INTEGER);
        CREATE TABLE IF NOT EXISTS outbox (id TEXT PRIMARY KEY, kind TEXT, body BLOB, created INTEGER,
            attempts INTEGER DEFAULT 0, next_try INTEGER, status TEXT DEFAULT 'pending', last_error TEXT);
        CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT);
        CREATE TABLE IF NOT EXISTS outgoing_msg (
            event_id TEXT PRIMARY KEY, room_id TEXT, ts INTEGER, body TEXT,
            root_id TEXT, posted INTEGER, at INTEGER);
        CREATE INDEX IF NOT EXISTS outgoing_msg_room_ts ON outgoing_msg(room_id, ts);
        """)

    def get(self, k, default=None):
        r = self.db.execute("SELECT v FROM meta WHERE k=?", (k,)).fetchone()
        return json.loads(r[0]) if r else default

    def put(self, k, v):
        with self.lock:
            self.db.execute("INSERT OR REPLACE INTO meta(k,v) VALUES(?,?)", (k, json.dumps(v)))

    def bump(self, k, n=1):
        with self.lock:
            cur = self.get(k, 0)
            self.db.execute("INSERT OR REPLACE INTO meta(k,v) VALUES(?,?)", (k, json.dumps(cur + n)))

    def mark_seen(self, event_id, ts, verdict):
        """Returns False when the event was already seen (dedupe)."""
        with self.lock:
            try:
                self.db.execute("INSERT INTO seen(event_id,ts,verdict,at) VALUES(?,?,?,?)",
                                (event_id, ts, verdict, int(time.time())))
                return True
            except sqlite3.IntegrityError:
                return False

    def enqueue(self, oid, kind, body: bytes):
        with self.lock:
            self.db.execute("INSERT OR IGNORE INTO outbox(id,kind,body,created,next_try) VALUES(?,?,?,?,?)",
                            (oid, kind, body, int(time.time()), 0))

    def due(self, limit=10):
        return self.db.execute(
            "SELECT id,kind,body,created,attempts FROM outbox WHERE status='pending' AND next_try<=? "
            "ORDER BY created LIMIT ?", (int(time.time()), limit)).fetchall()

    def done(self, oid, status, err=None, attempts=None, next_try=None):
        with self.lock:
            if status == "pending":
                self.db.execute("UPDATE outbox SET attempts=?, next_try=?, last_error=? WHERE id=?",
                                (attempts, next_try, err, oid))
            else:
                self.db.execute("UPDATE outbox SET status=?, last_error=? WHERE id=?", (status, err, oid))

    def depth(self):
        return self.db.execute("SELECT COUNT(*) FROM outbox WHERE status='pending'").fetchone()[0]

    def prune(self):
        cutoff = int(time.time()) - 30 * 86400
        with self.lock:
            self.db.execute("DELETE FROM seen WHERE at<?", (cutoff,))
            self.db.execute("DELETE FROM outbox WHERE status!='pending' AND created<?", (cutoff,))
            self.db.execute("DELETE FROM outgoing_msg WHERE at<?", (cutoff,))

    def remember_outgoing(self, event_id, room_id, ts, body, root_id, posted):
        with self.lock:
            self.db.execute(
                "INSERT OR REPLACE INTO outgoing_msg(event_id,room_id,ts,body,root_id,posted,at) "
                "VALUES(?,?,?,?,?,?,?)",
                (event_id, room_id, int(ts), body, root_id, 1 if posted else 0, int(time.time())),
            )

    def outgoing_by_id(self, event_id):
        return self.db.execute(
            "SELECT event_id,room_id,ts,body,root_id,posted FROM outgoing_msg WHERE event_id=?",
            (event_id,),
        ).fetchone()

    def latest_room_ts(self, room_id, ts):
        if not room_id or not ts:
            return None
        return self.db.execute(
            "SELECT event_id,room_id,ts,body,root_id,posted FROM outgoing_msg "
            "WHERE room_id=? AND ts=? ORDER BY at DESC, rowid DESC LIMIT 1",
            (room_id, int(ts)),
        ).fetchone()

    def first_posted(self, root_id):
        if not root_id:
            return None
        return self.db.execute(
            "SELECT event_id,body FROM outgoing_msg WHERE root_id=? AND posted=1 "
            "ORDER BY at ASC, rowid ASC LIMIT 1",
            (root_id,),
        ).fetchone()

    def latest_posted_body(self, root_id):
        if not root_id:
            return None
        row = self.db.execute(
            "SELECT body FROM outgoing_msg WHERE root_id=? AND posted=1 "
            "ORDER BY at DESC, rowid DESC LIMIT 1",
            (root_id,),
        ).fetchone()
        return None if row is None else row[0]


STORE = None
STARTED = time.time()
BRIDGE_STATE = {"state_event": None, "error": None, "at": None, "remote": {}}
_room_cache = {}
# Wall-clock time.time() of the last iteration. Monotonic time hides a stuck
# long sleep; the supervisor compares these with time.time().
_ticks = {"outbox": time.time(), "heartbeat": time.time()}
_ticks_lock = threading.Lock()
# One in-flight HTTP call per loop. A stuck lookup must not spawn a thread every
# interval (the relay container is 96 MB).
_slots = {}
_slot_lock = threading.Lock()

# ---------------------------------------------------------------- filters
OTP_WORDS = re.compile(r"\b(code|passcode|verification|verify|otp|one[- ]time|2fa|security code|login|pin)\b", re.IGNORECASE)
OTP_DIGITS = re.compile(r"(?<!\d)(\d[ -]?){4,8}(?!\d)")


def looks_sensitive(body: str) -> bool:
    return bool(body and OTP_WORDS.search(body) and OTP_DIGITS.search(body))


def is_short_code(num: str) -> bool:
    digits = re.sub(r"\D", "", num or "")
    return 0 < len(digits) <= 6


# Network and parse failures. room_info must not raise; one bad profile is skipped.
_LOOKUP_ERRORS = (urllib.error.URLError, TimeoutError, ValueError, OSError)


def hs_url(path):
    """Homeserver URL authenticated as the bridge bot, the same way profile lookups are."""
    sep = "&" if "?" in path else "?"
    return HS_URL + path + sep + "user_id=" + urllib.parse.quote(BOT_MXID, safe="")


def hs_get(path):
    req = urllib.request.Request(hs_url(path), headers={"Authorization": "Bearer " + AS_TOKEN})
    with urllib.request.urlopen(req, timeout=10) as r:
        return json.loads(r.read())


def room_info(room_id):
    """Best-effort contact context for a portal room. Never raises."""
    hit = _room_cache.get(room_id)
    if hit and time.time() - hit[0] < 3600:
        return hit[1]
    info = {"title": None, "numbers": [], "ghosts": 0}
    try:
        state = hs_get("/_matrix/client/v3/rooms/{}/state".format(urllib.parse.quote(room_id, safe="")))
        ghosts = []
        for ev in state:
            t, c = ev.get("type"), ev.get("content") or {}
            if t == "m.room.name":
                info["title"] = c.get("name")
            elif t == "m.room.member" and c.get("membership") == "join" and ev.get("state_key", "").startswith(GHOST_PREFIX):
                ghosts.append(ev["state_key"])
        info["ghosts"] = len(ghosts)
        for ghost in ghosts[:10]:
            prof = None
            try:
                prof = hs_get("/_matrix/client/v3/profile/{}".format(urllib.parse.quote(ghost, safe="")))
            except _LOOKUP_ERRORS as err:
                log.info("profile unavailable (%s)", type(err).__name__)
            if not isinstance(prof, dict):
                continue
            for ident in prof.get("com.beeper.bridge.identifiers") or []:
                if isinstance(ident, str) and ident.startswith("tel:"):
                    info["numbers"].append(ident[4:])
            if not info["title"] and prof.get("displayname"):
                info["title"] = prof["displayname"]
    except _LOOKUP_ERRORS as err:
        log.info("room_info unavailable for a room (%s)", type(err).__name__)
    _room_cache[room_id] = (time.time(), info)
    return info


# ---------------------------------------------------------------- media
def is_media_type(msgtype):
    return msgtype in MEDIA_TYPES


def active_content(ev):
    content = ev.get("content") or {}
    new = content.get("m.new_content")
    if isinstance(new, dict) and is_explicit_edit(content):
        return new
    return content


def split_caption(content):
    """Filename and caption from a Matrix media event.

    mautrix-gmessages sets body to the Google media name. A separate filename
    means body is the caption when the two differ.
    """
    filename = content.get("filename") if isinstance(content.get("filename"), str) else ""
    body = content.get("body") if isinstance(content.get("body"), str) else ""
    if filename:
        caption = "" if body == filename else body
        return caption, filename
    return "", body


def media_url(content):
    url = content.get("url")
    if isinstance(url, str) and url.startswith("mxc://"):
        return url
    fileobj = content.get("file")
    if isinstance(fileobj, dict):
        nested = fileobj.get("url")
        if isinstance(nested, str) and nested.startswith("mxc://"):
            return nested
    return ""


def media_info(content):
    info = content.get("info") if isinstance(content.get("info"), dict) else {}
    mime = info.get("mimetype") if isinstance(info.get("mimetype"), str) else ""
    size = info.get("size")
    if isinstance(size, bool) or not isinstance(size, int):
        return mime, None
    return mime, size


def ext_for(mime):
    if mime in _MIME_EXT:
        return _MIME_EXT[mime]
    if mime and "/" in mime:
        sub = mime.split("/", 1)[1].split(";", 1)[0].strip().lower()
        sub = re.sub(r"[^a-z0-9]", "", sub)[:8]
        if sub and sub != "octetstream":
            return "." + sub
    return ".bin"


def safe_event_id(event_id):
    cleaned = re.sub(r"[^A-Za-z0-9._-]", "_", (event_id or "event").lstrip("$"))
    cleaned = cleaned.strip("._") or "event"
    return cleaned[:80]


def parse_mxc(url):
    if not isinstance(url, str) or not url.startswith("mxc://"):
        return None
    server, sep, media_id = url[6:].partition("/")
    if not sep or not server or not media_id or "/" in media_id:
        return None
    return server, media_id


def prune_media(now=None):
    """Delete saved media older than MEDIA_RETENTION_DAYS. Returns how many files went."""
    now = time.time() if now is None else now
    root = os.path.abspath(MEDIA_DIR)
    if MEDIA_RETENTION_DAYS < 0 or not os.path.isdir(root):
        return 0
    cutoff = now - MEDIA_RETENTION_DAYS * 86400
    removed = 0
    for folder, _dirs, files in os.walk(root, topdown=False):
        for name in files:
            path = os.path.join(folder, name)
            try:
                stale = os.path.getmtime(path) < cutoff
            except OSError:
                stale = False
            if not stale:
                continue
            try:
                os.remove(path)
                removed += 1
            except OSError:
                pass
        if os.path.abspath(folder) != root:
            try:
                if not os.listdir(folder):
                    os.rmdir(folder)
            except OSError:
                pass
    return removed


def _arm_timeout(resp, seconds):
    """Keep one socket read inside the time still left on the download."""
    fp = getattr(resp, "fp", None)
    raw = getattr(fp, "raw", None)
    sock = getattr(raw, "_sock", None)
    if sock is None:
        sock = getattr(getattr(raw, "raw", None), "_sock", None)
    if sock is None:
        return
    try:
        sock.settimeout(max(seconds, 0.05))
    except OSError:
        return


def _read_capped(resp, limit, deadline):
    chunks = []
    total = 0
    while True:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            return None, "download timed out"
        _arm_timeout(resp, remaining)
        try:
            block = resp.read(65536)
        except TimeoutError:
            return None, "download timed out"
        if not block:
            break
        total += len(block)
        if total > limit:
            return None, "too large"
        chunks.append(block)
    return b"".join(chunks), None


def _timed_out(err, deadline):
    reason = getattr(err, "reason", None)
    if isinstance(err, TimeoutError) or isinstance(reason, TimeoutError):
        return True
    return deadline <= time.monotonic()


def fetch_mxc(mxc):
    """Download Matrix media. Tries the authenticated client endpoint, then the legacy one.

    Gives up after MEDIA_FETCH_SECONDS so the webhook post is not held longer than that.
    """
    parsed = parse_mxc(mxc)
    if not parsed:
        return None, "no media url"
    if not AS_TOKEN or not HS_URL:
        return None, "homeserver token missing"
    server, media_id = parsed
    quoted = urllib.parse.quote(server, safe=""), urllib.parse.quote(media_id, safe="")
    paths = (
        f"/_matrix/client/v1/media/download/{quoted[0]}/{quoted[1]}",
        f"/_matrix/media/v3/download/{quoted[0]}/{quoted[1]}",
    )
    deadline = time.monotonic() + MEDIA_FETCH_SECONDS
    last = "download failed"
    for path in paths:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            return None, "download timed out"
        req = urllib.request.Request(
            hs_url(path),
            headers={"Authorization": "Bearer " + AS_TOKEN},
        )
        try:
            with urllib.request.urlopen(req, timeout=remaining) as resp:
                length = resp.headers.get("Content-Length")
                if length:
                    try:
                        if int(length) > MEDIA_MAX_BYTES:
                            return None, "too large"
                    except ValueError:
                        pass
                data, err = _read_capped(resp, MEDIA_MAX_BYTES, deadline)
                if err:
                    return None, err
                return data, None
        except urllib.error.HTTPError as err:
            last = f"HTTP {err.code}"
            try:
                err.close()
            except OSError:
                pass
        except (urllib.error.URLError, TimeoutError, OSError, ValueError) as err:
            if _timed_out(err, deadline):
                return None, "download timed out"
            last = "download failed"
    return None, last


def _write_private(path, data):
    folder = os.path.dirname(path)
    os.makedirs(folder, mode=0o700, exist_ok=True)
    os.chmod(folder, 0o700)
    partial = path + ".partial"
    fd = os.open(partial, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    try:
        with os.fdopen(fd, "wb") as handle:
            handle.write(data)
        os.chmod(partial, 0o600)
        os.replace(partial, path)
        os.chmod(path, 0o600)
    except OSError:
        try:
            os.remove(partial)
        except OSError:
            pass
        raise
    return os.path.abspath(path)


def save_mxc(mxc, event_id, mime, size_hint, when):
    if size_hint is not None and size_hint > MEDIA_MAX_BYTES:
        return None, "too large"
    data, err = fetch_mxc(mxc)
    if err or data is None:
        return None, err or "download failed"
    when = when or time.time()
    day = datetime.fromtimestamp(when, UTC).strftime("%Y-%m-%d")
    dest = os.path.join(MEDIA_DIR, day, safe_event_id(event_id) + ext_for(mime))
    try:
        return _write_private(dest, data), None
    except OSError:
        return None, "could not save media"


def profile_of(mxid):
    hit = _profile_cache.get(mxid)
    if hit and time.time() - hit[0] < 3600:
        return hit[1]
    info = {"phone": None, "name": None}
    try:
        prof = hs_get("/_matrix/client/v3/profile/" + urllib.parse.quote(mxid, safe=""))
        if isinstance(prof.get("displayname"), str):
            info["name"] = prof["displayname"]
        for ident in prof.get("com.beeper.bridge.identifiers") or []:
            if isinstance(ident, str) and ident.startswith("tel:"):
                info["phone"] = ident[4:]
                break
    except _LOOKUP_ERRORS as err:
        log.info("profile unavailable (%s)", type(err).__name__)
    _profile_cache[mxid] = (time.time(), info)
    return info


def _placeholder_target(target):
    """A media m.replace of a notice that was never posted, or of an event we never saw."""
    if not target:
        return False
    prev = STORE.outgoing_by_id(target)
    if prev is None:
        return True
    if prev[5]:
        return False
    body = prev[3] or ""
    return body.startswith(PLACEHOLDER_PREFIXES)


# ---------------------------------------------------------------- event handling
def is_explicit_edit(content):
    """mautrix-gmessages sends a Google Messages text change as a Matrix edit.

    ConvertEdit in the bridge builds an m.room.message whose content has
    m.relates_to.rel_type = m.replace and the new body in m.new_content. The
    same function sets com.beeper.dont_render_edited on every such update,
    including status and media updates that did not change the words, so that
    flag is not a reason to drop the event. The new text is what matters.
    """
    if "m.new_content" in content:
        return True
    return (content.get("m.relates_to") or {}).get("rel_type") == "m.replace"


def message_view(ev):
    """Return (explicit, body, msgtype, replaces_event_id) for one message event."""
    content = ev.get("content") or {}
    new = content.get("m.new_content")
    new = new if isinstance(new, dict) else None
    explicit = is_explicit_edit(content)
    if explicit:
        if new is not None and new.get("body") is not None:
            body = new.get("body") or ""
        else:
            body = content.get("body") or ""
            body = body.removeprefix("* ")
        msgtype = (new or {}).get("msgtype") or content.get("msgtype") or "m.text"
        target = (content.get("m.relates_to") or {}).get("event_id") or ""
        return True, body, msgtype, target
    return False, content.get("body") or "", content.get("msgtype") or "m.text", ""


def view_type(ev):
    """message_view plus m.sticker, which is its own event type and has no msgtype."""
    explicit, body, msgtype, target = message_view(ev)
    if ev.get("type") == "m.sticker":
        msgtype = "m.sticker"
    return explicit, body, msgtype, target


def classify(ev):
    if ev.get("type") not in ("m.room.message", "m.sticker"):
        return None
    _explicit, _body, msgtype, _target = view_type(ev)
    sender = ev.get("sender", "")
    if sender == OWNER_MXID:
        return "outgoing"
    if sender.startswith(GHOST_PREFIX):
        if is_media_type(msgtype):
            return "inbound-media"
        # Inbound text edits are not posted and are not counted as inbound messages.
        if is_explicit_edit(ev.get("content") or {}):
            return "inbound-edit"
        return "inbound"
    return None


def resolve_outgoing(ev, body, explicit, target, ts_ms):
    """Decide whether an outgoing event is a new message, an edit, or a repeat.

    mautrix-gmessages normally bridges a Google Messages edit as m.replace.
    In the December 2026 pilot an edit also arrived as a second ordinary
    message: a new event id, the same room, and the same origin_server_ts as
    the message it changed. A later event with that same timestamp is treated
    as an edit. An edit whose text matches the text already posted for that
    message is not posted again.

    Returns (verdict, memory, replaces_message_id). memory is the outgoing_msg
    row to store after the event is accepted, or None.
    """
    room = ev.get("room_id") or ""
    eid = ev.get("event_id") or ""
    if explicit and target:
        prev = STORE.outgoing_by_id(target)
        root = prev[4] if prev else target
        posted = STORE.first_posted(root)
        known = STORE.latest_posted_body(root)
        if known is None and prev is not None:
            known = prev[3]
        if known is not None and known == body:
            return "edit-identical-skipped", (eid, room, ts_ms, body, root, False), None
        replaces = posted[0] if posted else target
        return "queued", (eid, room, ts_ms, body, root, True), replaces
    prev = STORE.latest_room_ts(room, ts_ms)
    if prev is not None:
        root = prev[4]
        posted = STORE.first_posted(root)
        if posted is not None:
            latest = STORE.latest_posted_body(root)
            if latest == body:
                return "edit-identical-skipped", (eid, room, ts_ms, body, root, False), None
            return "queued", (eid, room, ts_ms, body, root, True), posted[0]
        if prev[3] == body:
            return "edit-identical-skipped", (eid, room, ts_ms, body, root, False), None
    return "queued", (eid, room, ts_ms, body, eid, True), None


def _seen_once(eid, ts_ms, verdict):
    if STORE.mark_seen(eid, ts_ms, verdict):
        return True
    STORE.bump("duplicates")
    return False


def handle_media_event(ev, now, incoming):
    """Save one media file and queue one webhook. The placeholder notice is not an edit."""
    explicit, _body, msgtype, target = view_type(ev)
    content = active_content(ev)
    caption, filename = split_caption(content)
    eid = ev.get("event_id") or ""
    ts_ms = int(ev.get("origin_server_ts") or 0)
    room = ev.get("room_id") or ""
    hwm = STORE.get("hwm_ms", 0)
    stale = now - ts_ms / 1000 > MAX_LAG or (ts_ms and ts_ms < hwm - MAX_LAG * 1000)
    if stale:
        if not _seen_once(eid, ts_ms, "stale-skipped"):
            return "duplicate"
        STORE.bump("stale_skipped")
        return "stale-skipped"
    if not incoming and looks_sensitive(caption) and SELFTEST_MARK not in caption:
        if not _seen_once(eid, ts_ms, "otp-skipped"):
            return "duplicate"
        STORE.bump("otp_skipped")
        return "otp-skipped"
    placeholder_id = None
    replaces = None
    root = eid
    if explicit and target and _placeholder_target(target):
        placeholder_id = target
        root = target
        if STORE.first_posted(root):
            if not _seen_once(eid, ts_ms, "media-duplicate"):
                return "duplicate"
            STORE.bump("media_duplicate")
            return "media-duplicate"
    elif explicit and target:
        prev = STORE.outgoing_by_id(target)
        root = prev[4] if prev else target
        posted = STORE.first_posted(root)
        replaces = posted[0] if posted else target
    if not _seen_once(eid, ts_ms, "queued"):
        return "duplicate"
    named = SELFTEST_MARK not in caption and SELFTEST_MARK not in filename
    if incoming or named:
        info = room_info(room)
    else:
        info = {"title": "self-test", "numbers": [], "ghosts": 1}
    if not incoming and any(is_short_code(n) for n in info["numbers"]):
        STORE.bump("shortcode_skipped")
        return "shortcode-skipped"
    mime, size = media_info(content)
    when = ts_ms / 1000 if ts_ms else now
    path, err = save_mxc(media_url(content), eid, mime, size, when)
    if path and size is None:
        try:
            size = os.path.getsize(path)
        except OSError:
            size = None
    google_ms = None
    if placeholder_id:
        prev = STORE.outgoing_by_id(placeholder_id)
        if prev and prev[2]:
            google_ms = prev[2]
    elif ts_ms:
        google_ms = ts_ms
    sender_mxid = ev.get("sender", "")
    who = profile_of(sender_mxid) if incoming else {"phone": None, "name": None}
    phone = who["phone"]
    if incoming and not phone and len(info["numbers"]) == 1:
        phone = info["numbers"][0]
    payload = {
        "messageId": eid,
        "direction": "incoming" if incoming else "outgoing",
        "source": "gmessages-bridge",
        "sender": phone if incoming else "me",
        "senderName": who["name"] if incoming else None,
        "recipient": None if incoming or len(info["numbers"]) != 1 else info["numbers"][0],
        "recipients": None if incoming or not info["numbers"] else info["numbers"],
        "conversationId": room or None,
        "conversationTitle": info["title"],
        "isGroup": info["ghosts"] > 1,
        "message": None if incoming else caption,
        "caption": caption if incoming else None,
        "msgType": msgtype,
        "hasMedia": True,
        "mimetype": mime or None,
        "fileName": filename,
        "sizeBytes": size,
        "mediaPath": path,
        "mediaError": err,
        "sentAt": iso(ts_ms / 1000 if ts_ms else now),
        "originServerTs": ts_ms or None,
        "googleMessageAt": iso(google_ms / 1000) if google_ms else None,
        "edited": True if replaces and not placeholder_id else None,
        "replacesMessageId": None if placeholder_id else replaces,
        "replacesPlaceholderId": placeholder_id,
        "selfTest": SELFTEST_MARK in (caption or filename) or None,
    }
    payload = {k: v for k, v in payload.items() if v is not None or k == "mediaPath"}
    event_name = "gmessages:incoming-media" if incoming else "gmessages:outgoing"
    envelope = {
        "id": str(uuid.uuid4()),
        "webhookId": WEBHOOK_ID,
        "event": event_name,
        "deviceId": WEBHOOK_ID,
        "payload": payload,
    }
    STORE.remember_outgoing(eid, room, ts_ms, caption or filename, root, True)
    STORE.enqueue(eid, "incoming_media" if incoming else "outgoing", compact(envelope))
    if not incoming:
        STORE.put("hwm_ms", max(hwm, ts_ms))
        STORE.put("last_outgoing_ts", ts_ms // 1000 if ts_ms else int(now))
    else:
        STORE.put("last_inbound_ts", ts_ms // 1000 if ts_ms else int(now))
    return "incoming-media" if incoming else "queued"


def handle_event(ev, now=None):
    """Returns a verdict string (also used by tests)."""
    now = now or time.time()
    kind = classify(ev)
    if kind is None:
        return "ignored"
    if kind == "inbound-edit":
        return "edit-skipped"
    eid = ev.get("event_id") or ""
    ts_ms = int(ev.get("origin_server_ts") or 0)
    if kind == "inbound-media":
        return handle_media_event(ev, now, True)
    if kind == "inbound":
        if not STORE.mark_seen(eid, ts_ms, "inbound"):
            STORE.bump("duplicates")
            return "duplicate"
        _explicit, body, msgtype, _target = view_type(ev)
        if msgtype == "m.notice":
            STORE.remember_outgoing(eid, ev.get("room_id") or "", ts_ms, body, eid, False)
        STORE.bump("inbound_seen")
        STORE.put("last_inbound_ts", ts_ms // 1000)
        return "inbound-counted"
    explicit, body, msgtype, target = view_type(ev)
    if is_media_type(msgtype):
        return handle_media_event(ev, now, False)
    hwm = STORE.get("hwm_ms", 0)
    memory = None
    replaces = None
    if now - ts_ms / 1000 > MAX_LAG or ts_ms < hwm - MAX_LAG * 1000:
        verdict = "stale-skipped"
    elif msgtype == "m.notice":
        # Bridge placeholders such as "Waiting for attachment ..." are not the owner's words.
        verdict = "notice-skipped"
        memory = (eid, ev.get("room_id") or "", ts_ms, body, eid, False)
    elif looks_sensitive(body) and SELFTEST_MARK not in body:
        verdict = "otp-skipped"
    else:
        verdict, memory, replaces = resolve_outgoing(ev, body, explicit, target, ts_ms)
    if not STORE.mark_seen(eid, ts_ms, verdict):
        STORE.bump("duplicates")
        return "duplicate"
    if memory is not None and verdict != "queued":
        STORE.remember_outgoing(*memory)
    if verdict != "queued":
        STORE.bump(verdict.replace("-", "_"))
        return verdict
    info = room_info(ev.get("room_id", "")) if SELFTEST_MARK not in body else {"title": "self-test", "numbers": [], "ghosts": 1}
    if any(is_short_code(n) for n in info["numbers"]):
        STORE.bump("shortcode_skipped")
        return "shortcode-skipped"
    if memory is not None:
        STORE.remember_outgoing(*memory)
    payload = {
        "messageId": eid,
        "direction": "outgoing",
        "source": "gmessages-bridge",
        "sender": "me",
        "recipient": info["numbers"][0] if len(info["numbers"]) == 1 else None,
        "recipients": info["numbers"] or None,
        "conversationTitle": info["title"],
        "isGroup": info["ghosts"] > 1,
        "message": body,
        "msgType": msgtype,
        "hasMedia": msgtype in ("m.image", "m.video", "m.audio", "m.file"),
        "sentAt": iso(ts_ms / 1000),
        "edited": True if replaces else None,
        "replacesMessageId": replaces,
        "selfTest": SELFTEST_MARK in body or None,
    }
    payload = {k: v for k, v in payload.items() if v is not None}
    envelope = {"id": str(uuid.uuid4()), "webhookId": WEBHOOK_ID, "event": "gmessages:outgoing",
                "deviceId": WEBHOOK_ID, "payload": payload}
    STORE.enqueue(eid, "outgoing", compact(envelope))
    STORE.put("hwm_ms", max(hwm, ts_ms))
    STORE.put("last_outgoing_ts", ts_ms // 1000)
    return verdict


def alert_envelope(kind, message, extra=None):
    payload = {"type": "bridge-alert", "kind": kind, "source": "gmessages-bridge", "message": message,
               "detectedAt": iso()}
    payload.update(extra or {})
    return {"id": str(uuid.uuid4()), "webhookId": WEBHOOK_ID, "event": "bridge:alert",
            "deviceId": WEBHOOK_ID, "payload": payload}


def enqueue_alert(kind, message, extra=None):
    env = alert_envelope(kind, message, extra)
    STORE.enqueue("alert-" + env["id"], "alert", compact(env))
    log.info("alert queued: %s", kind)


# ---------------------------------------------------------------- deadlines and liveness
_LEAK = re.compile(r"https?://\S+|sha256=[A-Za-z0-9+/=_-]+", re.IGNORECASE)


def _redact_match(match):
    if match.group(0).lower().startswith("http"):
        return "<url>"
    return "sha256=<redacted>"


def err_brief(err):
    """Exception type and message. URLs, signatures, and configured secrets stay out."""
    text = str(err).replace("\r", " ").replace("\n", " ")
    text = _LEAK.sub(_redact_match, text)
    for secret in (ROUTER_SECRET, HB_SECRET, HS_TOKEN, AS_TOKEN):
        if secret and len(secret) >= 8:
            text = text.replace(secret, "<redacted>")
    text = " ".join(text.split())
    if len(text) > 200:
        text = text[:200]
    if not text:
        return type(err).__name__
    return type(err).__name__ + ": " + text


def note_tick(name, at=None):
    with _ticks_lock:
        _ticks[name] = time.time() if at is None else at


def loop_interval(name):
    if name == "heartbeat":
        return HB_INTERVAL
    if name == "outbox":
        return OUTBOX_INTERVAL
    raise KeyError(name)


def loop_limit(name):
    """How long a loop may go without ticking before it is treated as dead."""
    return max(3 * loop_interval(name), STALE_FLOOR)


def loop_age(name, now=None):
    now = time.time() if now is None else now
    with _ticks_lock:
        tick = _ticks.get(name)
    if tick is None:
        return 0
    return now - tick


def stale_loops(now=None):
    now = time.time() if now is None else now
    return [name for name in ("outbox", "heartbeat") if loop_age(name, now) > loop_limit(name)]


def run_bounded(fn, seconds, slot):
    """Run fn() and wait at most `seconds` wall-clock seconds.

    urllib's timeout does not bound DNS, and a TLS handshake can stall past the
    socket timeout. The worker is a daemon and only returns a value or raises.
    It must not touch the store: it can still be running after the caller moves on.
    A second call on a busy slot fails immediately instead of leaking threads.
    """
    with _slot_lock:
        previous = _slots.get(slot)
        if previous is not None and previous.is_alive():
            raise TimeoutError("deadline exceeded")
        box = {}

        def run():
            try:
                box["value"] = fn()
            except Exception as caught:  # noqa: BLE001 - re-raised on the caller thread
                box["error"] = caught

        worker = threading.Thread(target=run, name="relay-" + slot, daemon=True)
        _slots[slot] = worker
    worker.start()
    worker.join(seconds)
    if worker.is_alive():
        raise TimeoutError("deadline exceeded")
    if "error" in box:
        raise box["error"]
    if "value" not in box:
        raise RuntimeError("bounded call failed")
    return box["value"]


def urlopen_bounded(req, seconds, slot):
    def go():
        with urllib.request.urlopen(req, timeout=seconds) as resp:
            return resp.status, resp.read()

    return run_bounded(go, seconds, slot)


def _wait(stop, seconds, sleep=None):
    """Wait `seconds` in sleeps of at most MAX_SLEEP. True when stop is set.

    Ends only after both time.time() and time.monotonic() have passed the
    target, so one clock jumping forward cannot finish the wait early and a
    long single sleep is never requested.
    """
    if sleep is None:
        sleep = time.sleep
    seconds = max(seconds, 0)
    wall_target = time.time() + seconds
    mono_target = time.monotonic() + seconds
    while True:
        if stop is not None and stop.is_set():
            return True
        if time.time() >= wall_target and time.monotonic() >= mono_target:
            return False
        remain = max(wall_target - time.time(), mono_target - time.monotonic(), 0)
        chunk = min(MAX_SLEEP, remain) if remain > 0 else min(MAX_SLEEP, 0.05)
        sleep(chunk)


def _exit_for_restart(message):
    log.critical("%s", message)
    for handler in logging.getLogger().handlers:
        try:
            handler.flush()
        except OSError:
            break
    os._exit(1)


# ---------------------------------------------------------------- outbox delivery
def post_router(body: bytes):
    req = urllib.request.Request(ROUTER_URL, data=body, method="POST", headers={
        "Content-Type": "application/json; charset=utf-8",
        "User-Agent": "gmessages-bridge-relay/" + VERSION,
        "X-SMSGate-Delivery": str(uuid.uuid4()),
        "X-Hub-Signature-256": sign_router(body),
    })
    status, _raw = urlopen_bounded(req, OUTBOX_HTTP_SECONDS, "outbox")
    return status


def deliver_once():
    for oid, kind, body, created, attempts in STORE.due():
        try:
            if not ROUTER_URL or not ROUTER_SECRET:
                raise RuntimeError("router not configured")
            status = post_router(bytes(body))
            STORE.done(oid, "sent")
            STORE.bump("posted_" + kind)
            log.info("delivered %s (HTTP %s)", kind, status)
        except (urllib.error.URLError, TimeoutError, RuntimeError, OSError) as caught:
            err = getattr(caught, "code", None) or type(caught).__name__
            attempts += 1
            if time.time() - created > GIVE_UP_AFTER:
                STORE.done(oid, "expired", str(err))
                log.warning("gave up on %s after %d attempts", kind, attempts)
                continue
            delay = min(3600, 5 * (2 ** min(attempts, 10)))
            STORE.done(oid, "pending", str(err), attempts, int(time.time()) + delay)
            log.info("delivery failed (%s); retry %d in %ds", err, attempts, delay)


def outbox_loop(stop=None):
    """Deliver queued posts. Any error is logged and the loop keeps running."""
    global _last_media_prune
    n = 0
    while True:
        note_tick("outbox")
        try:
            deliver_once()
            n += 1
            if n % 20000 == 0:
                STORE.prune()
            now = time.time()
            if now - _last_media_prune >= 86400:
                prune_media(now)
                _last_media_prune = now
        except Exception as err:  # noqa: BLE001 - one bad post must not kill the loop
            log.warning("outbox failed (%s)", err_brief(err))
        if _wait(stop, OUTBOX_INTERVAL):
            return


# ---------------------------------------------------------------- bridge state + heartbeat
def note_bridge_state(st):
    BRIDGE_STATE["at"] = int(time.time())
    rid = st.get("remote_id")
    entry = {"state_event": st.get("state_event"), "error": st.get("error"), "at": BRIDGE_STATE["at"]}
    if rid:
        BRIDGE_STATE["remote"]["login"] = entry  # never store remote_name / profile
    else:
        BRIDGE_STATE["state_event"] = entry["state_event"]
        BRIDGE_STATE["error"] = entry["error"]
    STORE.put("bridge_state", BRIDGE_STATE)  # survives relay restarts (bridge only pushes on change)
    check_state_alert()


def login_state():
    return (BRIDGE_STATE["remote"].get("login") or {}).get("state_event")


def check_state_alert(now=None):
    now = now or time.time()
    st = login_state()
    open_ = STORE.get("state_alert_open", False)
    if st in BAD_STATES:
        since = STORE.get("bad_state_since") or now
        STORE.put("bad_state_since", since)
        if not open_ and now - since >= STATE_ALERT_AFTER:
            STORE.put("state_alert_open", True)
            enqueue_alert("bridge-logged-out",
                          f"Google Messages bridge is logged out ({st}) since {local_label(since)}. Re-pair it when convenient. "
                          "The SMS gateway is unaffected.",
                          {"bridgeState": st})
    else:
        STORE.put("bad_state_since", None)
        if open_ and st == "CONNECTED":
            STORE.put("state_alert_open", False)
            enqueue_alert("bridge-reconnected", "Google Messages bridge is connected again.", {"bridgeState": st})


def counters():
    g = STORE.get
    now = time.time()
    lo, li = g("last_outgoing_ts"), g("last_inbound_ts")
    return {"outgoing_posted": g("posted_outgoing", 0), "inbound_seen": g("inbound_seen", 0),
            "duplicates": g("duplicates", 0), "stale_skipped": g("stale_skipped", 0),
            "otp_skipped": g("otp_skipped", 0), "shortcode_skipped": g("shortcode_skipped", 0),
            "notice_skipped": g("notice_skipped", 0),
            "edit_identical_skipped": g("edit_identical_skipped", 0),
            "queue_depth": STORE.depth(),
            "last_outgoing_age_s": int(now - lo) if lo else None,
            "last_inbound_age_s": int(now - li) if li else None}


def presigned_outage_alert(now):
    env = alert_envelope("heartbeat-missing",
                         f"Google Messages bridge watchdog: no heartbeat since {local_label(now)} (20+ minutes). The bridge "
                         "may be down. The SMS gateway is unaffected; only outgoing-text capture is paused.",
                         {"lastHeartbeatAt": iso(now), "origin": "cloudflare-watchdog"})
    body = compact(env)
    return {"body": body.decode("utf-8"), "signature": sign_router(body)}


def heartbeat_once(now=None):
    now = now or time.time()
    hb = {"service": "gmessages-bridge", "relay_version": VERSION, "ts": int(now), "uptime_s": int(now - STARTED),
          "bridge": {"global": BRIDGE_STATE["state_event"], "login": BRIDGE_STATE["remote"].get("login"),
                     "last_status_at": BRIDGE_STATE["at"]},
          "counters": counters()}
    if ROUTER_SECRET:
        hb["presigned_alert"] = presigned_outage_alert(now)
    body = compact(hb)
    ts = str(int(now))
    path = urllib.parse.urlsplit(HB_URL).path or "/"
    canon = f"{ts}.POST.{path}.{hashlib.sha256(body).hexdigest()}"
    sig = "sha256=" + hmac.new(HB_SECRET.encode(), canon.encode(), hashlib.sha256).hexdigest()
    req = urllib.request.Request(HB_URL, data=body, method="POST", headers={
        "Content-Type": "application/json", "X-GrokBot-Timestamp": ts, "X-GrokBot-Signature": sig,
        "User-Agent": "gmessages-bridge-relay/" + VERSION})
    _status, raw = urlopen_bounded(req, HEARTBEAT_HTTP_SECONDS, "heartbeat")
    resp = json.loads(raw or b"{}")
    STORE.put("last_heartbeat_ok", int(now))
    rec = resp.get("recovered") if isinstance(resp, dict) else None
    if isinstance(rec, dict) and rec:
        enqueue_alert("heartbeat-recovered",
                      "Google Messages bridge watchdog: heartbeats are back (silent since {}).".format(local_label(rec.get("downSince", now))), {"recovered": rec})
    return resp


def heartbeat_loop(stop=None):
    """Post heartbeats. Any error is logged and the loop keeps running."""
    while True:
        note_tick("heartbeat")
        if HB_URL and HB_SECRET:
            try:
                heartbeat_once()
            except Exception as err:  # noqa: BLE001 - one bad beat must not kill the loop
                log.warning("heartbeat failed (%s)", err_brief(err))
        if _wait(stop, HB_INTERVAL):
            return


def supervisor_once():
    stale = stale_loops()
    if not stale:
        return
    detail = ", ".join(
        f"{name} silent {loop_age(name):.0f}s (limit {loop_limit(name):.0f}s)"
        for name in stale
    )
    _exit_for_restart(f"relay loop stalled ({detail}); exiting so Docker restarts it")


def supervisor_loop(stop=None):
    """Exit when a loop's wall-clock tick is stale. The wait is short sleeps."""
    while True:
        try:
            supervisor_once()
        except Exception as err:  # noqa: BLE001 - the supervisor has to outlive its own bugs
            log.error("supervisor failed (%s)", err_brief(err))
        if _wait(stop, SUPERVISOR_INTERVAL):
            return


# ---------------------------------------------------------------- HTTP
def token_of(handler):
    auth = handler.headers.get("Authorization", "")
    if auth.startswith("Bearer "):
        return auth[7:]
    q = urllib.parse.parse_qs(urllib.parse.urlsplit(handler.path).query)
    return (q.get("access_token") or [""])[0]


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "gmessages-relay"

    def log_message(self, fmt, *args):  # quiet: no paths with tokens in logs
        pass

    def _send(self, code, body=b"{}", ctype="application/json"):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _body(self):
        n = int(self.headers.get("Content-Length") or 0)
        return self.rfile.read(n) if n else b""

    def _internal(self, method):
        path = urllib.parse.urlsplit(self.path).path
        if path == "/_relay/health" and method == "GET":
            stale = stale_loops()
            self._send(503 if stale else 200, compact({
                "ok": not stale, "version": VERSION, "bridge": BRIDGE_STATE["state_event"],
                "login": login_state(), "counters": counters(), "stale": stale,
            }))
            return True
        if path == "/_relay/bridge-status" and method == "POST":
            body = self._body()
            if not hmac.compare_digest(token_of(self), AS_TOKEN):
                self._send(401)
                return True
            try:
                st = json.loads(body or b"{}")
                for item in (st if isinstance(st, list) else [st]):
                    note_bridge_state(item)
            except Exception:
                log.exception("bad bridge status")
            self._send(200)
            return True
        return False

    def _proxy(self, method):
        if self.path.startswith("/_relay/") and self._internal(method):
            return
        body = self._body() if method in ("PUT", "POST") else None
        headers = {k: v for k, v in self.headers.items() if k.lower() in ("authorization", "content-type")}
        req = urllib.request.Request(BRIDGE_URL + self.path, data=body, method=method, headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=35) as r:
                code, rbody, ctype = r.status, r.read(), r.headers.get("Content-Type", "application/json")
        except urllib.error.HTTPError as e:
            code, rbody, ctype = e.code, e.read(), e.headers.get("Content-Type", "application/json")
        except (urllib.error.URLError, TimeoutError, OSError) as err:
            log.info("bridge unreachable (%s)", type(err).__name__)
            self._send(502, b'{"errcode":"M_UNKNOWN","error":"bridge unreachable via relay"}')
            return
        self._send(code, rbody, ctype)
        if method == "PUT" and "/transactions/" in self.path and 200 <= code < 300 and body:
            try:
                if hmac.compare_digest(token_of(self), HS_TOKEN):
                    txn = json.loads(body)
                    for ev in txn.get("events") or []:
                        handle_event(ev)
            except Exception:
                log.exception("event handling error (proxy unaffected)")

    def do_GET(self):
        self._proxy("GET")

    def do_PUT(self):
        self._proxy("PUT")

    def do_POST(self):
        self._proxy("POST")

    def do_DELETE(self):
        self._proxy("DELETE")


def init(db_path=DB_PATH):
    global STORE, _last_media_prune
    STORE = Store(db_path)
    saved = STORE.get("bridge_state")
    if isinstance(saved, dict):
        BRIDGE_STATE.update(saved)
    prune_media()
    _last_media_prune = time.time()
    note_tick("outbox")
    note_tick("heartbeat")
    return STORE


def main():
    init()
    for fn in (outbox_loop, heartbeat_loop, supervisor_loop):
        threading.Thread(target=fn, name=fn.__name__, daemon=True).start()
    log.info("relay %s listening on :%d (router %s, heartbeat %s)", VERSION, PORT,
             "configured" if ROUTER_URL and ROUTER_SECRET else "MISSING",
             "configured" if HB_URL and HB_SECRET else "off")
    ThreadingHTTPServer((BIND, PORT), Handler).serve_forever()


if __name__ == "__main__":
    main()
