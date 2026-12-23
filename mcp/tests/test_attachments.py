import tempfile
import unittest
from pathlib import Path
from unittest import mock

from sms_gateway_mcp.attachments import MAX_RAW_ATTACHMENT_BYTES, prepare_attachments


class AttachmentLimitTest(unittest.TestCase):
    def test_limit_is_900_kb(self):
        self.assertEqual(MAX_RAW_ATTACHMENT_BYTES, 900 * 1024)

    def test_small_file_is_unchanged(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "note.txt"
            path.write_bytes(b"hello")
            prepared = prepare_attachments([str(path)])
        self.assertEqual(len(prepared), 1)
        self.assertEqual(prepared[0].name, "note.txt")
        self.assertEqual(prepared[0].content_type, "text/plain")
        self.assertEqual(prepared[0].data, b"hello")
        self.assertFalse(prepared[0].resized)
        api = prepared[0].as_api()
        self.assertEqual(list(api), ["contentType", "data", "name"])
        self.assertNotIn("data", prepared[0].as_result())

    def test_non_images_over_the_limit_are_refused(self):
        with tempfile.TemporaryDirectory() as directory:
            first = Path(directory) / "a.txt"
            second = Path(directory) / "b.txt"
            first.write_bytes(b"a" * 600)
            second.write_bytes(b"b" * 600)
            with self.assertRaisesRegex(Exception, "1000 bytes") as caught:
                prepare_attachments([str(first), str(second)], max_bytes=1000)
        self.assertIn("Only images", str(caught.exception))
        self.assertNotIn("Pillow", str(caught.exception))

    def test_real_limit_message_names_900_kb(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "clip.txt"
            path.write_bytes(b"a" * (MAX_RAW_ATTACHMENT_BYTES + 1))
            with self.assertRaisesRegex(Exception, "900 KB"):
                prepare_attachments([str(path)])

    def test_missing_pillow_tells_the_caller_to_install_it(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "photo.png"
            path.write_bytes(b"not-a-real-image" * 20)
            with (
                mock.patch("sms_gateway_mcp.attachments._load_pillow", return_value=None),
                self.assertRaisesRegex(Exception, "Install Pillow") as caught,
            ):
                prepare_attachments([str(path)], max_bytes=10)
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
            prepared = prepare_attachments([str(path)], max_bytes=budget)
        self.assertEqual(prepared[0].content_type, "image/jpeg")
        self.assertEqual(prepared[0].name, "photo.jpg")
        self.assertTrue(prepared[0].resized)
        self.assertLessEqual(len(prepared[0].data), budget)
        self.assertGreater(prepared[0].original_bytes, budget)

    def test_missing_and_empty_files(self):
        with self.assertRaisesRegex(Exception, "note.txt was not found"):
            prepare_attachments(["/no/such/dir/note.txt"])
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "empty.txt"
            path.write_bytes(b"")
            with self.assertRaisesRegex(Exception, "empty"):
                prepare_attachments([str(path)])


if __name__ == "__main__":
    unittest.main()
