"""Connection settings from the environment. Values are never logged."""

import os
from collections.abc import Mapping
from dataclasses import dataclass
from urllib.parse import urlsplit, urlunsplit

from sms_gateway_mcp.errors import GatewayError

DEFAULT_BASE_URL = "https://api.sms-gate.app/3rdparty/v1"


@dataclass(frozen=True)
class GatewaySettings:
    base_url: str
    username: str
    password: str
    gbconfig_path: str | None

    def __repr__(self) -> str:
        path = self.gbconfig_path
        return f"GatewaySettings(base_url={self.base_url!r}, gbconfig_path={path!r})"

    @property
    def is_cloud(self) -> bool:
        """The Local Server has its paths at the origin, a Cloud Server under /3rdparty/v1."""
        return "/3rdparty" in urlsplit(self.base_url).path

    def secret_values(self) -> list[str]:
        import base64

        token = base64.b64encode(f"{self.username}:{self.password}".encode()).decode("ascii")
        return [self.password, self.username, f"{self.username}:{self.password}", token, f"Basic {token}"]


def load_settings(env: Mapping[str, str] | None = None) -> GatewaySettings:
    """Read SMS_GATEWAY_URL and the login. A login inside the URL is ignored."""
    source = os.environ if env is None else env
    username, password = _login(source)
    path = source.get("SMS_GATEWAY_GBCONFIG_PATH", "").strip() or None
    return GatewaySettings(
        base_url=_base_url(source.get("SMS_GATEWAY_URL", DEFAULT_BASE_URL)),
        username=username,
        password=password,
        gbconfig_path=path,
    )


def _login(env: Mapping[str, str]) -> tuple[str, str]:
    combined = env.get("SMS_GATEWAY_AUTH", "").strip()
    if combined:
        if ":" not in combined:
            raise GatewayError("SMS_GATEWAY_AUTH must be user:pass.")
        username, password = combined.split(":", 1)
        username, password = username.strip(), password.strip()
        if not username or not password:
            raise GatewayError("SMS_GATEWAY_AUTH must be user:pass.")
        return username, password
    username = env.get("SMS_GATEWAY_USER", "").strip()
    password = env.get("SMS_GATEWAY_PASS", "").strip()
    if username or password:
        if not username or not password:
            raise GatewayError("Set both SMS_GATEWAY_USER and SMS_GATEWAY_PASS.")
        return username, password
    raise GatewayError("Set SMS_GATEWAY_AUTH or both SMS_GATEWAY_USER and SMS_GATEWAY_PASS.")


def _base_url(value: str) -> str:
    raw = value.strip() or DEFAULT_BASE_URL
    if any(ord(char) < 32 for char in raw):
        raise GatewayError("SMS_GATEWAY_URL must be an http or https URL.")
    parts = urlsplit(raw)
    if parts.scheme not in {"http", "https"} or not parts.hostname:
        raise GatewayError("SMS_GATEWAY_URL must be an http or https URL.")
    host = parts.hostname
    if ":" in host:
        host = f"[{host}]"
    netloc = f"{host}:{parts.port}" if parts.port else host
    path = parts.path.rstrip("/")
    return urlunsplit((parts.scheme, netloc, path, "", ""))
