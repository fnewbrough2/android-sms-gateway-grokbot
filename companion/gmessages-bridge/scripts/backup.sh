#!/usr/bin/env bash
# Crash-consistent backup of this companion directory, including data/ and .env.
# Containers are paused for the few seconds tar takes, then unpaused.
# The archive holds the Google session cookies and, unless BACKUP_EXCLUDE_MEDIA=1, data/media.
# The archive is mode 600. Keep it private.
# Keeps the newest KEEP archives (default 7).
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
env_get() {
  grep -E "^$1=" "$ROOT/.env" | head -1 | cut -d= -f2- | tr -d '"' | tr -d "'" || true
}
if [ -f "$ROOT/.env" ]; then
  if [ -z "${BACKUP_DIR:-}" ]; then
    BACKUP_DIR=$(env_get BACKUP_DIR)
  fi
  if [ -z "${BACKUP_EXCLUDE_MEDIA:-}" ]; then
    BACKUP_EXCLUDE_MEDIA=$(env_get BACKUP_EXCLUDE_MEDIA)
  fi
fi
DEST=${BACKUP_DIR:-${DEST:-"$HOME/gmessages-bridge-backups"}}
KEEP=${KEEP:-7}
umask 077
mkdir -p "$DEST"
chmod 700 "$DEST"
STAMP=$(date +%Y-%m-%d_%H%M%S)
OUT="$DEST/gmessages-bridge-$STAMP.tar.zst"
docker_cmd=${DOCKER:-sudo docker}
cd "$ROOT"
PAUSED=0
if $docker_cmd compose ps -q --status running | grep -q .; then
  $docker_cmd compose pause >/dev/null && PAUSED=1
fi
trap '[ "$PAUSED" = 1 ] && '"$docker_cmd"' compose unpause >/dev/null || true' EXIT
exclude_media=()
if [ "${BACKUP_EXCLUDE_MEDIA:-}" = "1" ]; then
  exclude_media+=(--exclude='gmessages-bridge/data/media')
fi
$docker_cmd tar --zstd -cf "$OUT" -C "$(dirname "$ROOT")" \
  --exclude='gmessages-bridge/tests/__pycache__' \
  --exclude='gmessages-bridge/**/__pycache__' \
  "${exclude_media[@]}" \
  "$(basename "$ROOT")"
if [ "$PAUSED" = 1 ]; then
  $docker_cmd compose unpause >/dev/null
  PAUSED=0
fi
if [ "$(id -u)" -eq 0 ]; then
  chmod 600 "$OUT"
else
  sudo chown "$(id -u):$(id -g)" "$OUT"
  chmod 600 "$OUT"
fi
zstd -tq "$OUT"
ls -1t "$DEST"/gmessages-bridge-*.tar.zst | tail -n +"$((KEEP + 1))" | xargs -r rm -f
echo "$OUT $(stat -c %s "$OUT") $(md5sum "$OUT" | cut -d' ' -f1)"
