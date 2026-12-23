package me.capcom.smsgateway.modules.webhooks.delivery

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class WebhookAuthMode {
    /** `X-Hub-Signature-256: sha256=<hex HMAC-SHA256(body, secret)>`. The secret is never sent. */
    GROKBOT_HMAC,

    /** `Authorization: Bearer <secret>`. */
    BEARER,

    /** Upstream SMSGate: `X-Signature: <hex HMAC-SHA256(body + timestamp, secret)>` and `X-Timestamp`. */
    LEGACY_SMSGATE;

    companion object {
        val DEFAULT = GROKBOT_HMAC

        fun parse(value: String?): WebhookAuthMode? =
            entries.find { it.name.equals(value?.trim(), ignoreCase = true) }
    }
}

object WebhookSigner {
    /**
     * @param body the exact bytes that go on the wire. The signature covers these bytes and no
     * re-encoded copy of them.
     */
    fun headers(
        mode: WebhookAuthMode,
        secret: String,
        body: ByteArray,
        epochSeconds: Long = System.currentTimeMillis() / 1000,
    ): Map<String, String> = when (mode) {
        WebhookAuthMode.GROKBOT_HMAC -> mapOf(
            "X-Hub-Signature-256" to "sha256=" + hmacSha256Hex(secret, body)
        )

        WebhookAuthMode.BEARER -> mapOf("Authorization" to "Bearer $secret")

        WebhookAuthMode.LEGACY_SMSGATE -> epochSeconds.toString().let { timestamp ->
            mapOf(
                "X-Signature" to hmacSha256Hex(secret, body, timestamp.toByteArray(Charsets.UTF_8)),
                "X-Timestamp" to timestamp,
            )
        }
    }

    private fun hmacSha256Hex(secret: String, vararg parts: ByteArray): String {
        val mac = Mac.getInstance(ALGORITHM)
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), ALGORITHM))
        parts.forEach(mac::update)
        return mac.doFinal().joinToString("") { "%02x".format(it) }
    }

    private const val ALGORITHM = "HmacSHA256"
}

/** Cleans up what people actually paste: a key, `Bearer <key>`, or a whole header line. */
object WebhookSecret {
    private val HEADER = Regex("^['\"]?authorization['\"]?\\s*:\\s*", RegexOption.IGNORE_CASE)
    private val SCHEME = Regex("^bearer(?:\\s+|$)", RegexOption.IGNORE_CASE)
    private val QUOTES = charArrayOf('"', '\'', '`')

    /** @throws IllegalArgumentException when no usable secret is left. */
    fun normalize(raw: String): String {
        val secret = raw.trim().trim(*QUOTES)
            .replace(HEADER, "")
            .trim().trim(*QUOTES)
            .replace(SCHEME, "")
            .trim()

        require(secret.isNotEmpty()) { "The secret is empty" }
        // Anything else can't be sent in an HTTP header and usually means a broken paste.
        require(secret.all { it in '!'..'~' }) { "The secret contains spaces or unsupported characters" }

        return secret
    }
}
