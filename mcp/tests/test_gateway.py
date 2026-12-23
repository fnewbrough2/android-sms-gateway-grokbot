import base64
import io
import json
import logging
import tempfile
import unittest
from pathlib import Path

import httpx
from sms_gateway_mcp import USER_AGENT
from sms_gateway_mcp.gateway import GatewayClient, build_sms_payload
from sms_gateway_mcp.service import get_message_status, send_mms, send_sms
from sms_gateway_mcp.settings import GatewaySettings

PASSWORD = "test-pass-value"
USERNAME = "example-user"


class Clock:
    def __init__(self) -> None:
        self.now = 0.0

    def monotonic(self) -> float:
        return self.now

    def sleep(self, seconds: float) -> None:
        self.now += seconds


def gateway(handler, clock: Clock | None = None) -> GatewayClient:
    clock = clock or Clock()
    settings = GatewaySettings(
        base_url="https://api.sms-gate.app/3rdparty/v1",
        username=USERNAME,
        password=PASSWORD,
        gbconfig_path=None,
    )
    return GatewayClient(
        settings,
        transport=httpx.MockTransport(handler),
        clock=clock.monotonic,
        sleeper=clock.sleep,
    )


def body_of(state: str, message_id: str = "msg0100", error: str | None = None) -> dict:
    recipient = {"phoneNumber": "+15555550100", "state": state}
    if error:
        recipient["error"] = error
    return {
        "id": message_id,
        "deviceId": "device-should-not-leak",
        "state": state,
        "recipients": [recipient],
        "states": {state: "2026-01-01T00:00:00Z"},
        "textMessage": {"text": "should-not-echo"},
    }


class SendSmsTest(unittest.TestCase):
    def test_payload_normalizes_numbers_and_uses_the_text_message_shape(self):
        payload = build_sms_payload(["(555) 555-0100", "5555550100"], "Hello")
        self.assertEqual(
            payload,
            {"phoneNumbers": ["+15555550100"], "textMessage": {"text": "Hello"}},
        )

    def test_posts_to_the_cloud_path_and_returns_status(self):
        seen = {}

        def handler(request: httpx.Request) -> httpx.Response:
            seen["method"] = request.method
            seen["url"] = str(request.url)
            seen["ua"] = request.headers["user-agent"]
            seen["body"] = json.loads(request.content.decode())
            seen["authorization"] = request.headers["authorization"]
            return httpx.Response(202, json=body_of("Sent"))

        result = send_sms(["555-555-0100"], "Hello", client=gateway(handler))
        self.assertTrue(result["ok"])
        self.assertEqual(seen["method"], "POST")
        self.assertEqual(seen["url"], "https://api.sms-gate.app/3rdparty/v1/messages")
        self.assertEqual(seen["ua"], USER_AGENT)
        self.assertNotIn("python-urllib", seen["ua"].lower())
        self.assertEqual(seen["body"], {"phoneNumbers": ["+15555550100"], "textMessage": {"text": "Hello"}})
        token = base64.b64decode(seen["authorization"].split(" ", 1)[1]).decode()
        self.assertEqual(token, f"{USERNAME}:{PASSWORD}")
        self.assertEqual(result["state"], "Sent")
        self.assertTrue(result["terminal"])
        self.assertFalse(result["timed_out"])
        self.assertEqual(result["polls"], 0)
        self.assertEqual(result["recipients"][0]["phone_number"], "+15555550100")
        dumped = json.dumps(result)
        self.assertNotIn(PASSWORD, dumped)
        self.assertNotIn(USERNAME, dumped)
        self.assertNotIn("device-should-not-leak", dumped)
        self.assertNotIn("should-not-echo", dumped)

    def test_polls_until_a_terminal_state(self):
        states = iter(["Processed", "Sent"])

        def handler(request: httpx.Request) -> httpx.Response:
            if request.method == "POST":
                return httpx.Response(202, json=body_of("Pending"))
            return httpx.Response(200, json=body_of(next(states)))

        clock = Clock()
        result = send_sms(["5555550100"], "Hello", timeout_seconds=30, client=gateway(handler, clock))
        self.assertEqual(result["state"], "Sent")
        self.assertEqual(result["polls"], 2)
        self.assertEqual(result["elapsed_seconds"], 1.0)
        self.assertFalse(result["timed_out"])
        self.assertEqual(clock.now, 1.0)

    def test_timeout_returns_the_last_state(self):
        def handler(request: httpx.Request) -> httpx.Response:
            state = "Pending"
            code = 202 if request.method == "POST" else 200
            return httpx.Response(code, json=body_of(state))

        result = send_sms(["5555550100"], "Hello", timeout_seconds=1, client=gateway(handler))
        self.assertTrue(result["ok"])
        self.assertTrue(result["timed_out"])
        self.assertEqual(result["state"], "Pending")
        self.assertFalse(result["terminal"])
        self.assertEqual(result["polls"], 2)

    def test_failed_is_terminal(self):
        def handler(request: httpx.Request) -> httpx.Response:
            if request.method == "POST":
                return httpx.Response(202, json=body_of("Pending"))
            return httpx.Response(200, json=body_of("Failed", error=f"carrier dropped {PASSWORD}"))

        result = send_sms(["5555550100"], "Hello", client=gateway(handler))
        self.assertEqual(result["state"], "Failed")
        self.assertTrue(result["terminal"])
        self.assertEqual(result["polls"], 1)
        self.assertNotIn(PASSWORD, json.dumps(result))
        self.assertIn("[redacted]", result["recipients"][0]["error"])

    def test_wait_for_sent_false_does_not_poll(self):
        def handler(request: httpx.Request) -> httpx.Response:
            if request.method != "POST":
                raise AssertionError(request.method)
            return httpx.Response(202, json=body_of("Pending"))

        result = send_sms(["5555550100"], "Hello", wait_for_sent=False, client=gateway(handler))
        self.assertEqual(result["state"], "Pending")
        self.assertEqual(result["polls"], 0)
        self.assertFalse(result["timed_out"])

    def test_auth_and_gateway_errors_do_not_echo_the_password(self):
        def refused(request: httpx.Request) -> httpx.Response:
            return httpx.Response(
                401,
                json={"message": f"bad {PASSWORD}"},
                headers={"content-type": "application/json"},
            )

        result = send_sms(["5555550100"], "Hello", client=gateway(refused))
        self.assertFalse(result["ok"])
        self.assertNotIn(PASSWORD, result["error"])
        self.assertIn("refused the login", result["error"])

        def rejected(request: httpx.Request) -> httpx.Response:
            return httpx.Response(
                400,
                json={"message": f"nope {PASSWORD}"},
                headers={"content-type": "application/json"},
            )

        result = send_sms(["5555550100"], "Hello", client=gateway(rejected))
        self.assertFalse(result["ok"])
        self.assertNotIn(PASSWORD, result["error"])
        self.assertIn("rejected", result["error"])

    def test_connection_errors_hide_the_url(self):
        def handler(request: httpx.Request) -> httpx.Response:
            raise httpx.ConnectError(f"https://{USERNAME}:{PASSWORD}@api.sms-gate.app/3rdparty/v1/messages")

        result = send_sms(["5555550100"], "Hello", client=gateway(handler))
        self.assertEqual(result["error"], "The gateway could not be reached.")
        self.assertNotIn(PASSWORD, result["error"])

    def test_logs_status_without_the_password(self):
        stream = io.StringIO()
        handler_log = logging.StreamHandler(stream)
        logger = logging.getLogger("sms_gateway_mcp.gateway")
        previous = logger.level
        logger.addHandler(handler_log)
        logger.setLevel(logging.INFO)
        logger.propagate = False
        try:

            def handler(request: httpx.Request) -> httpx.Response:
                return httpx.Response(
                    400,
                    json={"message": PASSWORD},
                    headers={"content-type": "application/json"},
                )

            send_sms(["5555550100"], "Hello", client=gateway(handler))
        finally:
            logger.removeHandler(handler_log)
            logger.setLevel(previous)
            logger.propagate = True
        logged = stream.getvalue()
        self.assertIn("HTTP 400", logged)
        self.assertNotIn(PASSWORD, logged)

    def test_unexpected_errors_are_generic(self):
        class Boom:
            def send_sms(self, *_args, **_kwargs):
                raise RuntimeError(PASSWORD)

        service_logger = logging.getLogger("sms_gateway_mcp.service")
        service_logger.disabled = True
        try:
            result = send_sms(["5555550100"], "Hello", client=Boom())
        finally:
            service_logger.disabled = False
        self.assertEqual(result["error"], "The request could not be completed.")
        self.assertNotIn(PASSWORD, json.dumps(result))


class SendMmsTest(unittest.TestCase):
    def test_mms_payload_matches_the_openapi_contract(self):
        seen = {}

        def handler(request: httpx.Request) -> httpx.Response:
            seen["body"] = json.loads(request.content.decode())
            return httpx.Response(202, json=body_of("Pending"))

        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "note.txt"
            path.write_bytes(b"hello")
            result = send_mms(
                ["5555550199"],
                "See this",
                [str(path)],
                "Hello",
                wait_for_sent=False,
                client=gateway(handler),
            )
        message = seen["body"]["mmsMessage"]
        self.assertEqual(seen["body"]["phoneNumbers"], ["+15555550199"])
        self.assertEqual(message["subject"], "Hello")
        self.assertEqual(message["text"], "See this")
        attachment = message["attachments"][0]
        self.assertEqual(set(attachment), {"contentType", "data", "name"})
        self.assertEqual(attachment["contentType"], "text/plain")
        self.assertEqual(attachment["name"], "note.txt")
        self.assertEqual(base64.b64decode(attachment["data"]), b"hello")
        self.assertNotIn("data", result["attachments"][0])
        self.assertNotIn(attachment["data"], json.dumps(result))
        self.assertFalse(result["attachments"][0]["resized"])

    def test_send_mms_resizes_before_posting(self):
        from PIL import Image

        seen = {}

        def handler(request: httpx.Request) -> httpx.Response:
            seen["body"] = json.loads(request.content.decode())
            return httpx.Response(202, json=body_of("Sent"))

        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "photo.png"
            image = Image.new("RGB", (160, 160))
            pixels = image.load()
            for x in range(160):
                for y in range(160):
                    pixels[x, y] = ((x * 13) % 256, (y * 7) % 256, (x * y) % 256)
            image.save(path, format="PNG")
            original = path.stat().st_size
            limit = max(1500, original // 3)
            self.assertGreater(original, limit)
            result = send_mms(
                ["5555550100"],
                "",
                [str(path)],
                None,
                wait_for_sent=False,
                client=gateway(handler),
                attachment_limit=limit,
            )
        attachment = seen["body"]["mmsMessage"]["attachments"][0]
        raw = base64.b64decode(attachment["data"])
        self.assertEqual(attachment["contentType"], "image/jpeg")
        self.assertEqual(attachment["name"], "photo.jpg")
        self.assertEqual(len(raw), result["attachments"][0]["bytes"])
        self.assertLessEqual(len(raw), limit)
        self.assertTrue(result["attachments"][0]["resized"])
        self.assertNotIn("text", seen["body"]["mmsMessage"])
        self.assertNotIn("subject", seen["body"]["mmsMessage"])


class GetMessageStatusTest(unittest.TestCase):
    def test_gets_one_message(self):
        def handler(request: httpx.Request) -> httpx.Response:
            self.assertEqual(request.method, "GET")
            self.assertEqual(str(request.url), "https://api.sms-gate.app/3rdparty/v1/messages/msg0100")
            self.assertEqual(request.headers["user-agent"], USER_AGENT)
            return httpx.Response(200, json=body_of("Delivered"))

        result = get_message_status("msg0100", client=gateway(handler))
        self.assertTrue(result["ok"])
        self.assertEqual(result["state"], "Delivered")
        self.assertTrue(result["terminal"])
        self.assertNotIn("polls", result)

    def test_rejects_a_path_before_calling_the_gateway(self):
        called = False

        def handler(request: httpx.Request) -> httpx.Response:
            nonlocal called
            called = True
            return httpx.Response(500, json={"message": "no"})

        result = get_message_status("../secret", client=gateway(handler))
        self.assertFalse(called)
        self.assertFalse(result["ok"])
        self.assertIn("not valid", result["error"])


if __name__ == "__main__":
    unittest.main()
