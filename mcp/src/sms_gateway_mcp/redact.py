"""Remove credentials from text before it is returned or logged."""

import re

_AUTH_HEADER = re.compile(r"(?i)(authorization:\s*(?:basic|bearer)\s+)\S+")
_URL_USERINFO = re.compile(r"//[^/\s:@]+:[^/\s@]+@")


def redact(text: str, secrets: list[str]) -> str:
    """Replace known secrets and credential-shaped fragments."""
    cleaned = text
    ordered = sorted({secret for secret in secrets if secret and len(secret) >= 4}, key=len, reverse=True)
    for secret in ordered:
        cleaned = cleaned.replace(secret, "[redacted]")
    cleaned = _AUTH_HEADER.sub(r"\1[redacted]", cleaned)
    cleaned = _URL_USERINFO.sub("//[redacted]@", cleaned)
    return cleaned
