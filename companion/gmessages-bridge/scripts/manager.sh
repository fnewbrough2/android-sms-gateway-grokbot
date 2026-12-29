#!/usr/bin/env bash
# Open mautrix-manager, logged into the local homeserver as the owner, pointed at the local bridge.
# Set MAUTRIX_MANAGER_BIN in .env to the mautrix-manager binary. See the README for where to get it.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
env_get() {
  grep -E "^$1=" "$ROOT/.env" | head -1 | cut -d= -f2- | tr -d '"' | tr -d "'" || true
}
[ -f "$ROOT/.env" ] || { echo "missing .env" >&2; exit 1; }
APP=$(env_get MAUTRIX_MANAGER_BIN)
LOCALPART=$(env_get OWNER_LOCALPART)
TUWUNEL_PORT=$(env_get TUWUNEL_PORT)
APP=${APP:-}
LOCALPART=${LOCALPART:-owner}
TUWUNEL_PORT=${TUWUNEL_PORT:-18008}
BRIDGE_PORT=$(env_get BRIDGE_PORT)
BRIDGE_PORT=${BRIDGE_PORT:-29336}
export TUWUNEL_URL="http://127.0.0.1:${TUWUNEL_PORT}"
export BRIDGE_URL="http://127.0.0.1:${BRIDGE_PORT}"
if [ -z "$APP" ] || [ ! -x "$APP" ]; then
  echo "Set MAUTRIX_MANAGER_BIN in .env to the mautrix-manager binary." >&2
  exit 1
fi
UD=$ROOT/data/manager/electron
export DISPLAY="${DISPLAY:-:0}"
mkdir -p "$UD"
chmod 700 "$ROOT/data/manager" "$UD"
if pgrep -f -- "--user-data-dir=$UD" >/dev/null; then
  command -v xdotool >/dev/null && xdotool search --name mautrix-manager windowactivate 2>/dev/null || true
  exit 0
fi
if [ ! -f "$ROOT/data/manager/seeded" ]; then
  # A Matrix token for the owner, via the internal double-puppet appservice. There is no password.
  ( umask 077
    set -a
    # shellcheck disable=SC1091
    . "$ROOT/data/relay/tokens.env"
    set +a
    curl -sf -X POST -H "Authorization: Bearer $DP_AS_TOKEN" -H 'Content-Type: application/json' \
      -d "{\"type\":\"m.login.application_service\",\"identifier\":{\"type\":\"m.id.user\",\"user\":\"${LOCALPART}\"},\"initial_device_display_name\":\"mautrix-manager\"}" \
      "http://127.0.0.1:${TUWUNEL_PORT}/_matrix/client/v3/login" > "$ROOT/data/manager/login.json" )
  node "$ROOT/scripts/manager_seed.mjs" "$APP" "$UD" "$ROOT/data/manager/login.json" 9339
  touch "$ROOT/data/manager/seeded"
fi
nohup "$APP" --user-data-dir="$UD" >"$ROOT/data/manager/manager.log" 2>&1 &
disown
