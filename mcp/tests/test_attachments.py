import io
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from sms_gateway_mcp.attachments import (
    MAX_RAW_ATTACHMENT_BYTES,
    _scale,
    prepare_attachments,
)
from sms_gateway_mcp.errors import GatewayError


def prepare(paths, directory, **options):
    return prepare_attachments(
        [str(path) for path in paths], env={"SMS_GATEWAY_ATTACHMENT_DIR": str(directory)}, **options
    )


class AttachmentLimitTest(unittest.TestCase):
    def test_limit_is_900_kb(self):
        self.assertEqual(MAX_RAW_ATTACHMENT_BYTES, 900 * 1024)

    def test_small_file_is_unchanged(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "note.pdf"
            path.write_bytes(b"hello")
            prepared = prepare([path], directory)
        self.assertEqual(len(prepared), 1)
        self.assertEqual(prepared[0].name, "note.pdf")
        self.assertEqual(prepared[0].content_type, "application/pdf")
        self.assertEqual(prepared[0].data, b"hello")
        self.assertFalse(prepared[0].resized)
        api = prepared[0].as_api()
        self.assertEqual(list(api), ["contentType", "data", "name"])
        self.assertNotIn("data", prepared[0].as_result())

    def test_non_images_over_the_limit_are_refused(self):
        with tempfile.TemporaryDirectory() as directory:
            first = Path(directory) / "a.pdf"
            second = Path(directory) / "b.pdf"
            first.write_bytes(b"a" * 600)
            second.write_bytes(b"b" * 600)
            with self.assertRaisesRegex(Exception, "1000 bytes") as caught:
                prepare([first, second], directory, max_bytes=1000)
        self.assertIn("Only images", str(caught.exception))
        self.assertNotIn("Pillow", str(caught.exception))

    def test_real_limit_message_names_900_kb(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "clip.pdf"
            path.write_bytes(b"a" * (MAX_RAW_ATTACHMENT_BYTES + 1))
            with self.assertRaisesRegex(Exception, "900 KB"):
                prepare([path], directory)

    def test_images_are_refused_without_pillow(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "photo.png"
            path.write_bytes(b"not-a-real-image" * 20)
            with (
                mock.patch("sms_gateway_mcp.attachments._load_pillow", return_value=None),
                self.assertRaisesRegex(Exception, "Install Pillow") as caught,
            ):
                prepare([path], directory)
        self.assertNotIn("not-a-real-image", str(caught.exception))

    def test_oversized_image_is_resized_under_the_budget(self):
        from PIL import Image

        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "photo.png"
            image = Image.new("RGB", (160, 160))
            pixels = image.load()
            for x in range(160):
                for y in range(160):
                    pixels[x, y] = ((x * 13) % 256, (y * 7) % 256, (x * y) % 256)
            image.save(path, format="PNG")
            original = path.stat().st_size
            budget = max(1500, original // 3)
            prepared = prepare([path], directory, max_bytes=budget)
        self.assertEqual(prepared[0].content_type, "image/jpeg")
        self.assertEqual(prepared[0].name, "photo.jpg")
        self.assertTrue(prepared[0].resized)
        self.assertLessEqual(len(prepared[0].data), budget)
        self.assertGreater(prepared[0].original_bytes, budget)

    def test_missing_and_empty_files(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaisesRegex(Exception, "note.pdf was not found"):
                prepare(["note.pdf"], directory)
            path = Path(directory) / "empty.pdf"
            path.write_bytes(b"")
            with self.assertRaisesRegex(Exception, "empty"):
                prepare([path], directory)


class ContainmentTest(unittest.TestCase):
    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.root = Path(root.name)
        self.jail = self.root / "outbox"
        self.jail.mkdir()
        (self.jail / "note.pdf").write_bytes(b"hello")
        (self.root / "private.pdf").write_bytes(b"private")

    def test_relative_and_absolute_paths_inside_work(self):
        for path in ("note.pdf", "./note.pdf", self.jail / "note.pdf"):
            self.assertEqual(prepare([path], self.jail)[0].data, b"hello")

    def test_everything_outside_looks_missing(self):
        (self.jail / "link.pdf").symlink_to(self.root / "private.pdf")
        (self.jail / "folder").symlink_to(self.root)
        sibling = self.root / "outbox-2"
        sibling.mkdir()
        (sibling / "private.pdf").write_bytes(b"private")
        outside = [
            "../private.pdf",
            self.root / "private.pdf",
            self.jail / ".." / "private.pdf",
            "folder/private.pdf",
            sibling / "private.pdf",
        ]
        for path in outside:
            with self.subTest(path), self.assertRaises(GatewayError) as caught:
                prepare([path], self.jail)
            self.assertEqual(
                str(caught.exception),
                "Attachment private.pdf was not found in SMS_GATEWAY_ATTACHMENT_DIR.",
            )
        for path in ("link.pdf", "absent.pdf", ".", "a\0b.pdf", "~/.ssh/id_rsa"):
            with self.subTest(path), self.assertRaisesRegex(GatewayError, "was not found in"):
                prepare([path], self.jail)

    def test_the_folder_must_be_configured(self):
        for env in ({}, {"SMS_GATEWAY_ATTACHMENT_DIR": " "}):
            with self.assertRaisesRegex(GatewayError, "Set SMS_GATEWAY_ATTACHMENT_DIR"):
                prepare_attachments(["note.pdf"], env=env)
        with self.assertRaisesRegex(GatewayError, "not an existing folder"):
            prepare(["note.pdf"], self.root / "absent")

    def test_other_file_types_are_refused(self):
        for name in (".env", "id_rsa", "notes.txt", "page.html", "drawing.svg", "photo.heic", "data.bin"):
            (self.jail / name).write_bytes(b"secret")
            with self.subTest(name), self.assertRaisesRegex(GatewayError, "not a supported"):
                prepare([name], self.jail)


class ImageMetadataTest(unittest.TestCase):
    CAMERA = "synthetic-camera"

    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)

    def _photo(self, name, **options):
        """Red on the left and blue on the right, stored sideways, with a camera name and a location."""
        from PIL import Image

        image = Image.new("RGB", (120, 60), "red")
        image.paste("blue", (60, 0, 120, 60))
        exif = Image.Exif()
        exif[0x0112] = 6
        exif[0x010F] = self.CAMERA
        exif.get_ifd(0x8825)[1] = "N"
        image.save(self.directory / name, exif=exif, **options)

    def _open(self, part):
        from PIL import Image

        image = Image.open(io.BytesIO(part.data))
        image.load()
        return image

    def test_small_photos_are_upright_and_carry_no_metadata(self):
        self._photo("photo.jpg", comment=self.CAMERA.encode())
        self._photo("photo.png")
        self._photo("photo.webp")
        for name in ("photo.jpg", "photo.png", "photo.webp"):
            with self.subTest(name):
                self.assertIn(self.CAMERA.encode(), (self.directory / name).read_bytes())
                part = prepare([name], self.directory)[0]
                self.assertEqual(part.name, name)
                self.assertFalse(part.resized)
                self.assertNotIn(self.CAMERA.encode(), part.data)
                image = self._open(part)
                self.assertEqual(image.size, (60, 120))
                self.assertEqual(dict(image.getexif()), {})
                red, _, blue = image.convert("RGB").getpixel((30, 10))
                self.assertGreater(red, blue, "the left side of the stored picture is the top")

    def test_a_resized_photo_is_upright_too(self):
        self._photo("photo.jpg")
        size = len(prepare(["photo.jpg"], self.directory)[0].data)
        part = prepare(["photo.jpg"], self.directory, max_bytes=size - 1)[0]
        self.assertTrue(part.resized)
        image = self._open(part)
        self.assertGreater(image.height, image.width)
        self.assertNotIn(self.CAMERA.encode(), part.data)

    def test_the_color_profile_is_kept(self):
        from PIL import Image, ImageCms

        profile = ImageCms.ImageCmsProfile(ImageCms.createProfile("sRGB")).tobytes()
        Image.new("RGB", (20, 20)).save(self.directory / "photo.jpg", icc_profile=profile)
        part = prepare(["photo.jpg"], self.directory)[0]
        self.assertEqual(self._open(part).info["icc_profile"], profile)

    def test_an_animation_keeps_its_frames(self):
        from PIL import Image

        frames = [Image.new("RGB", (20, 20), color) for color in ("red", "green", "blue")]
        frames[0].save(
            self.directory / "wave.gif",
            save_all=True,
            append_images=frames[1:],
            duration=80,
            loop=0,
            comment=self.CAMERA.encode(),
        )
        part = prepare(["wave.gif"], self.directory)[0]
        image = self._open(part)
        self.assertEqual((image.n_frames, image.info["duration"], image.info["loop"]), (3, 80, 0))
        self.assertNotIn(self.CAMERA.encode(), part.data)

    def test_the_content_decides_the_type(self):
        self._photo("photo.png")
        (self.directory / "photo.png").rename(self.directory / "photo.jpg")
        self.assertEqual(prepare(["photo.jpg"], self.directory)[0].content_type, "image/png")

    def test_a_file_that_is_no_image_is_refused(self):
        (self.directory / "photo.jpg").write_bytes(b"API_KEY=synthetic")
        with self.assertRaisesRegex(GatewayError, "could not be read as an image"):
            prepare(["photo.jpg"], self.directory)

    def test_each_scale_is_resized_once(self):
        import os

        from PIL import Image

        Image.frombytes("RGB", (64, 64), os.urandom(64 * 64 * 3)).save(self.directory / "noise.png")
        with (
            mock.patch("sms_gateway_mcp.attachments._scale", wraps=_scale) as scale,
            self.assertRaisesRegex(GatewayError, "could not be resized"),
        ):
            prepare(["noise.png"], self.directory, max_bytes=10)
        self.assertEqual(scale.call_count, 8)


if __name__ == "__main__":
    unittest.main()
