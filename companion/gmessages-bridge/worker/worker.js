// gmessages-bridge-watchdog: dead-man's switch for the Google Messages bridge.
// The relay POSTs a signed heartbeat every 5 min (metadata only, plus a pre-signed
// outage alert, so the webhook secret never leaves the machine that runs the relay).
// A Durable Object alarm fires 20 min after the last heartbeat and posts that alert ONCE per outage.
import { DurableObject } from "cloudflare:workers";
import { onHeartbeat, onAlarm, onAlertResult } from "./logic.js";

const enc = new TextEncoder();
const hex = (buf) => [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, "0")).join("");
async function sha256Hex(bytes) { return hex(await crypto.subtle.digest("SHA-256", bytes)); }
async function hmacHex(secret, msg) {
  const key = await crypto.subtle.importKey("raw", enc.encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return hex(await crypto.subtle.sign("HMAC", key, enc.encode(msg)));
}
function safeEqual(a, b) {
  if (typeof a !== "string" || typeof b !== "string" || a.length !== b.length) return false;
  let d = 0; for (let i = 0; i < a.length; i++) d |= a.charCodeAt(i) ^ b.charCodeAt(i); return d === 0;
}
const json = (obj, status = 200) => new Response(JSON.stringify(obj), { status, headers: { "content-type": "application/json" } });

async function verify(req, env, bodyBytes) {
  const ts = req.headers.get("X-GrokBot-Timestamp") || "";
  const sig = req.headers.get("X-GrokBot-Signature") || "";
  if (!/^\d+$/.test(ts) || Math.abs(Date.now() / 1000 - Number(ts)) > 300) return false;
  const path = new URL(req.url).pathname;
  const expected = "sha256=" + await hmacHex(env.HEARTBEAT_SECRET, `${ts}.${req.method}.${path}.${await sha256Hex(bodyBytes)}`);
  return safeEqual(sig, expected);
}

export class Watchdog extends DurableObject {
  async load() { return (await this.ctx.storage.get("s")) || {}; }
  async heartbeat(hb) {
    const r = onHeartbeat(await this.load(), hb, Date.now());
    await this.ctx.storage.put("s", r.state);
    await this.ctx.storage.setAlarm(r.alarmAt);
    return r.response;
  }
  async status() {
    const s = await this.load();
    return { lastHeartbeatAt: s.lastTs ? new Date(s.lastTs).toISOString() : null, alertOpen: !!s.alertOpen,
             alertedAt: s.alertedAt ? new Date(s.alertedAt).toISOString() : null, sendAttempts: s.sendAttempts || 0,
             hasPresignedAlert: !!s.presigned, last: s.last || null };
  }
  async alarm() {
    const now = Date.now();
    const r = onAlarm(await this.load(), now);
    let state = r.state, next = r.alarmAt;
    if (r.send) {
      let ok = false;
      try {
        const resp = await fetch(this.env.ROUTER_URL, { method: "POST", body: state.presigned.body, headers: {
          "content-type": "application/json; charset=utf-8", "user-agent": "gmessages-bridge-watchdog/1.0",
          "X-Hub-Signature-256": state.presigned.signature } });
        ok = resp.ok;
      } catch (e) { ok = false; }
      const r2 = onAlertResult(state, ok, now);
      state = r2.state; next = r2.alarmAt;
    }
    await this.ctx.storage.put("s", state);
    if (next) await this.ctx.storage.setAlarm(next);
  }
}

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    const stub = env.WATCHDOG.getByName("gmessages-bridge");
    if (url.pathname === "/health" && req.method === "GET") return json({ ok: true, service: "gmessages-bridge-watchdog" });
    if (url.pathname === "/v1/heartbeat" && req.method === "POST") {
      const body = new Uint8Array(await req.arrayBuffer());
      if (body.length > 65536) return json({ error: "too large" }, 413);
      if (!(await verify(req, env, body))) return json({ error: "unauthorized" }, 401);
      let hb; try { hb = JSON.parse(new TextDecoder().decode(body)); } catch { return json({ error: "bad json" }, 400); }
      const meta = { ts: hb.ts, relay_version: hb.relay_version, uptime_s: hb.uptime_s, bridge: hb.bridge, counters: hb.counters };
      const presigned = hb.presigned_alert && typeof hb.presigned_alert.body === "string" && typeof hb.presigned_alert.signature === "string"
        ? { body: hb.presigned_alert.body, signature: hb.presigned_alert.signature } : null;
      return json(await stub.heartbeat({ meta, presigned }));
    }
    if (url.pathname === "/v1/status" && req.method === "GET") {
      if (!(await verify(req, env, new Uint8Array()))) return json({ error: "unauthorized" }, 401);
      return json(await stub.status());
    }
    return json({ error: "not found" }, 404);
  },
};
