package me.capcom.smsgateway.modules.auto

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Signature for `GET /v1/replies/{conversationId}`.
 *
 * `X-GrokBot-Signature` is `sha256=` plus the hex HMAC-SHA256 of
 * `{timestamp}.GET./v1/replies/{conversationId}.{sha256 of an empty body}`, keyed with the relay secret.
 */
object AutoReplyRelay {
    const val EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    const val HEADER_TIMESTAMP = "X-GrokBot-Timestamp"
    const val HEADER_SIGNATURE = "X-GrokBot-Signature"

    fun canonical(timestampSeconds: String, conversationId: String): String =
        "$timestampSeconds.GET./v1/replies/$conversationId.$EMPTY_SHA256"

    fun signature(secret: String, timestampSeconds: String, conversationId: String): String =
        "sha256=" + hmacSha256Hex(secret, canonical(timestampSeconds, conversationId))

    fun hmacSha256Hex(secret: String, message: String): String {
        val mac = Mac.getInstance(ALGORITHM)
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), ALGORITHM))
        mac.update(message.toByteArray(Charsets.UTF_8))
        return mac.doFinal().joinToString("") { "%02x".format(it) }
    }

    private const val ALGORITHM = "HmacSHA256"
}
