package me.capcom.smsgateway.modules.webhooks.delivery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WebhookSignerTest {

    @Test
    fun `grok bot mode matches the published GitHub test vector`() {
        val headers = WebhookSigner.headers(
            WebhookAuthMode.GROKBOT_HMAC,
            "It's a Secret to Everybody",
            "Hello, World!".toByteArray(),
        )

        assertEquals(
            mapOf(
                "X-Hub-Signature-256" to
                        "sha256=757107ea0eb2509fc211221cce984b8a37570b6d7586c22c46f4379c8b043e17"
            ),
            headers
        )
    }

    @Test
    fun `bearer mode sends the token and nothing else`() {
        assertEquals(
            mapOf("Authorization" to "Bearer abc.DEF-123"),
            WebhookSigner.headers(WebhookAuthMode.BEARER, "abc.DEF-123", "{}".toByteArray())
        )
    }

    @Test
    fun `legacy mode signs the body followed by the timestamp`() {
        // printf '{"a":1}1700000000' | openssl dgst -sha256 -hmac secret
        assertEquals(
            mapOf(
                "X-Signature" to LEGACY_SIGNATURE,
                "X-Timestamp" to "1700000000",
            ),
            WebhookSigner.headers(
                WebhookAuthMode.LEGACY_SMSGATE,
                "secret",
                """{"a":1}""".toByteArray(),
                epochSeconds = 1_700_000_000,
            )
        )
    }

    @Test
    fun `pasted secrets are cleaned up`() {
        listOf(
            "  sk_123  ",
            "\"sk_123\"",
            "Bearer sk_123",
            "bearer   sk_123\n",
            "Authorization: Bearer sk_123",
            "'authorization: bearer sk_123'",
        ).forEach { assertEquals(it, "sk_123", WebhookSecret.normalize(it)) }
    }

    @Test
    fun `secrets that can't be a header value are rejected`() {
        listOf("", "   ", "Bearer ", "two words", "naïve", "a\nb").forEach {
            assertThrows(it, IllegalArgumentException::class.java) { WebhookSecret.normalize(it) }
        }
    }

    @Test
    fun `auth modes are parsed without regard to case`() {
        assertEquals(WebhookAuthMode.BEARER, WebhookAuthMode.parse(" bearer "))
        assertEquals(null, WebhookAuthMode.parse("other"))
        assertEquals(WebhookAuthMode.GROKBOT_HMAC, WebhookAuthMode.DEFAULT)
    }

    companion object {
        private const val LEGACY_SIGNATURE = "5bfb71b792ec829c706a4d9bf7e6cb063d5abc4336963b9ecdb01288e5befb5b"
    }
}
