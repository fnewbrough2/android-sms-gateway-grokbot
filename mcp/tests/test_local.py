import json
import unittest

import httpx
from sms_gateway_mcp.gateway import GatewayClient
from sms_gateway_mcp.otp import PLACEHOLDER
from sms_gateway_mcp.service import get_health, list_inbox, reply_to_conversation
from sms_gateway_mcp.settings import GatewaySettings

PASSWORD = "test-pass-value"
KEY = "conv-1"


def gateway(handler, url: str = "http://192.0.2.10:8080") -> GatewayClient:
    settings = GatewaySettings(base_url=url, username="example-user", password=PASSWORD, gbconfig_path=None)
    return GatewayClient(settings, transport=httpx.MockTransport(handler), sleeper=lambda _: None)


def refuse(_: httpx.Request) -> httpx.Response:
    raise AssertionError("no request expected")


class CloudTest(unittest.TestCase):
    def test_the_cloud_server_is_not_asked(self):
        client = gateway(refuse, "https://api.sms-gate.app/3rdparty/v1")
        for result in (
            reply_to_conversation("Hi", KEY, client=client),
            list_inbox(client=client),
            get_health(client=client),
        ):
            self.assertFalse(result["ok"])
            self.assertIn("Local Server", result["error"])


class ReplyTest(unittest.TestCase):
    def answer(self, code: int, body: dict | None = None) -> dict:
        return reply_to_conversation(
            "Hi", KEY, client=gateway(lambda _: httpx.Response(code, json=body or {"message": "Reason."}))
        )

    def test_the_request_has_only_what_was_given(self):
        seen = []

        def handler(request: httpx.Request) -> httpx.Response:
            seen.append((request.method, str(request.url), json.loads(request.content)))
            return httpx.Response(200, json={"status": "sent", "via": "remote_input", "conversationKey": KEY})

        result = reply_to_conversation("Hi", KEY, client=gateway(handler))
        self.assertEqual(
            result, {"ok": True, "status": "sent", "via": "remote_input", "conversation_key": KEY}
        )
        reply_to_conversation("Hi", " ", "+15555550100", "Family", client=gateway(handler))
        url = "http://192.0.2.10:8080/messages/reply"
        self.assertEqual(seen[0], ("POST", url, {"text": "Hi", "conversationKey": KEY}))
        self.assertEqual(
            seen[1], ("POST", url, {"text": "Hi", "phoneNumber": "+15555550100", "conversationTitle": "Family"})
        )

    def test_each_answer_has_its_own_status(self):
        sms = self.answer(200, {"status": "sent", "via": "sms"})
        self.assertEqual((sms["ok"], sms["via"], sms["conversation_key"]), (True, "sms", None))
        for code, status in ((400, "invalid"), (409, "ambiguous"), (410, "expired"), (500, "failed")):
            with self.subTest(code):
                result = self.answer(code)
                self.assertEqual((result["ok"], result["status"], result["http_status"]), (False, status, code))
                self.assertTrue(result["error"].startswith("Reason."))
        self.assertIn("conversation_key", self.answer(409)["error"])

    def test_other_answers_are_errors_without_the_password(self):
        self.assertIn("Update the app", self.answer(404)["error"])
        self.assertIn("SMS_GATEWAY_AUTH", self.answer(401)["error"])
        self.assertIn("HTTP 502", self.answer(502)["error"])
        self.assertNotIn(PASSWORD, self.answer(500, {"message": f"bad {PASSWORD}"})["error"])

    def test_a_lost_answer_is_never_repeated(self):
        calls = []

        def lose(request: httpx.Request) -> httpx.Response:
            calls.append(request)
            raise httpx.ReadTimeout("lost")

        result = reply_to_conversation("Hi", KEY, client=gateway(lose))
        self.assertEqual((result["ok"], result["status"], len(calls)), (False, "unknown", 1))

        def no_route(_: httpx.Request) -> httpx.Response:
            raise httpx.ConnectError("no route")

        self.assertNotIn("status", reply_to_conversation("Hi", KEY, client=gateway(no_route)))

    def test_input_is_checked_first(self):
        client = gateway(refuse)
        for arguments in ((" ", KEY), ("Hi",), ("Hi", " "), ("a" * 4001, KEY), ("Hi", 5), ("Hi", "k" * 513), (None, KEY)):
            with self.subTest(str(arguments)[:40]):
                result = reply_to_conversation(*arguments, client=client)
                self.assertFalse(result["ok"])
                self.assertNotEqual(result["error"], "The request could not be completed.")


def message(text: str, sender: str = "+15555550100", key: str | None = KEY, **more: object) -> dict:
    item = {
        "id": "rcs:1",
        "type": "RCS",
        "sender": sender,
        "recipient": "+15555550199",
        "contentPreview": text,
        "createdAt": "2026-01-01T00:00:00.000Z",
        "attachments": [{"name": "photo.jpg"}],
        **more,
    }
    return item if key is None else {**item, "conversationKey": key, "conversationTitle": "Family"}


class InboxTest(unittest.TestCase):
    def read(self, items: object, **arguments: object) -> dict:
        response = httpx.Response(200, json=items, headers={"X-Total-Count": "7"})
        return list_inbox(**arguments, client=gateway(lambda _: response))

    def test_filters_go_to_the_phone(self):
        seen = {}

        def handler(request: httpx.Request) -> httpx.Response:
            seen.update(path=request.url.path, query=dict(request.url.params))
            return httpx.Response(200, json=[])

        result = list_inbox(
            KEY, "+1 555-555-0100", 5, "2026-01-01T00:00:00Z", "2026-01-01T01:00:00.5+01:00", client=gateway(handler)
        )
        self.assertEqual(result, {"ok": True, "messages": []})
        self.assertEqual(seen["path"], "/inbox")
        self.assertEqual(
            seen["query"],
            {
                "limit": "5",
                "from": "2026-01-01T00:00:00.000Z",
                "to": "2026-01-01T00:00:00.500Z",
                "conversationKey": KEY,
                "sender": "+1 555-555-0100",
            },
        )

    def test_a_message_has_no_attachments_and_not_the_phones_own_number(self):
        result = self.read([message("Dinner?", simNumber=1)])
        self.assertEqual(result["total"], 7)
        self.assertEqual(
            result["messages"],
            [
                {
                    "id": "rcs:1",
                    "type": "RCS",
                    "sender": "+15555550100",
                    "text": "Dinner?",
                    "received_at": "2026-01-01T00:00:00.000Z",
                    "sim_number": 1,
                    "conversation_key": KEY,
                    "conversation_title": "Family",
                }
            ],
        )

    def test_codes_and_the_login_are_never_returned(self):
        result = self.read(
            [
                message("Your verification code is 482913", "72345", None),
                message("34383239", type="DATA_SMS"),
                message(f"my password is {PASSWORD}"),
                message("x" * 5000),
            ]
        )
        first, data, login, long = result["messages"]
        self.assertEqual((first["text"], first["redacted"]), (PLACEHOLDER, True))
        self.assertIsNone(data["text"])
        self.assertNotIn(PASSWORD, login["text"])
        self.assertEqual((len(long["text"]), long["truncated"]), (2000, True))
        self.assertNotIn("482913", json.dumps(result))

    def test_an_app_that_ignores_the_filters_is_noticed(self):
        items = [message("one"), message("two", key="conv-2"), message("three", "Ada", None)]
        by_key = self.read(items, conversation_key=KEY)
        self.assertEqual([item["text"] for item in by_key["messages"]], ["one"])
        self.assertIn("1.3.0", by_key["note"])
        self.assertNotIn("total", by_key)
        by_sender = self.read(items, sender="(555) 555-0100")
        self.assertEqual([item["text"] for item in by_sender["messages"]], ["one", "two"])
        self.assertEqual([item["text"] for item in self.read(items, sender="ada")["messages"]], ["three"])
        self.assertEqual(self.read(items, sender="50100")["messages"], [])

    def test_input_is_checked_first(self):
        client = gateway(refuse)
        for arguments in (
            {"limit": 0},
            {"limit": 101},
            {"limit": True},
            {"since": "yesterday"},
            {"until": "2026-01-01T00:00:00"},
            {"since": "2026-01-02T00:00:00Z", "until": "2026-01-01T00:00:00Z"},
            {"sender": 5},
        ):
            with self.subTest(arguments):
                result = list_inbox(**arguments, client=client)
                self.assertFalse(result["ok"])
                self.assertNotEqual(result["error"], "The request could not be completed.")

    def test_errors(self):
        self.assertFalse(self.read({"message": "no list"})["ok"])
        for code, text in ((400, "Reason."), (401, "SMS_GATEWAY_AUTH"), (503, "Reason.")):
            response = httpx.Response(code, json={"message": "Reason."})
            result = list_inbox(client=gateway(lambda _, response=response: response))
            self.assertIn(text, result["error"])


CHECK = {"status": "pass", "observedValue": 80, "observedUnit": "percent", "description": "Battery level"}


class HealthTest(unittest.TestCase):
    def read(self, code: int, body: object) -> dict:
        return get_health(client=gateway(lambda _: httpx.Response(code, json=body)))

    def test_checks_are_listed(self):
        result = self.read(
            200, {"status": "pass", "version": "1.3.0", "releaseId": 5, "checks": {"battery:level": CHECK}}
        )
        self.assertEqual(
            result,
            {
                "ok": True,
                "status": "pass",
                "version": "1.3.0",
                "checks": {
                    "battery:level": {
                        "status": "pass",
                        "value": 80,
                        "unit": "percent",
                        "description": "Battery level",
                    }
                },
            },
        )

    def test_a_failed_check_is_a_report_and_not_an_error(self):
        result = self.read(500, {"status": "fail", "checks": {"connection:status": {**CHECK, "status": "fail"}}})
        self.assertTrue(result["ok"])
        self.assertEqual(result["status"], "fail")

    def test_anything_else_is_an_error(self):
        for code, body in ((500, {"message": "crash"}), (200, []), (200, {"status": "ok"}), (404, {})):
            with self.subTest(code=code, body=body):
                self.assertFalse(self.read(code, body)["ok"])


if __name__ == "__main__":
    unittest.main()
