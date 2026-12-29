import test from "node:test";
import assert from "node:assert/strict";
import { onHeartbeat, onAlarm, onAlertResult, STALE_MS, RETRY_MS, MAX_SEND_ATTEMPTS } from "./logic.js";

const P = { body: "{}", signature: "sha256=x" };
function sim(events) {
  // events: [["hb", t] | ["alarm", t, sendOk?]] -> counts of alerts delivered and recoveries
  let s = {}, alerts = 0, recoveries = 0, sends = 0;
  for (const [kind, t, ok = true] of events) {
    if (kind === "hb") { const r = onHeartbeat(s, { meta: {}, presigned: P }, t); s = r.state; if (r.response.recovered) recoveries++; }
    else { const r = onAlarm(s, t); s = r.state; if (r.send) { sends++; const r2 = onAlertResult(s, ok, t); s = r2.state; if (ok) alerts++; } }
  }
  return { s, alerts, recoveries, sends };
}
const M = 60 * 1000;

test("no alert while heartbeats keep arriving", () => {
  const ev = []; for (let t = 0; t < 120 * M; t += 5 * M) { ev.push(["hb", t]); ev.push(["alarm", t + 1]); }
  assert.equal(sim(ev).alerts, 0);
});
test("one alert per outage even if the alarm fires many times", () => {
  const ev = [["hb", 0]]; for (let t = STALE_MS; t < 6 * 3600 * 1000; t += 5 * M) ev.push(["alarm", t]);
  const r = sim(ev); assert.equal(r.alerts, 1); assert.equal(r.sends, 1); assert.equal(r.s.alertOpen, true);
});
test("alarm before 20 minutes does not alert", () => {
  assert.equal(sim([["hb", 0], ["alarm", STALE_MS - 1]]).alerts, 0);
});
test("exactly one recovery notice, then a new outage alerts again once", () => {
  const r = sim([["hb", 0], ["alarm", STALE_MS], ["alarm", STALE_MS + 5 * M], ["hb", 2 * STALE_MS], ["hb", 2 * STALE_MS + 5 * M],
                 ["alarm", 4 * STALE_MS], ["alarm", 4 * STALE_MS + 5 * M]]);
  assert.equal(r.alerts, 2); assert.equal(r.recoveries, 1);
});
test("recovery is reported once and carries downSince", () => {
  let s = onAlertResult(onAlarm(onHeartbeat({}, { presigned: P }, 1000).state, 1000 + STALE_MS).state, true, 1000 + STALE_MS).state;
  const r = onHeartbeat(s, { presigned: P }, 1000 + 2 * STALE_MS);
  assert.deepEqual(r.response.recovered.downSince, 1);
  assert.equal(onHeartbeat(r.state, { presigned: P }, 1000 + 2 * STALE_MS + M).response.recovered, undefined);
});
test("failed deliveries retry, deliver once, and stop after the cap", () => {
  const ev = [["hb", 0], ["alarm", STALE_MS, false], ["alarm", STALE_MS + RETRY_MS, false], ["alarm", STALE_MS + 2 * RETRY_MS, true],
              ["alarm", STALE_MS + 3 * RETRY_MS, true]];
  const r = sim(ev); assert.equal(r.alerts, 1); assert.equal(r.sends, 3);
  const ev2 = [["hb", 0]]; for (let i = 0; i < MAX_SEND_ATTEMPTS + 5; i++) ev2.push(["alarm", STALE_MS + i * RETRY_MS, false]);
  assert.equal(sim(ev2).sends, MAX_SEND_ATTEMPTS);
});
test("never armed (no heartbeat yet) never alerts", () => {
  assert.equal(sim([["alarm", 10 * STALE_MS]]).sends, 0);
});
