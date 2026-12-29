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
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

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
os.environ.update({
    "ROUTER_WEBHOOK_URL": f"http://127.0.0.1:{router.server_port}/hook",
    "ROUTER_WEBHOOK_SECRET": "test-secret",
    "BRIDGE_URL": f"http://127.0.0.1:{bridge.server_port}",
    "HS_URL": "http://127.0.0.1:1",
    "HS_TOKEN": "hs",
    "AS_TOKEN": "as",
    "HEARTBEAT_URL": "",
    "PORT": "0",
    "OWNER_MXID": "@owner:gmbridge.local",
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


if __name__ == "__main__":
    unittest.main(verbosity=2)
