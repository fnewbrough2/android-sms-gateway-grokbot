import asyncio
import io
import unittest
from contextlib import redirect_stderr
from unittest import mock

import httpx
from sms_gateway_mcp.errors import GatewayError
from sms_gateway_mcp.server import ServeOptions, http_app, main, mcp, serve_options


class RegisteredToolsTest(unittest.TestCase):
    def test_tool_names_and_schemas(self):
        tools = {tool.name: tool for tool in asyncio.run(mcp.list_tools())}
        self.assertEqual(
            set(tools),
            {
                "send_sms",
                "send_mms",
                "get_message_status",
                "reply_to_conversation",
                "list_inbox",
                "get_health",
                "list_bots",
            },
        )
        for name in ("reply_to_conversation", "list_inbox", "get_health"):
            self.assertIn("Needs the Local Server", tools[name].description)
        for detail in ("30 minutes", "410", "normal SMS"):
            self.assertIn(detail, tools["reply_to_conversation"].description)
        self.assertEqual(tools["reply_to_conversation"].input_schema["required"], ["text"])
        inbox = tools["list_inbox"].input_schema
        self.assertNotIn("required", inbox)
        self.assertEqual(set(inbox["properties"]), {"conversation_key", "sender", "limit", "since", "until"})
        self.assertEqual(tools["get_health"].input_schema.get("properties", {}), {})

        sms = tools["send_sms"].input_schema
        self.assertEqual(sms["properties"]["phone_numbers"]["type"], "array")
        self.assertEqual(sms["properties"]["text"]["type"], "string")
        self.assertEqual(sms["properties"]["wait_for_sent"]["default"], True)
        self.assertEqual(sms["properties"]["timeout_seconds"]["default"], 30)
        self.assertIn("sim_number", sms["properties"])
        self.assertIn("schedule_at", sms["properties"])
        self.assertEqual(sms["required"], ["phone_numbers", "text"])

        mms = tools["send_mms"].input_schema
        self.assertEqual(mms["properties"]["timeout_seconds"]["default"], 45)
        self.assertIn("attachment_paths", mms["properties"])
        self.assertIn("subject", mms["properties"])
        self.assertEqual(mms["required"], ["phone_numbers", "text", "attachment_paths"])

        status = tools["get_message_status"].input_schema
        self.assertEqual(status["required"], ["message_id"])
        bots = tools["list_bots"].input_schema
        self.assertEqual(bots.get("properties", {}), {}, "a caller must not choose a path")

    def test_wrappers_forward_arguments(self):
        from sms_gateway_mcp import server

        with mock.patch("sms_gateway_mcp.server.deliver_sms", return_value={"ok": True}) as send:
            self.assertEqual(server.send_sms(["5555550100"], "hi", False, 5), {"ok": True})
        send.assert_called_once_with(["5555550100"], "hi", False, 5, None, None, None)

        with mock.patch("sms_gateway_mcp.server.deliver_reply", return_value={"ok": True}) as reply:
            server.reply_to_conversation("hi", "conv-1", "+15555550100", "Family")
        reply.assert_called_once_with("hi", "conv-1", "+15555550100", "Family")

        with mock.patch("sms_gateway_mcp.server.read_inbox", return_value={"ok": True}) as read:
            server.list_inbox("conv-1", "Ada", 5, "a", "b")
        read.assert_called_once_with("conv-1", "Ada", 5, "a", "b")

        with mock.patch("sms_gateway_mcp.server.fetch_health", return_value={"ok": True}) as fetch:
            server.get_health()
        fetch.assert_called_once_with()

        with mock.patch("sms_gateway_mcp.server.deliver_mms", return_value={"ok": True}) as send:
            server.send_mms(["5555550100"], "hi", ["note.pdf"], "Sub", False, 9, "msg0100")
        send.assert_called_once_with(["5555550100"], "hi", ["note.pdf"], "Sub", False, 9, "msg0100")

        with mock.patch("sms_gateway_mcp.server.fetch_status", return_value={"ok": True}) as fetch:
            server.get_message_status("msg0100")
        fetch.assert_called_once_with("msg0100")

        with mock.patch("sms_gateway_mcp.server.read_bot_list", return_value={"ok": True}) as read:
            server.list_bots()
        read.assert_called_once_with()


class TransportTest(unittest.TestCase):
    def test_stdio_is_the_default(self):
        options = serve_options([], {})
        self.assertEqual(options.transport, "stdio")
        self.assertEqual(options.host, "127.0.0.1")
        self.assertEqual(options.port, 8000)

    def test_env_and_flag(self):
        options = serve_options(
            [],
            {"SMS_GATEWAY_MCP_TRANSPORT": "streamable-http", "SMS_GATEWAY_MCP_PORT": "9000"},
        )
        self.assertEqual(options.transport, "streamable-http")
        self.assertEqual(options.port, 9000)
        overridden = serve_options(["--transport", "stdio", "--port", "8001"], {"SMS_GATEWAY_MCP_TRANSPORT": "http"})
        self.assertEqual(overridden.transport, "stdio")
        self.assertEqual(overridden.port, 8001)

    def test_bad_transport_is_not_echoed(self):
        with self.assertRaises(GatewayError) as caught:
            serve_options([], {"SMS_GATEWAY_MCP_TRANSPORT": "test-pass-value"})
        self.assertNotIn("test-pass-value", str(caught.exception))

    def test_main_stops_before_binding_when_transport_is_invalid(self):
        stderr = io.StringIO()
        with (
            mock.patch.dict("os.environ", {"SMS_GATEWAY_MCP_TRANSPORT": "test-pass-value"}),
            redirect_stderr(stderr),
            self.assertRaises(SystemExit) as caught,
        ):
            main([])
        self.assertEqual(caught.exception.code, 1)
        self.assertNotIn("test-pass-value", stderr.getvalue())


HTTP = {"SMS_GATEWAY_MCP_TRANSPORT": "http"}


class HttpAuthTest(unittest.TestCase):
    TOKEN = "test-mcp-token"

    def test_other_hosts_need_a_token(self):
        for host in ("0.0.0.0", "::", "192.0.2.10", "phone.example.com"):
            with self.subTest(host), self.assertRaisesRegex(GatewayError, "SMS_GATEWAY_MCP_TOKEN"):
                serve_options(["--host", host], HTTP)
            options = serve_options(["--host", host], {**HTTP, "SMS_GATEWAY_MCP_TOKEN": self.TOKEN})
            self.assertEqual(options.token, self.TOKEN)
            self.assertNotIn(self.TOKEN, repr(options))
        with self.assertRaises(GatewayError):
            serve_options(["--host", "0.0.0.0"], {**HTTP, "SMS_GATEWAY_MCP_TOKEN": "  "})

    def test_loopback_and_stdio_work_without_a_token(self):
        for host in ("127.0.0.1", "localhost", "::1"):
            self.assertIsNone(serve_options(["--host", host], HTTP).token)
        self.assertEqual(serve_options(["--host", "0.0.0.0"], {}).transport, "stdio")

    def test_main_never_binds_an_open_port(self):
        stderr = io.StringIO()
        with (
            mock.patch.dict("os.environ", HTTP, clear=True),
            mock.patch("sms_gateway_mcp.server.uvicorn.run") as run,
            redirect_stderr(stderr),
            self.assertRaises(SystemExit),
        ):
            main(["--host", "0.0.0.0"])
        run.assert_not_called()
        self.assertIn("SMS_GATEWAY_MCP_TOKEN", stderr.getvalue())

    def _post(self, token, *authorization):
        body = {"jsonrpc": "2.0", "id": 1, "method": "tools/list"}
        headers = [("accept", "application/json, text/event-stream")]
        headers += [("authorization", value) for value in authorization]

        async def call():
            options = ServeOptions("streamable-http", "0.0.0.0", 8000, token)
            app = http_app(options)
            inner = app if token is None else app._app
            async with inner.router.lifespan_context(inner):
                transport = httpx.ASGITransport(app=app)
                async with httpx.AsyncClient(transport=transport, base_url="http://127.0.0.1:8000") as http:
                    return await http.post("/mcp", json=body, headers=headers)

        return asyncio.run(call())

    def test_requests_need_the_right_token(self):
        accepted = self._post(self.TOKEN, f"Bearer {self.TOKEN}")
        self.assertEqual(accepted.status_code, 200)
        self.assertIn("send_sms", accepted.text)
        for refused in ([], ["Bearer wrong"], ["Bearer "], [f"Basic {self.TOKEN}"], [self.TOKEN]):
            with self.subTest(refused):
                response = self._post(self.TOKEN, *refused)
                self.assertEqual(response.status_code, 401)
                self.assertEqual(response.headers["www-authenticate"], "Bearer")


if __name__ == "__main__":
    unittest.main()
