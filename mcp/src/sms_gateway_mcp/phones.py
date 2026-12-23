"""Turn loose US numbers into E.164. Other countries must already start with +."""

from sms_gateway_mcp.errors import GatewayError

_SEPARATORS = set(" -().")
_MAX_RECIPIENTS = 100


def normalize_phone(value: str) -> str:
    """Normalize one number.

    A 10-digit number becomes +1 followed by those digits. An 11-digit number
    that already starts with 1 gets a leading +. A value that starts with +
    keeps its country code.
    """
    if not isinstance(value, str):
        raise GatewayError("A phone number must be text.")
    raw = value.strip()
    if not raw:
        raise GatewayError("A phone number is empty.")
    international = raw.startswith("+")
    digits = _digits(raw[1:] if international else raw)
    if international:
        if not 8 <= len(digits) <= 15:
            raise GatewayError("A phone number that starts with + must have 8 to 15 digits.")
        return f"+{digits}"
    if len(digits) == 10:
        return f"+1{digits}"
    if len(digits) == 11 and digits.startswith("1"):
        return f"+{digits}"
    raise GatewayError("Use a 10-digit US number or a number that starts with +.")


def normalize_numbers(values: list[str]) -> list[str]:
    """Normalize each number and drop duplicates, keeping the first one."""
    if isinstance(values, str) or not isinstance(values, list) or not values:
        raise GatewayError("Provide at least one phone number.")
    if len(values) > _MAX_RECIPIENTS:
        raise GatewayError(f"Send to at most {_MAX_RECIPIENTS} phone numbers.")
    numbers: list[str] = []
    for value in values:
        number = normalize_phone(value)
        if number not in numbers:
            numbers.append(number)
    return numbers


def _digits(value: str) -> str:
    digits: list[str] = []
    for char in value:
        if char.isdigit():
            digits.append(char)
        elif char in _SEPARATORS:
            continue
        else:
            raise GatewayError("A phone number can contain digits, spaces, and - ( ) . only.")
    return "".join(digits)
