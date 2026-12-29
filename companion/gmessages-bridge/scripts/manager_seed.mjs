// One-time: pre-fill mautrix-manager's local storage so it opens already logged into the
// local Matrix homeserver and already knows the local Google Messages bridge.
// A Chrome DevTools port is opened on 127.0.0.1 only while seeding, before any Google login
// exists, and the app is then closed. Later launches (manager.sh) do not open a debug port.
import { spawn } from "node:child_process";
import { readFileSync } from "node:fs";

const [app, userData, loginJson, port] = process.argv.slice(2);
const login = JSON.parse(readFileSync(loginJson, "utf8"));
const child = spawn(app, [
  "--user-data-dir=" + userData,
  "--remote-debugging-address=127.0.0.1",
  "--remote-debugging-port=" + port,
], { stdio: "ignore", env: process.env });
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
let page;
for (let i = 0; i < 60 && !page; i++) {
  await sleep(500);
  try {
    const listed = await (await fetch(`http://127.0.0.1:${port}/json`)).json();
    page = listed.find((tab) => tab.type === "page" && tab.url.includes("index.html"));
  } catch {
    // The window is not up yet.
  }
}
if (!page) {
  child.kill();
  console.error("seed: manager window not found");
  process.exit(1);
}
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((resolve, reject) => {
  ws.onopen = resolve;
  ws.onerror = reject;
});
let id = 0;
const pending = new Map();
ws.onmessage = (message) => {
  const data = JSON.parse(message.data);
  if (pending.has(data.id)) {
    pending.get(data.id)(data);
    pending.delete(data.id);
  }
};
const send = (method, params) => new Promise((resolve) => {
  const next = ++id;
  pending.set(next, resolve);
  ws.send(JSON.stringify({ id: next, method, params }));
});
const homeserver = process.env.TUWUNEL_URL || "http://127.0.0.1:18008";
const bridgeUrl = process.env.BRIDGE_URL || "http://127.0.0.1:29336";
const vals = {
  matrix_homeserver_url: homeserver,
  user_id: login.user_id,
  access_token: login.access_token,
  bridges: JSON.stringify({ [bridgeUrl]: { external: false } }),
};
const expr = "(() => { const v = " + JSON.stringify(vals)
  + "; for (const k in v) localStorage.setItem(k, v[k]); return Object.keys(v).filter(k => localStorage.getItem(k) === v[k]).length; })()";
const result = await send("Runtime.evaluate", { expression: expr, returnByValue: true });
const written = result.result?.result?.value;
ws.close();
child.kill("SIGTERM");
await sleep(2500);
if (written !== 4) {
  console.error("seed: failed, wrote " + written);
  process.exit(1);
}
console.log("seed: ok (homeserver, owner login, bridge URL)");
