#!/usr/bin/env python3
"""Offline tests for relay.py: fake bridge + fake router, real relay HTTP server and SQLite.

Run: python3 -m unittest discover -s companion/gmessages-bridge/tests -v
Posts nothing to a real webhook.
"""
import atexit
import hashlib
import hmac
import json
import os
import shutil
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from unittest.mock import patch

TMP = tempfile.mkdtemp(prefix="gmessages-relay-")
atexit.register(lambda: shutil.rmtree(TMP, ignore_errors=True))
ROUTER = {"up": True, "posts": [], "sigs": []}
BRIDGE = {"up": True, "txns": 0}


class FakeRouter(BaseHTTPRequestHandler):
    def log_message(self, *args):
        return

    def do_POST(self):
        body = self.rfile.read(int(self.headers["Content-Length"]))
        if not ROUTER["up"]:
            self.send_response(503)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        ROUTER["posts"].append(json.loads(body))
        ROUTER["sigs"].append((body, self.headers["X-Hub-Signature-256"]))
        self.send_response(200)
        self.send_header("Content-Length", "0")
        self.end_headers()


MEDIA = {}
V1_MISS = set()
MEDIA_HITS = {"v1": 0, "v3": 0}
MEDIA_AUTH = {"authorization": "", "query": ""}
STALL_IDS = set()


class FakeHS(BaseHTTPRequestHandler):
    def log_message(self, *args):
        return

    def _send(self, code, body, content_type="application/octet-stream"):
        raw = body if isinstance(body, bytes) else body.encode()
        self.send_response(code)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self):
        path = urllib.parse.urlsplit(self.path).path
        if "/media/download/" in path or "/media/v3/download/" in path:
            parts = urllib.parse.urlsplit(self.path)
            media_id = urllib.parse.unquote(parts.path.rstrip("/").split("/")[-1])
            MEDIA_AUTH["authorization"] = self.headers.get("Authorization", "")
            MEDIA_AUTH["query"] = parts.query
            if media_id in STALL_IDS:
                self.send_response(200)
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("Content-Length", "4")
                self.end_headers()
                time.sleep(2)
                try:
                    self.wfile.write(b"late")
                except OSError:
                    return
                return
            if "/client/v1/media/" in path:
                MEDIA_HITS["v1"] += 1
                if media_id in V1_MISS:
                    self._send(404, b"")
                    return
            else:
                MEDIA_HITS["v3"] += 1
            body = MEDIA.get(media_id)
            if body is None:
                self._send(404, b"")
                return
            self._send(200, body)
            return
        if "/profile/" in path:
            self._send(200, json.dumps({
                "displayname": "Ada",
                "com.beeper.bridge.identifiers": ["tel:+15555550100"],
            }), "application/json")
            return
        if path.endswith("/state") and "media" in path:
            self._send(200, json.dumps([
                {"type": "m.room.name", "content": {"name": "Ada"}},
                {
                    "type": "m.room.member",
                    "state_key": "@gmessages_abc.123:gmbridge.local",
                    "content": {"membership": "join"},
                },
            ]), "application/json")
            return
        self._send(404, b"")


class FakeBridge(BaseHTTPRequestHandler):
    def log_message(self, *args):
        return

    def do_PUT(self):
        self.rfile.read(int(self.headers.get("Content-Length") or 0))
        code = 200 if BRIDGE["up"] else 500
        BRIDGE["txns"] += 1
        self.send_response(code)
        self.send_header("Content-Length", "2")
        self.end_headers()
        self.wfile.write(b"{}")

    do_POST = do_PUT


def serve(handler):
    server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server


router = serve(FakeRouter)
bridge = serve(FakeBridge)
homeserver = serve(FakeHS)
os.environ.update({
    "ROUTER_WEBHOOK_URL": f"http://127.0.0.1:{router.server_port}/hook",
    "ROUTER_WEBHOOK_SECRET": "test-secret",
    "BRIDGE_URL": f"http://127.0.0.1:{bridge.server_port}",
    "HS_URL": f"http://127.0.0.1:{homeserver.server_port}",
    "HS_TOKEN": "hs",
    "AS_TOKEN": "as",
    "HEARTBEAT_URL": "",
    "PORT": "0",
    "OWNER_MXID": "@owner:gmbridge.local",
    "MEDIA_DIR": os.path.join(TMP, "media"),
    "MEDIA_MAX_BYTES": "26214400",
    "MEDIA_RETENTION_DAYS": "14",
})
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "relay"))
import relay

relay.init(os.path.join(TMP, "relay.db"))
relay_srv = ThreadingHTTPServer(("127.0.0.1", 0), relay.Handler)
threading.Thread(target=relay_srv.serve_forever, daemon=True).start()
BASE = f"http://127.0.0.1:{relay_srv.server_port}"
_n = [0]


def ev(sender, body, age=0, eid=None, room="!selftest:gmbridge.local"):
    _n[0] += 1
    return {
        "type": "m.room.message",
        "room_id": room,
        "sender": sender,
        "event_id": eid or f"$e{_n[0]}-{time.time()}",
        "origin_server_ts": int((time.time() - age) * 1000),
        "content": {"msgtype": "m.text", "body": body},
    }


def replace_edit(orig, body, eid=None):
    """The Matrix shape mautrix-gmessages sends for a Google Messages edit."""
    event = ev(orig["sender"], "* " + body, eid=eid, room=orig["room_id"])
    event["content"]["m.new_content"] = {"msgtype": "m.text", "body": body}
    event["content"]["m.relates_to"] = {"rel_type": "m.replace", "event_id": orig["event_id"]}
    event["content"]["com.beeper.dont_render_edited"] = True
    return event


def txn(events, token="hs"):
    _n[0] += 1
    req = urllib.request.Request(
        f"{BASE}/_matrix/app/v1/transactions/t{_n[0]}",
        method="PUT",
        data=json.dumps({"events": events}).encode(),
        headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"},
    )
    try:
        code = urllib.request.urlopen(req, timeout=10).status
    except urllib.error.HTTPError as err:
        code = err.code
    time.sleep(0.3)  # the relay answers the homeserver first, then files events
    return code


OWNER = "@owner:gmbridge.local"
GHOST = "@gmessages_abc.123:gmbridge.local"
SELF = relay.SELFTEST_MARK


class RelayTests(unittest.TestCase):
    def setUp(self):
        ROUTER.update(up=True, posts=[], sigs=[])
        BRIDGE["up"] = True
        relay.note_tick("outbox")
        relay.note_tick("heartbeat")

    def drain(self):
        relay.deliver_once()

    def test_01_outgoing_posted_inbound_not(self):
        outgoing = ev(OWNER, SELF + " outgoing")
        incoming = ev(GHOST, SELF + " inbound")
        before = relay.STORE.get("inbound_seen", 0)
        self.assertEqual(txn([outgoing, incoming]), 200)
        self.drain()
        self.assertEqual(len(ROUTER["posts"]), 1)
        posted = ROUTER["posts"][0]
        self.assertEqual(posted["event"], "gmessages:outgoing")
        self.assertEqual(posted["payload"]["direction"], "outgoing")
        self.assertEqual(posted["payload"]["source"], "gmessages-bridge")
        self.assertEqual(posted["payload"]["messageId"], outgoing["event_id"])
        self.assertNotIn("edited", posted["payload"])
        self.assertEqual(relay.STORE.get("inbound_seen", 0), before + 1)
        body, sig = ROUTER["sigs"][0]
        self.assertEqual(sig, "sha256=" + hmac.new(b"test-secret", body, hashlib.sha256).hexdigest())

    def test_02_dedupe(self):
        event = ev(OWNER, SELF + " dup")
        txn([event])
        txn([event])
        txn([dict(event)])
        self.drain()
        self.assertEqual(len(ROUTER["posts"]), 1)

    def test_03_stale_and_high_water_mark(self):
        self.assertEqual(relay.handle_event(ev(OWNER, "old catch-up", age=3600)), "stale-skipped")
        fresh = ev(OWNER, "fresh")
        relay.handle_event(fresh)
        hwm = relay.STORE.get("hwm_ms")
        self.assertGreaterEqual(hwm, fresh["origin_server_ts"])
        # an event 15 min older than the high-water mark is skipped even if it arrives now
        old = ev(OWNER, "behind hwm")
        old["origin_server_ts"] = hwm - 15 * 60 * 1000
        self.assertEqual(relay.handle_event(old), "stale-skipped")
        self.drain()
        self.assertEqual([p["payload"]["message"] for p in ROUTER["posts"]], ["fresh"])

    def test_04_otp_skipped(self):
        self.assertEqual(relay.handle_event(ev(OWNER, "Your verification code is 482913")), "otp-skipped")
        self.drain()
        self.assertEqual(ROUTER["posts"], [])

    def test_05_webhook_down_queues_then_delivers_once(self):
        ROUTER["up"] = False
        txn([ev(OWNER, SELF + " queued")])
        self.drain()
        self.assertEqual(relay.STORE.depth(), 1)
        row = relay.STORE.db.execute("SELECT attempts,next_try FROM outbox WHERE status='pending'").fetchone()
        self.assertEqual(row[0], 1)
        self.assertGreater(row[1], time.time())
        ROUTER["up"] = True
        relay.STORE.db.execute("UPDATE outbox SET next_try=0 WHERE status='pending'")
        self.drain()
        self.drain()
        self.assertEqual(len(ROUTER["posts"]), 1)
        self.assertEqual(relay.STORE.depth(), 0)

    def test_06_bridge_down_502_nothing_queued(self):
        bridge.shutdown()
        bridge.server_close()
        status = txn([ev(OWNER, SELF + " bridge down")])
        self.assertEqual(status, 502)
        self.drain()
        self.assertEqual(ROUTER["posts"], [])

    def test_07_bad_token_not_processed(self):
        BRIDGE["up"] = True
        # The bridge is gone after test 06. A bad token is still not a successful delivery.
        self.assertNotEqual(txn([ev(OWNER, SELF + " wrong token")], token="nope"), 200)
        self.drain()
        self.assertEqual(ROUTER["posts"], [])

    def test_08_state_alert_once_per_episode(self):
        relay.STATE_ALERT_AFTER = 0
        queued_before = relay.STORE.depth()
        for _ in range(3):
            relay.note_bridge_state({"remote_id": "x", "state_event": "BAD_CREDENTIALS"})
        self.assertEqual(relay.STORE.depth(), queued_before + 1)
        for _ in range(3):
            relay.note_bridge_state({"remote_id": "x", "state_event": "CONNECTED"})
        self.assertEqual(relay.STORE.depth(), queued_before + 2)
        self.drain()
        kinds = [p["payload"]["kind"] for p in ROUTER["posts"]]
        self.assertEqual(kinds, ["bridge-logged-out", "bridge-reconnected"])
        self.assertTrue(all(
            p["event"] == "bridge:alert" and p["payload"]["type"] == "bridge-alert"
            for p in ROUTER["posts"]
        ))

    def test_09_presigned_alert_verifies(self):
        signed = relay.presigned_outage_alert(time.time())
        body = signed["body"].encode()
        self.assertEqual(
            signed["signature"],
            "sha256=" + hmac.new(b"test-secret", body, hashlib.sha256).hexdigest(),
        )
        self.assertEqual(json.loads(body)["payload"]["kind"], "heartbeat-missing")

    def test_10_notice_skipped(self):
        notice = ev(OWNER, "Waiting for attachment photo.jpg")
        notice["content"]["msgtype"] = "m.notice"
        self.assertEqual(relay.handle_event(notice), "notice-skipped")
        # An edit whose new content is still a notice is not the owner's text either.
        orig = ev(OWNER, "hello")
        relay.handle_event(orig)
        edited = replace_edit(orig, "Waiting for attachment photo.jpg")
        edited["content"]["m.new_content"]["msgtype"] = "m.notice"
        edited["content"]["msgtype"] = "m.notice"
        self.assertEqual(relay.handle_event(edited), "notice-skipped")
        self.drain()
        self.assertEqual([p["payload"]["message"] for p in ROUTER["posts"]], ["hello"])

    def test_11_replace_edit_posted_once(self):
        orig = ev(OWNER, "hello there")
        self.assertEqual(relay.handle_event(orig), "queued")
        edited = replace_edit(orig, "hello there friend")
        self.assertEqual(relay.handle_event(edited), "queued")
        self.assertEqual(relay.handle_event(edited), "duplicate")
        again = replace_edit(orig, "hello there friend")
        self.assertEqual(relay.handle_event(again), "edit-identical-skipped")
        self.drain()
        self.assertEqual(
            [p["payload"]["message"] for p in ROUTER["posts"]],
            ["hello there", "hello there friend"],
        )
        edit_post = ROUTER["posts"][1]
        self.assertEqual(edit_post["event"], "gmessages:outgoing")
        self.assertTrue(edit_post["payload"]["edited"])
        self.assertEqual(edit_post["payload"]["replacesMessageId"], orig["event_id"])
        self.assertEqual(edit_post["payload"]["messageId"], edited["event_id"])
        body, sig = ROUTER["sigs"][1]
        self.assertEqual(sig, "sha256=" + hmac.new(b"test-secret", body, hashlib.sha256).hexdigest())

    def test_12_identical_replace_not_posted(self):
        orig = ev(OWNER, "same text")
        relay.handle_event(orig)
        self.assertEqual(relay.handle_event(replace_edit(orig, "same text")), "edit-identical-skipped")
        self.drain()
        self.assertEqual([p["payload"]["message"] for p in ROUTER["posts"]], ["same text"])
        self.assertNotIn("edited", ROUTER["posts"][0]["payload"])

    def test_13_same_timestamp_second_message_is_edit(self):
        # The live pilot delivered a Google Messages edit as a new event with the
        # original timestamp, not as m.replace. Same text is not posted again.
        orig = ev(OWNER, "on my way")
        relay.handle_event(orig)
        changed = ev(OWNER, "on my way, 5 min", room=orig["room_id"])
        changed["origin_server_ts"] = orig["origin_server_ts"]
        self.assertEqual(relay.handle_event(changed), "queued")
        repeat = ev(OWNER, "on my way, 5 min", room=orig["room_id"])
        repeat["origin_server_ts"] = orig["origin_server_ts"]
        self.assertEqual(relay.handle_event(repeat), "edit-identical-skipped")
        self.drain()
        edits = [p for p in ROUTER["posts"] if p["payload"].get("edited")]
        self.assertEqual(len(edits), 1)
        self.assertEqual(edits[0]["payload"]["replacesMessageId"], orig["event_id"])
        self.assertEqual(edits[0]["payload"]["message"], "on my way, 5 min")
        self.assertEqual(edits[0]["payload"]["messageId"], changed["event_id"])

    def test_14_same_timestamp_other_room_is_new(self):
        first = ev(OWNER, "room a")
        second = ev(OWNER, "room b", room="!other:gmbridge.local")
        second["origin_server_ts"] = first["origin_server_ts"]
        self.assertEqual(relay.handle_event(first), "queued")
        self.assertEqual(relay.handle_event(second), "queued")
        self.drain()
        self.assertEqual(len(ROUTER["posts"]), 2)
        self.assertTrue(all("edited" not in p["payload"] for p in ROUTER["posts"]))

    def test_15_inbound_edit_not_posted(self):
        event = ev(GHOST, "* hi")
        event["content"]["m.relates_to"] = {"rel_type": "m.replace", "event_id": "$x"}
        event["content"]["m.new_content"] = {"msgtype": "m.text", "body": "hi"}
        before = relay.STORE.get("inbound_seen", 0)
        self.assertEqual(relay.handle_event(event), "edit-skipped")
        self.assertEqual(relay.STORE.get("inbound_seen", 0), before)
        self.drain()
        self.assertEqual(ROUTER["posts"], [])

    def test_16_replace_without_new_content_uses_fallback_body(self):
        orig = ev(OWNER, "alpha")
        relay.handle_event(orig)
        edited = ev(OWNER, "* beta", room=orig["room_id"])
        edited["content"]["m.relates_to"] = {"rel_type": "m.replace", "event_id": orig["event_id"]}
        self.assertEqual(relay.handle_event(edited), "queued")
        self.drain()
        self.assertEqual(ROUTER["posts"][1]["payload"]["message"], "beta")
        self.assertEqual(ROUTER["posts"][1]["payload"]["replacesMessageId"], orig["event_id"])

    def test_17_placeholder_alone_posts_nothing(self):
        notice = ev(OWNER, "Waiting for attachment photo.jpg", room="!outmedia:gmbridge.local")
        notice["content"]["msgtype"] = "m.notice"
        self.assertEqual(relay.handle_event(notice), "notice-skipped")
        self.drain()
        self.assertEqual(ROUTER["posts"], [])

    def test_18_placeholder_then_image_posts_once(self):
        room = "!outmedia:gmbridge.local"
        notice = ev(OWNER, "Waiting for attachment photo.jpg", room=room)
        notice["content"]["msgtype"] = "m.notice"
        self.assertEqual(relay.handle_event(notice), "notice-skipped")
        MEDIA["photo1"] = b"jpeg"
        edited = replace_edit(notice, "photo.jpg")
        edited["content"]["m.new_content"] = {
            "msgtype": "m.image",
            "body": "photo.jpg",
            "url": "mxc://gmbridge.local/photo1",
            "info": {"mimetype": "image/jpeg", "size": 4},
        }
        self.assertEqual(relay.handle_event(edited), "queued")
        self.assertEqual(relay.handle_event(edited), "duplicate")
        again = replace_edit(notice, "photo.jpg")
        again["content"]["m.new_content"] = dict(edited["content"]["m.new_content"])
        self.assertEqual(relay.handle_event(again), "media-duplicate")
        self.drain()
        self.assertEqual(len(ROUTER["posts"]), 1)
        posted = ROUTER["posts"][0]
        self.assertEqual(posted["event"], "gmessages:outgoing")
        payload = posted["payload"]
        self.assertTrue(payload["hasMedia"])
        self.assertNotIn("edited", payload)
        self.assertNotIn("replacesMessageId", payload)
        self.assertEqual(payload["replacesPlaceholderId"], notice["event_id"])
        self.assertEqual(payload["message"], "")
        self.assertEqual(payload["msgType"], "m.image")
        self.assertEqual(payload["mimetype"], "image/jpeg")
        self.assertEqual(payload["fileName"], "photo.jpg")
        self.assertEqual(payload["sizeBytes"], 4)
        self.assertIsNone(payload.get("mediaError"))
        self.assertTrue(os.path.isfile(payload["mediaPath"]))
        self.assertEqual(os.stat(payload["mediaPath"]).st_mode & 0o777, 0o600)
        with open(payload["mediaPath"], "rb") as handle:
            self.assertEqual(handle.read(), b"jpeg")
        self.assertTrue(payload["googleMessageAt"])

    def test_19_direct_image_uses_legacy_download(self):
        V1_MISS.add("direct1")
        MEDIA["direct1"] = b"png!"
        image = ev(OWNER, "shot.png", room="!outmedia:gmbridge.local")
        image["content"] = {
            "msgtype": "m.image",
            "body": "A sunset",
            "filename": "shot.png",
            "url": "mxc://gmbridge.local/direct1",
            "info": {"mimetype": "image/png", "size": 4},
        }
        self.assertEqual(relay.handle_event(image), "queued")
        self.drain()
        payload = ROUTER["posts"][0]["payload"]
        self.assertEqual(payload["message"], "A sunset")
        self.assertEqual(payload["fileName"], "shot.png")
        self.assertEqual(payload["msgType"], "m.image")
        self.assertNotIn("replacesPlaceholderId", payload)
        self.assertNotIn("edited", payload)
        self.assertTrue(payload["mediaPath"].endswith(".png"))
        with open(payload["mediaPath"], "rb") as handle:
            self.assertEqual(handle.read(), b"png!")
        self.assertGreaterEqual(MEDIA_HITS["v3"], 1)
        self.assertEqual(MEDIA_AUTH["authorization"], "Bearer as")
        self.assertIn(urllib.parse.quote(relay.BOT_MXID, safe=""), MEDIA_AUTH["query"])

    def test_20_download_failure_still_posts(self):
        image = ev(OWNER, "gone.jpg", room="!outmedia:gmbridge.local")
        image["content"] = {
            "msgtype": "m.image",
            "body": "gone.jpg",
            "url": "mxc://gmbridge.local/missing-file",
            "info": {"mimetype": "image/jpeg", "size": 10},
        }
        self.assertEqual(relay.handle_event(image), "queued")
        self.drain()
        payload = ROUTER["posts"][0]["payload"]
        self.assertIsNone(payload["mediaPath"])
        self.assertEqual(payload["mediaError"], "HTTP 404")
        self.assertTrue(payload["hasMedia"])

    def test_21_oversized_media_is_not_saved(self):
        old = relay.MEDIA_MAX_BYTES
        relay.MEDIA_MAX_BYTES = 8
        try:
            image = ev(OWNER, "big.jpg", room="!outmedia:gmbridge.local")
            image["content"] = {
                "msgtype": "m.image",
                "body": "big.jpg",
                "url": "mxc://gmbridge.local/big1",
                "info": {"mimetype": "image/jpeg", "size": 50},
            }
            MEDIA["big1"] = b"y" * 50
            before = MEDIA_HITS["v1"]
            self.assertEqual(relay.handle_event(image), "queued")
            self.drain()
            payload = ROUTER["posts"][0]["payload"]
            self.assertIsNone(payload["mediaPath"])
            self.assertEqual(payload["mediaError"], "too large")
            self.assertEqual(MEDIA_HITS["v1"], before)
            image2 = ev(OWNER, "stream.jpg", room="!outmedia:gmbridge.local")
            image2["content"] = {
                "msgtype": "m.image",
                "body": "stream.jpg",
                "url": "mxc://gmbridge.local/stream1",
                "info": {"mimetype": "image/jpeg"},
            }
            MEDIA["stream1"] = b"z" * 20
            self.assertEqual(relay.handle_event(image2), "queued")
            self.drain()
            payload2 = ROUTER["posts"][1]["payload"]
            self.assertIsNone(payload2["mediaPath"])
            self.assertEqual(payload2["mediaError"], "too large")
        finally:
            relay.MEDIA_MAX_BYTES = old

    def test_22_retention_deletes_old_files_only(self):
        old_dir = os.path.join(relay.MEDIA_DIR, "2000-01-01")
        new_dir = os.path.join(relay.MEDIA_DIR, "2099-01-01")
        os.makedirs(old_dir, exist_ok=True)
        os.makedirs(new_dir, exist_ok=True)
        old = os.path.join(old_dir, "old.jpg")
        new = os.path.join(new_dir, "new.jpg")
        with open(old, "wb") as handle:
            handle.write(b"old")
        with open(new, "wb") as handle:
            handle.write(b"new")
        aged = time.time() - 30 * 86400
        os.utime(old, (aged, aged))
        self.assertGreaterEqual(relay.prune_media(), 1)
        self.assertFalse(os.path.exists(old))
        self.assertTrue(os.path.exists(new))
        with open(new, "rb") as handle:
            self.assertEqual(handle.read(), b"new")

    def test_23_inbound_text_posts_nothing(self):
        self.assertEqual(relay.handle_event(ev(GHOST, "hello from ada")), "inbound-counted")
        self.drain()
        self.assertEqual(ROUTER["posts"], [])

    def test_24_inbound_placeholder_then_image(self):
        room = "!inboundmedia:gmbridge.local"
        notice = ev(GHOST, "Waiting for attachment photo.jpg", room=room)
        notice["content"]["msgtype"] = "m.notice"
        self.assertEqual(relay.handle_event(notice), "inbound-counted")
        self.drain()
        self.assertEqual(ROUTER["posts"], [])
        MEDIA["in1"] = b"jpeg"
        edited = replace_edit(notice, "photo.jpg")
        edited["content"]["m.new_content"] = {
            "msgtype": "m.image",
            "body": "Look",
            "filename": "photo.jpg",
            "url": "mxc://gmbridge.local/in1",
            "info": {"mimetype": "image/jpeg", "size": 4},
        }
        self.assertEqual(relay.handle_event(edited), "incoming-media")
        self.assertEqual(relay.handle_event(edited), "duplicate")
        self.drain()
        self.assertEqual(len(ROUTER["posts"]), 1)
        posted = ROUTER["posts"][0]
        self.assertEqual(posted["event"], "gmessages:incoming-media")
        payload = posted["payload"]
        self.assertEqual(payload["sender"], "+15555550100")
        self.assertEqual(payload["senderName"], "Ada")
        self.assertEqual(payload["conversationId"], room)
        self.assertFalse(payload["isGroup"])
        self.assertEqual(payload["caption"], "Look")
        self.assertEqual(payload["fileName"], "photo.jpg")
        self.assertEqual(payload["replacesPlaceholderId"], notice["event_id"])
        self.assertNotIn("edited", payload)
        self.assertTrue(os.path.isfile(payload["mediaPath"]))
        with open(payload["mediaPath"], "rb") as handle:
            self.assertEqual(handle.read(), b"jpeg")
        self.assertIn("sentAt", payload)
        self.assertIn("originServerTs", payload)
        self.assertIn("googleMessageAt", payload)

    def test_25_inbound_direct_image_and_download_failure(self):
        room = "!inboundmedia:gmbridge.local"
        MEDIA["in2"] = b"png!"
        direct = ev(GHOST, "pic.png", room=room)
        direct["content"] = {
            "msgtype": "m.image",
            "body": "pic.png",
            "url": "mxc://gmbridge.local/in2",
            "info": {"mimetype": "image/png", "size": 4},
        }
        self.assertEqual(relay.handle_event(direct), "incoming-media")
        failed = ev(GHOST, "nope.jpg", room=room)
        failed["content"] = {
            "msgtype": "m.image",
            "body": "nope.jpg",
            "url": "mxc://gmbridge.local/in-missing",
            "info": {"mimetype": "image/jpeg", "size": 3},
        }
        self.assertEqual(relay.handle_event(failed), "incoming-media")
        self.drain()
        self.assertEqual([p["event"] for p in ROUTER["posts"]], [
            "gmessages:incoming-media",
            "gmessages:incoming-media",
        ])
        self.assertTrue(ROUTER["posts"][0]["payload"]["mediaPath"])
        self.assertIsNone(ROUTER["posts"][1]["payload"]["mediaPath"])
        self.assertEqual(ROUTER["posts"][1]["payload"]["mediaError"], "HTTP 404")
        self.assertEqual(ROUTER["posts"][1]["payload"]["sender"], "+15555550100")

    def test_26_inbound_sticker(self):
        room = "!inboundmedia:gmbridge.local"
        MEDIA["stk1"] = b"webp"
        sticker = ev(GHOST, "smile", room=room)
        sticker["type"] = "m.sticker"
        sticker["content"] = {
            "body": "smile",
            "url": "mxc://gmbridge.local/stk1",
            "info": {"mimetype": "image/webp", "size": 4},
        }
        self.assertEqual(relay.handle_event(sticker), "incoming-media")
        self.assertEqual(relay.handle_event(sticker), "duplicate")
        self.drain()
        self.assertEqual(len(ROUTER["posts"]), 1)
        posted = ROUTER["posts"][0]
        self.assertEqual(posted["event"], "gmessages:incoming-media")
        payload = posted["payload"]
        self.assertEqual(payload["msgType"], "m.sticker")
        self.assertEqual(payload["mimetype"], "image/webp")
        self.assertEqual(payload["fileName"], "smile")
        self.assertEqual(payload["caption"], "")
        self.assertEqual(payload["sender"], "+15555550100")
        self.assertEqual(payload["conversationId"], room)
        self.assertNotIn("edited", payload)
        self.assertTrue(payload["mediaPath"].endswith(".webp"))
        with open(payload["mediaPath"], "rb") as handle:
            self.assertEqual(handle.read(), b"webp")

    def test_27_download_timeout_still_posts(self):
        STALL_IDS.add("stall1")
        old = relay.MEDIA_FETCH_SECONDS
        relay.MEDIA_FETCH_SECONDS = 0.4
        try:
            image = ev(OWNER, "slow.jpg", room="!outmedia:gmbridge.local")
            image["content"] = {
                "msgtype": "m.image",
                "body": "slow.jpg",
                "url": "mxc://gmbridge.local/stall1",
                "info": {"mimetype": "image/jpeg", "size": 4},
            }
            started = time.monotonic()
            self.assertEqual(relay.handle_event(image), "queued")
            elapsed = time.monotonic() - started
            self.drain()
            payload = ROUTER["posts"][0]["payload"]
            self.assertIsNone(payload["mediaPath"])
            self.assertEqual(payload["mediaError"], "download timed out")
            self.assertTrue(payload["hasMedia"])
            self.assertLess(elapsed, 1.5)
        finally:
            relay.MEDIA_FETCH_SECONDS = old

    def test_28_hanging_heartbeat_hits_deadline(self):
        # urlopen's timeout does not cover DNS. A call that ignores its socket
        # timeout still has to return when the wall-clock deadline passes.
        release = threading.Event()

        def hang(*_args, **_kwargs):
            release.wait(5)

        old = (relay.HB_URL, relay.HB_SECRET, relay.HEARTBEAT_HTTP_SECONDS)
        relay.HB_URL = "http://127.0.0.1:9/heartbeat"
        relay.HB_SECRET = "test-secret"
        relay.HEARTBEAT_HTTP_SECONDS = 0.5
        before = relay.STORE.get("last_heartbeat_ok")
        try:
            with patch("relay.urllib.request.urlopen", hang):
                try:
                    started = time.monotonic()
                    with self.assertRaises(TimeoutError) as caught:
                        relay.heartbeat_once()
                    elapsed = time.monotonic() - started
                finally:
                    release.set()
            self.assertIn("deadline exceeded", str(caught.exception))
            self.assertLess(elapsed, 3)
            self.assertEqual(relay.STORE.get("last_heartbeat_ok"), before)
            release = threading.Event()

            def hang_outbox(*_args, **_kwargs):
                release.wait(5)

            old_outbox = relay.OUTBOX_HTTP_SECONDS
            relay.OUTBOX_HTTP_SECONDS = 0.5
            try:
                with patch("relay.urllib.request.urlopen", hang_outbox):
                    try:
                        started = time.monotonic()
                        with self.assertRaises(TimeoutError) as caught:
                            relay.post_router(b"{}")
                        self.assertLess(time.monotonic() - started, 3)
                        self.assertIn("deadline exceeded", str(caught.exception))
                    finally:
                        release.set()
            finally:
                relay.OUTBOX_HTTP_SECONDS = old_outbox
        finally:
            relay.HB_URL, relay.HB_SECRET, relay.HEARTBEAT_HTTP_SECONDS = old

    def test_29_unexpected_exception_does_not_kill_loops(self):
        # RuntimeError and AttributeError are outside the old network-error tuple.
        # Either one used to kill the heartbeat thread with nothing logged.
        brief = relay.err_brief(RuntimeError(
            "post failed https://example.com/heartbeat-hook sha256=abc123 test-secret",
        ))
        self.assertEqual(brief, "RuntimeError: post failed <url> sha256=<redacted> <redacted>")
        self.assertNotIn("example.com", brief)
        self.assertNotIn("abc123", brief)
        self.assertNotIn("test-secret", brief)

        stop = threading.Event()
        calls = []

        def boom(*_args, **_kwargs):
            calls.append(1)
            raise RuntimeError(
                "post failed https://example.com/heartbeat-hook sha256=abc123 test-secret",
            )

        old_once = relay.heartbeat_once
        old_interval = relay.HB_INTERVAL
        old_url, old_secret = relay.HB_URL, relay.HB_SECRET
        relay.heartbeat_once = boom
        relay.HB_INTERVAL = 0.05
        relay.HB_URL = "http://127.0.0.1:9/heartbeat"
        relay.HB_SECRET = "test-secret"
        thread = None
        try:
            with self.assertLogs("relay", level="WARNING") as logs:
                thread = threading.Thread(target=relay.heartbeat_loop, args=(stop,), daemon=True)
                thread.start()
                deadline = time.monotonic() + 2
                while len(calls) < 2 and time.monotonic() < deadline:
                    time.sleep(0.01)
                stop.set()
                thread.join(2)
            self.assertFalse(thread.is_alive())
            self.assertGreaterEqual(len(calls), 2)
            text = "\n".join(logs.output)
            self.assertIn("heartbeat failed", text)
            self.assertIn("RuntimeError", text)
            self.assertNotIn("example.com", text)
            self.assertNotIn("abc123", text)
            self.assertNotIn("https://", text)
            self.assertNotIn("test-secret", text)
        finally:
            stop.set()
            if thread is not None:
                thread.join(2)
            relay.heartbeat_once = old_once
            relay.HB_INTERVAL = old_interval
            relay.HB_URL, relay.HB_SECRET = old_url, old_secret

        stop = threading.Event()
        calls = []

        def outbox_boom():
            calls.append(1)
            raise AttributeError("not a network error")

        old_deliver = relay.deliver_once
        old_outbox = relay.OUTBOX_INTERVAL
        relay.deliver_once = outbox_boom
        relay.OUTBOX_INTERVAL = 0.05
        thread = None
        try:
            with self.assertLogs("relay", level="WARNING") as logs:
                thread = threading.Thread(target=relay.outbox_loop, args=(stop,), daemon=True)
                thread.start()
                deadline = time.monotonic() + 2
                while len(calls) < 2 and time.monotonic() < deadline:
                    time.sleep(0.01)
                stop.set()
                thread.join(2)
            self.assertFalse(thread.is_alive())
            self.assertGreaterEqual(len(calls), 2)
            text = "\n".join(logs.output)
            self.assertIn("outbox failed", text)
            self.assertIn("AttributeError", text)
            self.assertIn("not a network error", text)
        finally:
            stop.set()
            if thread is not None:
                thread.join(2)
            relay.deliver_once = old_deliver
            relay.OUTBOX_INTERVAL = old_outbox

    def test_30_stale_tick_exits_and_health_is_503(self):
        self.assertEqual(relay.STALE_FLOOR, 15 * 60)
        self.assertEqual(relay.loop_limit("heartbeat"), max(3 * relay.HB_INTERVAL, relay.STALE_FLOOR))
        self.assertEqual(relay.loop_limit("outbox"), max(3 * relay.OUTBOX_INTERVAL, relay.STALE_FLOOR))
        status, body = health()
        self.assertEqual(status, 200)
        self.assertTrue(body["ok"])
        self.assertEqual(body["stale"], [])
        with patch("relay.os._exit") as exit_:
            relay.supervisor_once()
            exit_.assert_not_called()
            limit = relay.loop_limit("heartbeat")
            relay.note_tick("heartbeat", at=time.time() - limit - 5)
            try:
                with self.assertLogs("relay", level="ERROR") as logs:
                    relay.supervisor_once()
                exit_.assert_called_once_with(1)
                text = "\n".join(logs.output)
                self.assertIn("heartbeat", text)
                self.assertIn("exiting", text)
                self.assertNotIn("outbox", text)
                status, body = health()
                self.assertEqual(status, 503)
                self.assertFalse(body["ok"])
                self.assertEqual(body["stale"], ["heartbeat"])
            finally:
                relay.note_tick("heartbeat")
                relay.note_tick("outbox")
        status, body = health()
        self.assertEqual(status, 200)
        self.assertEqual(body["stale"], [])

    def test_31_long_wait_is_short_sleeps(self):
        # time.sleep(300) has stayed in hrtimer_nanosleep. The heartbeat loop
        # and the supervisor must wait through the short-sleep helper.
        self.assertEqual(relay.MAX_SLEEP, 5)
        self.assertGreater(relay.HB_INTERVAL, relay.MAX_SLEEP)
        self.assertGreater(relay.SUPERVISOR_INTERVAL, relay.MAX_SLEEP)
        self._assert_chunked_wait(relay._wait, 300)
        old_url, old_secret = relay.HB_URL, relay.HB_SECRET
        old_interval = relay.HB_INTERVAL
        relay.HB_URL = ""
        relay.HB_SECRET = ""
        relay.HB_INTERVAL = 300
        try:
            self._assert_chunked_wait(relay.heartbeat_loop, 300)
            self._assert_chunked_wait(relay.supervisor_loop, relay.SUPERVISOR_INTERVAL)
        finally:
            relay.HB_URL, relay.HB_SECRET = old_url, old_secret
            relay.HB_INTERVAL = old_interval

    def _assert_chunked_wait(self, fn, seconds):
        sleeps = []
        clock = {"wall": 1_700_000_000.0, "mono": 5_000.0}
        stop = threading.Event()
        exited = []

        def wall():
            return clock["wall"]

        def mono():
            return clock["mono"]

        def short_sleep(amount):
            sleeps.append(amount)
            clock["wall"] += amount
            clock["mono"] += amount
            if sum(sleeps) >= seconds:
                stop.set()

        def refuse_exit(code):
            exited.append(code)

        with relay._ticks_lock:
            saved = dict(relay._ticks)
        try:
            with patch("relay.time.time", wall), patch("relay.time.monotonic", mono), patch(
                "relay.time.sleep", short_sleep
            ), patch("relay.os._exit", refuse_exit):
                relay.note_tick("outbox")
                relay.note_tick("heartbeat")
                if fn is relay._wait:
                    fn(stop, seconds)
                else:
                    thread = threading.Thread(target=fn, args=(stop,), daemon=True)
                    thread.start()
                    thread.join(2)
                    self.assertFalse(thread.is_alive())
        finally:
            with relay._ticks_lock:
                relay._ticks.clear()
                relay._ticks.update(saved)
        self.assertEqual(exited, [])
        self.assertGreaterEqual(sum(sleeps), seconds)
        self.assertGreater(len(sleeps), 1)
        self.assertTrue(all(0 < amount <= relay.MAX_SLEEP for amount in sleeps))


def health():
    try:
        with urllib.request.urlopen(BASE + "/_relay/health", timeout=5) as resp:
            return resp.status, json.loads(resp.read())
    except urllib.error.HTTPError as err:
        return err.code, json.loads(err.read() or b"{}")


if __name__ == "__main__":
    unittest.main(verbosity=2)
