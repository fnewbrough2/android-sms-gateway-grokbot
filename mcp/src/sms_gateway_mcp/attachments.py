"""Load MMS attachments and keep the combined raw size within a carrier limit.

The OpenAPI `mmsMessage` body sends each file as base64. Carriers commonly
accept a PDU of a few hundred KB up to about 1 MB, so the raw bytes of every
attachment together must stay at or under 900 KB. Raster images are recompressed
to JPEG when Pillow is installed. Other files are sent unchanged or refused.
"""

import base64
import io
import mimetypes
import re
from dataclasses import dataclass
from pathlib import Path

from sms_gateway_mcp.errors import GatewayError

MAX_RAW_ATTACHMENT_BYTES = 900 * 1024
MAX_SOURCE_BYTES = 15 * 1024 * 1024
MAX_ATTACHMENTS = 20

_RASTER = {"image/jpeg", "image/png", "image/gif", "image/webp", "image/bmp"}
_BY_SUFFIX = {
    ".jpg": "image/jpeg",
    ".jpeg": "image/jpeg",
    ".png": "image/png",
    ".gif": "image/gif",
    ".webp": "image/webp",
    ".bmp": "image/bmp",
    ".amr": "audio/amr",
    ".mp3": "audio/mpeg",
    ".mp4": "video/mp4",
    ".txt": "text/plain",
    ".pdf": "application/pdf",
}
_SCALES = (1.0, 0.9, 0.75, 0.6, 0.45, 0.3, 0.2, 0.12)
_QUALITIES = (85, 75, 60, 45, 35, 25, 15)
_NAME = re.compile(r"[^A-Za-z0-9._-]+")


@dataclass(frozen=True)
class PreparedAttachment:
    name: str
    content_type: str
    data: bytes
    resized: bool
    original_bytes: int

    def as_api(self) -> dict[str, str]:
        return {
            "contentType": self.content_type,
            "data": base64.b64encode(self.data).decode("ascii"),
            "name": self.name,
        }

    def as_result(self) -> dict[str, object]:
        return {
            "name": self.name,
            "content_type": self.content_type,
            "bytes": len(self.data),
            "original_bytes": self.original_bytes,
            "resized": self.resized,
        }


def prepare_attachments(
    paths: list[str],
    max_bytes: int = MAX_RAW_ATTACHMENT_BYTES,
) -> list[PreparedAttachment]:
    """Read paths and return attachments that fit in max_bytes together."""
    if isinstance(paths, str) or not isinstance(paths, list) or not paths:
        raise GatewayError("Provide at least one attachment path.")
    if len(paths) > MAX_ATTACHMENTS:
        raise GatewayError(f"Send at most {MAX_ATTACHMENTS} attachments.")
    parts = [_read(path) for path in paths]
    total = sum(len(part.data) for part in parts)
    if total <= max_bytes:
        return parts

    raster = [index for index, part in enumerate(parts) if part.content_type in _RASTER]
    fixed = sum(len(part.data) for index, part in enumerate(parts) if index not in raster)
    if not raster or fixed > max_bytes:
        raise GatewayError(_over_limit(total, max_bytes, can_resize=False))
    image_module = _load_pillow()
    if image_module is None:
        raise GatewayError(_over_limit(total, max_bytes, can_resize=False, missing_pillow=True))
    budget = max_bytes - fixed
    encoded = _shrink([parts[index] for index in raster], budget, image_module)
    shrunk: list[PreparedAttachment] = []
    cursor = 0
    for index, part in enumerate(parts):
        if index not in raster:
            shrunk.append(part)
            continue
        blob = encoded[cursor]
        cursor += 1
        shrunk.append(
            PreparedAttachment(
                name=_jpeg_name(part.name),
                content_type="image/jpeg",
                data=blob,
                resized=blob != part.data,
                original_bytes=part.original_bytes,
            )
        )
    finished = sum(len(part.data) for part in shrunk)
    if finished > max_bytes:
        raise GatewayError(_over_limit(finished, max_bytes, can_resize=True))
    return shrunk


def _load_pillow():
    try:
        from PIL import Image
    except ImportError:
        return None
    return Image


def _read(path_value: str) -> PreparedAttachment:
    if not isinstance(path_value, str) or not path_value.strip():
        raise GatewayError("An attachment path is missing.")
    path = Path(path_value)
    name = _safe_name(path.name)
    if not path.is_file():
        raise GatewayError(f"Attachment {name} was not found.")
    try:
        size = path.stat().st_size
    except OSError:
        raise GatewayError(f"Attachment {name} could not be read.") from None
    if size == 0:
        raise GatewayError(f"Attachment {name} is empty.")
    if size > MAX_SOURCE_BYTES:
        raise GatewayError(f"Attachment {name} is larger than 15 MB.")
    try:
        data = path.read_bytes()
    except OSError:
        raise GatewayError(f"Attachment {name} could not be read.") from None
    return PreparedAttachment(
        name=name,
        content_type=_content_type(path),
        data=data,
        resized=False,
        original_bytes=len(data),
    )


def _shrink(parts: list[PreparedAttachment], budget: int, image_module) -> list[bytes]:
    opened = []
    for part in parts:
        try:
            image = image_module.open(io.BytesIO(part.data))
            image.load()
            opened.append(image.convert("RGB"))
        except (OSError, ValueError):
            raise GatewayError(f"Attachment {part.name} could not be resized.") from None
    for scale in _SCALES:
        for quality in _QUALITIES:
            encoded = [_jpeg(image, scale, quality, image_module) for image in opened]
            if sum(len(blob) for blob in encoded) <= budget:
                return encoded
    raise GatewayError("The images could not be resized under the attachment limit.")


def _jpeg(image, scale: float, quality: int, image_module) -> bytes:
    width, height = image.size
    if scale != 1.0:
        image = image.resize(
            (max(1, int(width * scale)), max(1, int(height * scale))),
            image_module.Resampling.LANCZOS,
        )
    buffer = io.BytesIO()
    image.save(buffer, format="JPEG", quality=quality, optimize=True)
    return buffer.getvalue()


def _content_type(path: Path) -> str:
    known = _BY_SUFFIX.get(path.suffix.lower())
    if known:
        return known
    guessed, _encoding = mimetypes.guess_type(path.name)
    return guessed or "application/octet-stream"


def _safe_name(name: str) -> str:
    cleaned = _NAME.sub("_", name).strip("._")
    return cleaned or "attachment"


def _jpeg_name(name: str) -> str:
    stem = Path(name).stem or "attachment"
    stem = _NAME.sub("_", stem).strip("._") or "attachment"
    return f"{stem}.jpg"


def _over_limit(total: int, max_bytes: int, *, can_resize: bool, missing_pillow: bool = False) -> str:
    if max_bytes == MAX_RAW_ATTACHMENT_BYTES:
        limit = "900 KB"
    else:
        limit = f"{max_bytes} bytes"
    message = f"Attachments are {total} bytes, over the {limit} limit."
    if missing_pillow:
        return message + " Install Pillow to resize images, or send smaller files."
    if not can_resize:
        return message + " Only images can be resized."
    return message + " The images could not be resized under the limit."
