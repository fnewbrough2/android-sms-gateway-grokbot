"""Recognize one-time codes. The rules are the same as OtpDetector.kt in the app."""

import re

PLACEHOLDER = "[one-time code hidden]"

_PURPOSE = (
    r"(?:verification|verify|security|authentication|authorization|confirmation|"
    r"log[- ]?in|sign[- ]?in|one[- ]?time|single[- ]use|2fa|two[- ]factor|access|activation|"
    r"temporary|account recovery|reset)"
)
_NOUN = r"(?:codes?|passcodes?|pass ?codes?|pins?|passwords?|otps?)"
_NEVER = r"(?:do not|don't|don’t|never)\s+(?:share|give|disclose|forward)"

# 4-10 digits, 123-456, 123 456, G-123456, or a short mix like 7KX2P9.
_CODE = re.compile(
    r"(?<![\w$€£.,/-])(?:[A-Z]{1,3}-\d{4,8}|\d{3}[- ]\d{3}|\d{4,10}|"
    r"(?=[A-Z0-9]*\d)(?=[A-Z0-9]*[A-Z])[A-Z0-9]{5,8})(?![\w/]|[.,-]\d)"
)
_STRONG = tuple(
    re.compile(pattern, re.IGNORECASE)
    for pattern in (
        rf"\b{_PURPOSE}\b(?:\W+\w+){{0,2}}\W+{_NOUN}\b",
        rf"\b{_NOUN}\b(?:\W+\w+){{0,4}}\W+(?:to|for)\W+(?:\w+\W+){{0,3}}{_PURPOSE}\b",
        r"\b(?:otp|2fa|passcode)\b",
        rf"\b(?:code|pin)\b.{{0,80}}\b{_NEVER}",
        rf"\b{_NEVER}\b.{{0,60}}\b(?:code|pin)\b",
    )
)
_WEAK = re.compile(rf"\b{_NOUN}\b", re.IGNORECASE)
# WebOTP: the last line is "@example.com #123456".
_WEB_OTP = re.compile(r"^@\S+\s+#\S+\s*$", re.MULTILINE)
_PHONE = re.compile(r"\+?[\d\s().-]+")
_SHORT_CODE_MAX_DIGITS = 6


def is_otp(sender: str | None, text: str | None) -> bool:
    if not text or not text.strip():
        return False
    if _WEB_OTP.search(text):
        return True
    if not _CODE.search(text):
        return False
    if any(pattern.search(text) for pattern in _STRONG):
        return True
    return _is_short_code(sender) and _WEAK.search(text) is not None


def _is_short_code(sender: str | None) -> bool:
    if not sender or not _PHONE.fullmatch(sender):
        return False
    return 1 <= sum(char.isdigit() for char in sender) <= _SHORT_CODE_MAX_DIGITS
