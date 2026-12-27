package me.capcom.smsgateway.modules.webhooks.delivery

import me.capcom.smsgateway.BuildConfig
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

data class WebhookRequest(
    val url: String,
    val mode: WebhookAuthMode,
    val secret: String,
    val body: ByteArray,
    /** The same for every retry, so a receiver can drop repeats of a delivery it already got. */
    val deliveryId: String,
    /** Reads the JSON body of a 2xx answer into [DeliveryResult.responseBody]. */
    val readsResponse: Boolean = false,
)

data class DeliveryResult(
    /** Null when no HTTP response arrived. */
    val httpCode: Int?,
    val latencyMs: Long,
    val error: String?,
    val retryAfterMs: Long? = null,
    val retryable: Boolean = true,
    /** Only for a request with [WebhookRequest.readsResponse] that got a small JSON answer. */
    val responseBody: String? = null,
) {
    val isSuccess: Boolean
        get() = error == null

    /** No answer, too many requests or a server error: the next event would fare the same. */
    val isDestinationDown: Boolean
        get() = !isSuccess && retryable &&
                (httpCode == null || httpCode == 429 || httpCode >= 500)
}

/** The only place that sends webhooks: the queue, the fallback worker and the test ping use it. */
class WebhookSender(
    private val client: OkHttpClient = defaultClient(),
    private val nanoTime: () -> Long = System::nanoTime,
) {
    fun send(request: WebhookRequest): DeliveryResult {
        val url = request.url.toHttpUrlOrNull()
            ?: return DeliveryResult(null, 0, "Invalid URL", retryable = false)

        val httpRequest = try {
            Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("X-SMSGate-Delivery", request.deliveryId)
                .apply {
                    WebhookSigner.headers(request.mode, request.secret, request.body)
                        .forEach { (name, value) -> header(name, value) }
                }
                .post(request.body.toRequestBody(JSON))
                .build()
        } catch (e: IllegalArgumentException) {
            // OkHttp puts the header value in some of these messages.
            return DeliveryResult(null, 0, "The secret can't be sent in a header", retryable = false)
        }

        val startedAt = nanoTime()
        fun elapsedMs() = TimeUnit.NANOSECONDS.toMillis(nanoTime() - startedAt)

        return try {
            client.newCall(httpRequest).execute().use { response ->
                val latency = elapsedMs()
                val code = response.code
                if (response.isSuccessful) {
                    val body = if (request.readsResponse) readJson(response) else null
                    return DeliveryResult(code, latency, null, responseBody = body)
                }

                val detail = runCatching { response.peekBody(ERROR_BODY_BYTES).string() }
                    .getOrDefault("")
                    .replace(WHITESPACE, " ")
                    .replace(request.secret, "***")
                    .trim()
                DeliveryResult(
                    httpCode = code,
                    latencyMs = latency,
                    error = listOf("HTTP $code", detail).filter { it.isNotEmpty() }.joinToString(": "),
                    retryAfterMs = parseRetryAfter(response.header("Retry-After")),
                    retryable = code !in PERMANENT_CODES,
                )
            }
        } catch (e: IOException) {
            DeliveryResult(null, elapsedMs(), describe(e, url))
        }
    }

    /**
     * The request already got through, so nothing that goes wrong here may count as a failure and
     * send it again. A larger body is ignored as a whole.
     */
    private fun readJson(response: Response): String? = try {
        val type = response.body.contentType()
        val isJson = type == null || type.subtype == "json" || type.subtype.endsWith("+json")
        val source = response.body.source()
        if (!isJson || source.request(MAX_RESPONSE_BYTES + 1L)) null
        else source.readUtf8().ifBlank { null }
    } catch (e: IOException) {
        null
    }

    private fun describe(e: IOException, url: HttpUrl): String =
        "${e.javaClass.simpleName}: ${e.message ?: "no details"}"
            .replace(url.toString(), WebhookUrls.redact(url.toString()))

    companion object {
        val USER_AGENT = "${BuildConfig.APPLICATION_ID}/${BuildConfig.VERSION_NAME}"
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val WHITESPACE = Regex("\\s+")
        private const val ERROR_BODY_BYTES = 300L
        const val MAX_RESPONSE_BYTES = 16 * 1024

        /** Sending the same request again can't change these answers. */
        private val PERMANENT_CODES = setOf(400, 405, 410, 413, 414, 415, 422)

        /** Redirects are off: following one would hand the credentials to another address. */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        fun parseRetryAfter(value: String?, now: ZonedDateTime = ZonedDateTime.now()): Long? {
            val trimmed = value?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            trimmed.toLongOrNull()?.let { return if (it >= 0) it * 1000 else null }
            return runCatching {
                val until = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME)
                Duration.between(now, until).toMillis().coerceAtLeast(0)
            }.getOrNull()
        }
    }
}
