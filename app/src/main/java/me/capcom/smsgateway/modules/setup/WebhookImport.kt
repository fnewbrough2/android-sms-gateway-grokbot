package me.capcom.smsgateway.modules.setup

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookSecret

/** Whatever could be found in pasted text. */
data class ImportedWebhook(
    val url: String?,
    val secret: String?,
)

/**
 * Reads the webhook URL and key out of pasted text: a JSON object, a curl command, or a page
 * section copied as it is.
 */
object WebhookImport {
    private val URL = Regex("https?://[^\\s\"'`<>\\\\]+")
    private val URL_FIELDS = listOf("url", "webhook_url", "webhookUrl", "webhook")
    private val SECRET_FIELDS =
        listOf("secret", "key", "token", "api_key", "apiKey", "signing_key", "bearer", "authorization")

    private val AUTHORIZATION =
        Regex("authorization['\"]?\\s*:\\s*['\"]?(?:bearer\\s+)?([!-~]+)", RegexOption.IGNORE_CASE)
    private val LABELED = Regex(
        "\\b(?:secret|key|token|bearer)\\b['\"]?\\s*[:=]?\\s*['\"]?([!-~]{8,})",
        RegexOption.IGNORE_CASE
    )

    fun parse(raw: String): ImportedWebhook {
        val text = raw.trim()
        parseJson(text)?.let { return it }

        val url = URL.find(text)?.value?.trimEnd('.', ',', ';', ')', ']')
        val rest = if (url != null) text.replace(url, " ") else text

        val secret = AUTHORIZATION.find(rest)?.groupValues?.get(1)
            ?: LABELED.find(rest)?.groupValues?.get(1)
            // A key on a line of its own, or nothing but a key.
            ?: rest.lines().map(String::trim).singleOrNull { it.length >= 16 && ' ' !in it }

        return ImportedWebhook(url, secret?.let(::clean))
    }

    private fun parseJson(text: String): ImportedWebhook? {
        if (!text.startsWith("{")) return null
        val json = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            ?: return null
        val url = json.firstString(URL_FIELDS)
        val secret = json.firstString(SECRET_FIELDS)
        if (url == null && secret == null) return null
        return ImportedWebhook(url, secret?.let(::clean))
    }

    private fun JsonObject.firstString(names: List<String>): String? = names.firstNotNullOfOrNull {
        get(it)?.takeIf { value -> value.isJsonPrimitive }?.asString?.ifBlank { null }
    }

    private fun clean(secret: String): String? =
        runCatching { WebhookSecret.normalize(secret.trimEnd(',', ';', '"', '\'', '\\')) }.getOrNull()
}
