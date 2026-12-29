#!/usr/bin/env python3
"""Write the bridge config, the appservice registration, and tuwunel.toml.

Idempotent. Secrets (appservice tokens, the provisioning secret, the double-puppet
token) are generated on the first run and kept after that. Nothing secret is printed.

Reads ../.env and docker-compose.yml. Requires PyYAML and Docker:

    pip install pyyaml
    python3 scripts/configure.py
"""
import os
import re
import secrets
import shlex
import subprocess
import sys

import yaml

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BR = os.path.join(ROOT, "data", "bridge")
CFG = os.path.join(BR, "config.yaml")
REG = os.path.join(BR, "registration.yaml")
ASDIR = os.path.join(ROOT, "data", "tuwunel-appservices")
TOK = os.path.join(ROOT, "data", "relay", "tokens.env")
TUWUNEL_OUT = os.path.join(ROOT, "data", "tuwunel.toml")
TUWUNEL_TEMPLATE = os.path.join(ROOT, "tuwunel", "tuwunel.toml")
DESKTOP_IN = os.path.join(ROOT, "scripts", "gmessages-pair.desktop.in")
DESKTOP_OUT = os.path.join(ROOT, "data", "gmessages-pair.desktop")
HOST = re.compile(r"[A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9])?")
LOCALPART = re.compile(r"[A-Za-z0-9._=\-]{1,64}")


def load_env(path):
    found = {}
    if not os.path.exists(path):
        return found
    with open(path, encoding="utf-8") as handle:
        for raw in handle:
            line = raw.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, value = line.split("=", 1)
            found[key.strip()] = value.strip().strip('"').strip("'")
    return found


def need(env, key, default):
    value = env.get(key)
    return value if value else default


def private_write(path, text, mode=0o600):
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, mode)
    with os.fdopen(fd, "w", encoding="utf-8") as handle:
        handle.write(text)
    os.chmod(path, mode)


def bridge_image():
    with open(os.path.join(ROOT, "docker-compose.yml"), encoding="utf-8") as handle:
        for line in handle:
            if "dock.mau.dev/mautrix/gmessages:" in line and "image:" in line:
                return line.split("image:", 1)[1].strip()
    raise SystemExit("bridge image pin missing from docker-compose.yml")


def docker_base():
    return shlex.split(os.environ.get("DOCKER", "sudo docker"))


def docker_bridge(image, *args):
    subprocess.run(
        [*docker_base(), "run", "--rm", "-v", BR + ":/data",
         "--entrypoint", "/usr/bin/mautrix-gmessages", image, *args],
        check=True,
    )
    # The image writes the config as root. Hand the files back to the user running this script.
    subprocess.run(["sudo", "chown", "-R", f"{os.getuid()}:{os.getgid()}", BR], check=True)


def render_tuwunel(server_name, port):
    with open(TUWUNEL_TEMPLATE, encoding="utf-8") as handle:
        text = handle.read()
    text2, name_count = re.subn(
        r'(?m)^server_name = "[^"]*"$',
        f'server_name = "{server_name}"',
        text,
        count=1,
    )
    text3, port_count = re.subn(r"(?m)^port = \d+$", f"port = {port}", text2, count=1)
    if name_count != 1 or port_count != 1:
        raise SystemExit("tuwunel template is missing server_name or port")
    if "[global.federation]\nenable = false" not in text3.replace("\r\n", "\n"):
        raise SystemExit("refusing to write tuwunel.toml: federation must be off before the first start")
    if "startup_netburst_keep = -1" not in text3:
        raise SystemExit("refusing to write tuwunel.toml: startup_netburst_keep must stay -1")
    private_write(TUWUNEL_OUT, text3, 0o644)


def render_desktop():
    if not os.path.exists(DESKTOP_IN):
        return
    with open(DESKTOP_IN, encoding="utf-8") as handle:
        text = handle.read().replace("@ROOT@", ROOT)
    private_write(DESKTOP_OUT, text, 0o644)


def main():
    env = load_env(os.path.join(ROOT, ".env"))
    server_name = need(env, "SERVER_NAME", "gmbridge.local")
    localpart = need(env, "OWNER_LOCALPART", "owner")
    device = need(env, "BRIDGE_DEVICE_NAME", "GrokBot Bridge")
    tuwunel_port = int(need(env, "TUWUNEL_PORT", "18008"))
    bridge_port = int(need(env, "BRIDGE_PORT", "29336"))
    relay_port = int(need(env, "RELAY_PORT", "29337"))
    if not HOST.fullmatch(server_name) or not LOCALPART.fullmatch(localpart):
        raise SystemExit("SERVER_NAME or OWNER_LOCALPART is not a plain hostname or localpart")
    if not (1 <= tuwunel_port <= 65535 and 1 <= bridge_port <= 65535 and 1 <= relay_port <= 65535):
        raise SystemExit("ports must be between 1 and 65535")
    owner = f"@{localpart}:{server_name}"
    os.makedirs(BR, exist_ok=True)
    os.makedirs(ASDIR, exist_ok=True)
    os.makedirs(os.path.dirname(TOK), exist_ok=True)
    os.makedirs(os.path.join(ROOT, "data", "tuwunel"), exist_ok=True)
    media_dir = os.path.join(ROOT, "data", "media")
    os.makedirs(media_dir, exist_ok=True)
    os.chmod(media_dir, 0o700)
    render_tuwunel(server_name, tuwunel_port)
    render_desktop()
    image = bridge_image()
    if not os.path.exists(CFG):
        docker_bridge(image, "-c", "/data/config.yaml", "-e")
    with open(CFG, encoding="utf-8") as handle:
        config = yaml.safe_load(handle)
    network = config["network"]
    network["device_meta"]["os"] = device
    network["aggressive_reconnect"] = True
    network["hacky_stall_detect"] = False
    network["initial_chat_sync_count"] = 10
    network["initial_archive_sync_count"] = 0
    bridge = config["bridge"]
    bridge["permissions"] = {owner: "admin"}
    bridge["phone_numbers_in_profile"] = True
    bridge["bridge_status_notices"] = "none"
    config["database"] = {
        "type": "sqlite3-fk-wal",
        "uri": "file:/data/mautrix-gmessages.db?_txlock=immediate",
        "max_open_conns": 5,
        "max_idle_conns": 1,
        "max_conn_idle_time": None,
        "max_conn_lifetime": None,
    }
    homeserver = config["homeserver"]
    homeserver["address"] = f"http://127.0.0.1:{tuwunel_port}"
    homeserver["domain"] = server_name
    homeserver["software"] = "standard"
    homeserver["status_endpoint"] = f"http://127.0.0.1:{relay_port}/_relay/bridge-status"
    appservice = config["appservice"]
    appservice["address"] = f"http://127.0.0.1:{bridge_port}"
    appservice["public_address"] = None
    appservice["hostname"] = "127.0.0.1"
    appservice["port"] = bridge_port
    config["matrix"]["federate_rooms"] = False
    # Lets mautrix-manager present the owner's Matrix token to the bridge on 127.0.0.1.
    config["provisioning"]["allow_matrix_auth"] = True
    if config["provisioning"].get("shared_secret") in (None, "", "generate", "disable"):
        config["provisioning"]["shared_secret"] = secrets.token_urlsafe(48)
    config["backfill"]["enabled"] = False
    config["encryption"]["allow"] = False
    config["encryption"]["default"] = False
    config["encryption"]["require"] = False
    config["analytics"]["token"] = None
    config["logging"] = {"min_level": "info", "writers": [{"type": "stdout", "format": "json"}]}
    dp_path = os.path.join(ASDIR, "doublepuppet.yaml")
    if os.path.exists(dp_path):
        with open(dp_path, encoding="utf-8") as handle:
            double_puppet = yaml.safe_load(handle)
    else:
        double_puppet = {
            "id": "doublepuppet",
            "url": None,
            "as_token": secrets.token_urlsafe(48),
            "hs_token": secrets.token_urlsafe(48),
            "sender_localpart": "dp_" + secrets.token_hex(8),
            "rate_limited": False,
            "namespaces": {
                "users": [{"regex": "@.*:" + server_name.replace(".", r"\."), "exclusive": False}],
            },
        }
        private_write(dp_path, yaml.safe_dump(double_puppet, sort_keys=False))
    config["double_puppet"] = {
        "servers": {},
        "allow_discovery": False,
        "secrets": {server_name: "as_token:" + double_puppet["as_token"]},
    }
    private_write(CFG, yaml.safe_dump(config, sort_keys=False, allow_unicode=True))
    if not os.path.exists(REG):
        docker_bridge(image, "-g", "-c", "/data/config.yaml", "-r", "/data/registration.yaml")
    with open(REG, encoding="utf-8") as handle:
        registration = yaml.safe_load(handle)
    for_homeserver = dict(registration)
    # tuwunel delivers appservice transactions to the relay, which proxies them to the bridge.
    for_homeserver["url"] = f"http://127.0.0.1:{relay_port}"
    private_write(os.path.join(ASDIR, "gmessages.yaml"), yaml.safe_dump(for_homeserver, sort_keys=False))
    private_write(
        TOK,
        "HS_TOKEN={}\nAS_TOKEN={}\nDP_AS_TOKEN={}\n".format(
            registration["hs_token"], registration["as_token"], double_puppet["as_token"],
        ),
    )
    for path in (CFG, REG):
        os.chmod(path, 0o600)
    print("configured: bridge config, registration, tuwunel.toml, relay tokens")
    print("owner:", owner)
    return 0


if __name__ == "__main__":
    sys.exit(main())
