#!/usr/bin/env bash
# Fresh setup or a rebuild. Idempotent. Copy .env.example to .env first.
set -euo pipefail
cd "$(dirname "$0")/.."
if [ ! -f .env ]; then
  echo "missing .env. Copy .env.example to .env, fill in the webhook, and chmod 600." >&2
  exit 1
fi
python3 scripts/configure.py
docker_cmd=${DOCKER:-sudo docker}
$docker_cmd compose up -d
env_get() {
  grep -E "^$1=" .env | head -1 | cut -d= -f2- | tr -d '"' | tr -d "'" || true
}
bridge_port=$(env_get BRIDGE_PORT)
tuwunel_port=$(env_get TUWUNEL_PORT)
localpart=$(env_get OWNER_LOCALPART)
bridge_port=${bridge_port:-29336}
tuwunel_port=${tuwunel_port:-18008}
localpart=${localpart:-owner}
for _ in $(seq 1 60); do
  curl -sf "http://127.0.0.1:${bridge_port}/_matrix/mau/ready" >/dev/null && break
  sleep 2
done
set -a
# shellcheck disable=SC1091
. data/relay/tokens.env
set +a
# The owner's Matrix user, which is the double-puppet target. 400 M_USER_IN_USE on a re-run is fine.
curl -s -X POST -H "Authorization: Bearer $DP_AS_TOKEN" -H 'Content-Type: application/json' \
  -d "{\"type\":\"m.login.application_service\",\"username\":\"${localpart}\",\"inhibit_login\":true}" \
  "http://127.0.0.1:${tuwunel_port}/_matrix/client/v3/register" \
  | grep -oE '"(user_id|errcode)":"[^"]*"' || true
$docker_cmd compose ps
