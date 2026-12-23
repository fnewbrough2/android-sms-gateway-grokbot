import asyncio
import io
import unittest
from contextlib import redirect_stderr
from unittest import mock

from sms_gateway_mcp.errors import GatewayError
from sms_gateway_mcp.server import main, mcp, serve_options


class RegisteredToolsTest(unittest.TestCase):
    def test_tool_names_and_schemas(self):
        tools = {tool.name: tool for tool in asyncio.run(mcp.list_tools())}
        self.assertEqual(set(tools), {"send_sms", "send_mms", "get_message_status", "list_bots"})

        sms = tools["send_sms"].input_schema
        self.assertEqual(sms["properties"]["phone_numbers"]["type"], "array")
        self.assertEqual(sms["properties"]["text"]["type"], "string")
        self.assertEqual(sms["properties"]["wait_for_sent"]["default"], True)
        self.assertEqual(sms["properties"]["timeout_seconds"]["default"], 30)
        self.assertEqual(sms["required"], ["phone_numbers", "text"])

        mms = tools["send_mms"].input_schema
        self.assertEqual(mms["properties"]["timeout_seconds"]["default"], 45)
        self.assertIn("attachment_paths", mms["properties"])
        self.assertIn("subject", mms["properties"])
        self.assertEqual(mms["required"], ["phone_numbers", "text", "attachment_paths"])

        status = tools["get_message_status"].input_schema
        self.assertEqual(status["required"], ["message_id"])
        bots = tools["list_bots"].input_schema
        self.assertIn("config_path", bots["properties"])
        self.assertEqual(bots.get("required", []), [])

    def test_wrappers_forward_arguments(self):
        from sms_gateway_mcp import server

        with mock.patch("sms_gateway_mcp.server.deliver_sms", return_value={"ok": True}) as send:
            self.assertEqual(server.send_sms(["5555550100"], "hi", False, 5), {"ok": True})
        send.assert_called_once_with(["5555550100"], "hi", False, 5)

        with mock.patch("sms_gateway_mcp.server.deliver_mms", return_value={"ok": True}) as send:
            server.send_mms(["5555550100"], "hi", ["note.txt"], "Sub", False, 9)
        send.assert_called_once_with(["5555550100"], "hi", ["note.txt"], "Sub", False, 9)

        with mock.patch("sms_gateway_mcp.server.fetch_status", return_value={"ok": True}) as fetch:
            server.get_message_status("msg0100")
        fetch.assert_called_once_with("msg0100")

        with mock.patch("sms_gateway_mcp.server.read_bot_list", return_value={"ok": True}) as read:
            server.list_bots("bots.gbconfig.json")
        read.assert_called_once_with("bots.gbconfig.json")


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


if __name__ == "__main__":
    unittest.main()
