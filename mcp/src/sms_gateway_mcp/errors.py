class GatewayError(Exception):
    """A failure that is safe to show to an MCP client.

    The message must not contain a password, a webhook URL, or a bot secret.
    """
