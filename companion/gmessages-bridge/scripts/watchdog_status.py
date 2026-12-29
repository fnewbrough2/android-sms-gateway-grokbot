#!/usr/bin/env python3
"""Show what the Cloudflare watchdog last stored. No secrets are printed.

Signs GET /v1/status with HEARTBEAT_SECRET from .env. HEARTBEAT_URL is the
relay's POST /v1/heartbeat URL; /v1/status is the same host and path prefix.
"""
import hashlib
import hmac
import json
import os
import sys
import time
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def load_env():
    found = {}
    path = os.path.join(ROOT, ".env")
    if not os.path.exists(path):
        raise SystemExit("missing .env")
    with open(path, encoding="utf-8") as handle:
        for raw in handle:
            line = raw.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, value = line.split("=", 1)
            found[key.strip()] = value.strip().strip('"').strip("'")
    return found


def main():
    env = load_env()
    heartbeat = env.get("HEARTBEAT_URL") or ""
    secret = env.get("HEARTBEAT_SECRET") or ""
    if not heartbeat or not secret:
        raise SystemExit("HEARTBEAT_URL and HEARTBEAT_SECRET must be set in .env")
    url = heartbeat.rsplit("/v1/", 1)[0] + "/v1/status"
    ts = str(int(time.time()))
    canon = "{}.GET./v1/status.{}".format(ts, hashlib.sha256(b"").hexdigest())
    sig = "sha256=" + hmac.new(secret.encode(), canon.encode(), hashlib.sha256).hexdigest()
    req = urllib.request.Request(url, headers={
        "X-GrokBot-Timestamp": ts,
        "X-GrokBot-Signature": sig,
        "User-Agent": "gmessages-bridge-status/1.0",
    })
    print(json.dumps(json.loads(urllib.request.urlopen(req, timeout=15).read()), indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
