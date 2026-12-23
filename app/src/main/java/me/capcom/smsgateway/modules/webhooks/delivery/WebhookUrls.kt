package me.capcom.smsgateway.modules.webhooks.delivery

import me.capcom.smsgateway.helpers.BuildHelper
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object WebhookUrls {
    /** @throws IllegalArgumentException when webhooks must not be sent to this URL. */
    fun requireValid(raw: String, allowCleartext: Boolean = BuildHelper.isInsecureVersion): String {
        val url = raw.trim()
        val parsed = url.toHttpUrlOrNull()
        require(
            parsed != null && (parsed.isHttps || allowCleartext || parsed.host == "127.0.0.1")
        ) { "url must start with https:// or http://127.0.0.1" }

        return url
    }

    /** Drops the user info and query, where some services put credentials, for logs and errors. */
    fun redact(url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return "invalid URL"
        return parsed.newBuilder()
            .username("")
            .password("")
            .query(null)
            .fragment(null)
            .build()
            .toString() + if (parsed.query != null) "?…" else ""
    }
}
