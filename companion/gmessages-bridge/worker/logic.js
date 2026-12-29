// Pure alert state machine for the gmessages-bridge watchdog (unit-tested in logic.test.mjs).
// One alert per outage, one recovery notice when heartbeats return. Never a stream.
export const STALE_MS = 20 * 60 * 1000;      // no heartbeat for 20 min = outage
export const RETRY_MS = 5 * 60 * 1000;       // failed alert delivery retry
export const MAX_SEND_ATTEMPTS = 12;         // stop retrying a failing delivery after ~1 h

export function onHeartbeat(state, hb, now) {
  const s = { ...state };
  let recovered = null;
  if (s.alertOpen) {
    recovered = { downSince: Math.floor((s.lastTs ?? now) / 1000), alertedAt: Math.floor((s.alertedAt || now) / 1000) };
  }
  s.alertOpen = false;
  s.alertedAt = null;
  s.sendAttempts = 0;
  s.lastTs = now;
  s.last = hb.meta || null;
  if (hb.presigned) s.presigned = hb.presigned;
  return { state: s, response: recovered ? { ok: true, recovered } : { ok: true }, alarmAt: now + STALE_MS };
}

export function onAlarm(state, now) {
  const s = { ...state };
  if (s.lastTs == null) return { state: s, send: false, alarmAt: null };               // never armed
  if (s.alertOpen) return { state: s, send: false, alarmAt: null };              // already alerted this outage
  if (now - s.lastTs < STALE_MS) return { state: s, send: false, alarmAt: s.lastTs + STALE_MS };
  if (!s.presigned || (s.sendAttempts || 0) >= MAX_SEND_ATTEMPTS) return { state: s, send: false, alarmAt: null };
  return { state: s, send: true, alarmAt: null };
}

export function onAlertResult(state, ok, now) {
  const s = { ...state };
  if (ok) {
    s.alertOpen = true;
    s.alertedAt = now;
    return { state: s, alarmAt: null };
  }
  s.sendAttempts = (s.sendAttempts || 0) + 1;
  return { state: s, alarmAt: s.sendAttempts < MAX_SEND_ATTEMPTS ? now + RETRY_MS : null };
}
