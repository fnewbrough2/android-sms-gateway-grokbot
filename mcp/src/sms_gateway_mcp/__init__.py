"""SMS, MMS, inbox, and health tools for MCP clients.

The server talks to an Android SMS Gateway Cloud Server or Local Server.
Credentials are read from the environment and are never returned by a tool.
"""

__version__ = "1.2.0"

# A browser-like default from urllib or httpx is rejected by the cloud API.
USER_AGENT = "android-sms-gateway-mcp/1.2"
