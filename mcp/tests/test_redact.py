import base64
import unittest

from sms_gateway_mcp.redact import redact


class RedactTest(unittest.TestCase):
    def test_removes_password_basic_token_and_url_userinfo(self):
        username = "example-user"
        password = "test-pass-value"
        token = base64.b64encode(f"{username}:{password}".encode()).decode("ascii")
        text = (
            f"login {username}:{password} Authorization: Basic {token} "
            f"and https://{username}:{password}@example.com/hooks"
        )
        cleaned = redact(text, [password, username, f"{username}:{password}", token, f"Basic {token}"])
        self.assertNotIn(password, cleaned)
        self.assertNotIn(username, cleaned)
        self.assertNotIn(token, cleaned)
        self.assertIn("//[redacted]@", cleaned)


if __name__ == "__main__":
    unittest.main()
