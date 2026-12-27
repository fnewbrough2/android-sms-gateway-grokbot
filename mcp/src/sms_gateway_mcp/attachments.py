"""Load MMS attachments and keep the combined raw size within a carrier limit.

The OpenAPI `mmsMessage` body sends each file as base64. Carriers commonly
accept a PDU of a few hundred KB up to about 1 MB, so the raw bytes of every
attachment together must stay at or under 900 KB.

Tool arguments come from a model that reads untrusted text messages, so a path is
only accepted inside SMS_GATEWAY_ATTACHMENT_DIR and only for known media types.
Images are always re-encoded without EXIF, GPS, XMP, or comments.
"""

import base64
import io
import os
import re
from collections.abc import Mapping
from dataclasses import dataclass
from pathlib import Path

from sms_gateway_mcp.errors import GatewayError

ATTACHMENT_DIR_VARIABLE = "SMS_GATEWAY_ATTACHMENT_DIR"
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
    ".aac": "audio/aac",
    ".amr": "audio/amr",
    ".m4a": "audio/mp4",
    ".mp3": "audio/mpeg",
    ".ogg": "audio/ogg",
    ".wav": "audio/wav",
    ".3gp": "video/3gpp",
    ".mov": "video/quicktime",
    ".mp4": "video/mp4",
    ".webm": "video/webm",
    ".pdf": "application/pdf",
}
# MPO is the JPEG variant that phone cameras write. Only its first picture is sent.
_BY_FORMAT = {
    "JPEG": ("JPEG", "image/jpeg"),
    "MPO": ("JPEG", "image/jpeg"),
    "PNG": ("PNG", "image/png"),
    "GIF": ("GIF", "image/gif"),
    "WEBP": ("WEBP", "image/webp"),
    "BMP": ("BMP", "image/bmp"),
}
_SAVE_OPTIONS = {
    "JPEG": {"quality": 90, "optimize": True},
    "PNG": {"optimize": True},
    "WEBP": {"quality": 90},
}
_SAFE_IMAGE_INFO = {"background", "disposal", "duration", "loop", "transparency"}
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
    env: Mapping[str, str] | None = None,
) -> list[PreparedAttachment]:
    """Read paths and return attachments that fit in max_bytes together."""
    if isinstance(paths, str) or not isinstance(paths, list) or not paths:
        raise GatewayError("Provide at least one attachment path.")
    if len(paths) > MAX_ATTACHMENTS:
        raise GatewayError(f"Send at most {MAX_ATTACHMENTS} attachments.")
    directory = _attachment_dir(os.environ if env is None else env)
    parts = [_without_metadata(_read(path, directory)) for path in paths]
    total = sum(len(part.data) for part in parts)
    if total <= max_bytes:
        return parts

    raster = [index for index, part in enumerate(parts) if part.content_type in _RASTER]
    fixed = sum(len(part.data) for index, part in enumerate(parts) if index not in raster)
    if not raster or fixed > max_bytes:
        raise GatewayError(_over_limit(total, max_bytes, can_resize=False))
    encoded = _shrink([parts[index] for index in raster], max_bytes - fixed)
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
        from PIL import Image, ImageOps, ImageSequence
    except ImportError:
        return None
    return Image, ImageOps, ImageSequence


def _attachment_dir(env: Mapping[str, str]) -> Path:
    raw = str(env.get(ATTACHMENT_DIR_VARIABLE, "")).strip()
    if not raw:
        raise GatewayError(f"Set {ATTACHMENT_DIR_VARIABLE} to the folder that attachments may be read from.")
    try:
        directory = Path(raw).expanduser().resolve(strict=True)
    except (OSError, RuntimeError, ValueError):
        raise GatewayError(f"{ATTACHMENT_DIR_VARIABLE} is not an existing folder.") from None
    if not directory.is_dir():
        raise GatewayError(f"{ATTACHMENT_DIR_VARIABLE} is not an existing folder.")
    return directory


def _read(path_value: str, directory: Path) -> PreparedAttachment:
    if not isinstance(path_value, str) or not path_value.strip():
        raise GatewayError("An attachment path is missing.")
    # One message for missing and for outside, so the error can't be used to look for files.
    refused = GatewayError(
        f"Attachment {_safe_name(Path(path_value).name)} was not found in {ATTACHMENT_DIR_VARIABLE}."
    )
    try:
        path = (directory / path_value).resolve(strict=True)
        inside = path.is_relative_to(directory) and path.is_file()
    except (OSError, RuntimeError, ValueError):
        raise refused from None
    if not inside:
        raise refused
    name = _safe_name(path.name)
    content_type = _BY_SUFFIX.get(path.suffix.lower())
    if content_type is None:
        raise GatewayError(f"Attachment {name} is not a supported image, audio, video, or PDF file.")
    try:
        with path.open("rb") as file:
            data = file.read(MAX_SOURCE_BYTES + 1)
    except OSError:
        raise GatewayError(f"Attachment {name} could not be read.") from None
    if not data:
        raise GatewayError(f"Attachment {name} is empty.")
    if len(data) > MAX_SOURCE_BYTES:
        raise GatewayError(f"Attachment {name} is larger than 15 MB.")
    return PreparedAttachment(
        name=name,
        content_type=content_type,
        data=data,
        resized=False,
        original_bytes=len(data),
    )


def _without_metadata(part: PreparedAttachment) -> PreparedAttachment:
    """Turn an image upright and write it again with nothing but its pixels and color profile."""
    if part.content_type not in _RASTER:
        return part
    pillow = _load_pillow()
    if pillow is None:
        raise GatewayError(
            f"Attachment {part.name} may contain a location. Install Pillow so that it can be removed."
        )
    image_module, image_ops, image_sequence = pillow
    try:
        with image_module.open(io.BytesIO(part.data)) as image:
            known = _BY_FORMAT.get(image.format or "")
            if known is None:
                raise GatewayError(f"Attachment {part.name} is not a supported image.")
            image_format, content_type = known
            options = dict(_SAVE_OPTIONS.get(image_format, {}))
            if image_format != "JPEG" and getattr(image, "n_frames", 1) > 1:
                frames = [_clean(frame.copy()) for frame in image_sequence.Iterator(image)]
                options.update(save_all=True, append_images=frames[1:])
            else:
                frames = [_clean(image_ops.exif_transpose(image))]
        profile = frames[0].info.pop("icc_profile", None)
        if profile:
            options["icc_profile"] = profile
        buffer = io.BytesIO()
        frames[0].save(buffer, format=image_format, **options)
    except (OSError, ValueError, SyntaxError, EOFError, image_module.DecompressionBombError):
        raise GatewayError(f"Attachment {part.name} could not be read as an image.") from None
    return PreparedAttachment(
        name=part.name,
        content_type=content_type,
        data=buffer.getvalue(),
        resized=False,
        original_bytes=part.original_bytes,
    )


def _clean(image):
    info = {key: value for key, value in image.info.items() if key in _SAFE_IMAGE_INFO}
    if image.mode in {"RGB", "RGBA", "L"} and image.info.get("icc_profile"):
        info["icc_profile"] = image.info["icc_profile"]
    image.info = info
    return image


def _shrink(parts: list[PreparedAttachment], budget: int) -> list[bytes]:
    image_module, _image_ops, _image_sequence = _load_pillow()
    opened = []
    for part in parts:
        try:
            with image_module.open(io.BytesIO(part.data)) as image:
                opened.append((image.convert("RGB"), image.info.get("icc_profile")))
        except (OSError, ValueError):
            raise GatewayError(f"Attachment {part.name} could not be resized.") from None
    for scale in _SCALES:
        scaled = [(_scale(image, scale, image_module), profile) for image, profile in opened]
        for quality in _QUALITIES:
            encoded = [_jpeg(image, quality, profile) for image, profile in scaled]
            if sum(len(blob) for blob in encoded) <= budget:
                return encoded
    raise GatewayError("The images could not be resized under the attachment limit.")


def _scale(image, scale: float, image_module):
    if scale == 1.0:
        return image
    width, height = image.size
    return image.resize(
        (max(1, int(width * scale)), max(1, int(height * scale))),
        image_module.Resampling.LANCZOS,
    )


def _jpeg(image, quality: int, profile: bytes | None) -> bytes:
    buffer = io.BytesIO()
    image.info = {}
    image.save(buffer, format="JPEG", quality=quality, optimize=True, icc_profile=profile)
    return buffer.getvalue()


def _safe_name(name: str) -> str:
    cleaned = _NAME.sub("_", name).strip("._")
    return cleaned or "attachment"


def _jpeg_name(name: str) -> str:
    stem = Path(name).stem or "attachment"
    stem = _NAME.sub("_", stem).strip("._") or "attachment"
    return f"{stem}.jpg"


def _over_limit(total: int, max_bytes: int, *, can_resize: bool) -> str:
    if max_bytes == MAX_RAW_ATTACHMENT_BYTES:
        limit = "900 KB"
    else:
        limit = f"{max_bytes} bytes"
    message = f"Attachments are {total} bytes, over the {limit} limit."
    if not can_resize:
        return message + " Only images can be resized."
    return message + " The images could not be resized under the limit."
