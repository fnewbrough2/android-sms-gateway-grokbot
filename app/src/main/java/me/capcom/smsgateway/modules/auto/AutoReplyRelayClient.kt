package me.capcom.smsgateway.modules.auto

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** One answer from the reply relay. Audio fields are omitted when the bot sent none. */
data class RelayReply(
    val conversationId: String,
    val botId: String,
    val botName: String,
    val text: String,
    val audioBase64: String?,
    val audioMime: String?,
    val createdAt: String?,
)

enum class RelayFailure {
    TimedOut,
    Refused,
    Failed,
    Unreadable,
}

sealed class RelayPollResult {
    data class Ready(val reply: RelayReply) : RelayPollResult()
    data class Failed(val failure: RelayFailure) : RelayPollResult()
    data object Cancelled : RelayPollResult()
}

data class RelayHttpResponse(val code: Int?, val body: String?)

fun interface RelayTransport {
    fun get(url: String, headers: Map<String, String>): RelayHttpResponse
}

/**
 * Polls `GET {baseUrl}/v1/replies/{conversationId}` until the bot has answered.
 *
 * A 404 means "not yet". Auth failures stop at once. Other failures are tried again until the
 * time or the attempt limit runs out. Nothing here is written to the log.
 */
class AutoReplyRelayClient(
    private val transport: RelayTransport = OkHttpRelayTransport(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun poll(
        baseUrl: String,
        conversationId: String,
        secret: String,
        isCurrent: () -> Boolean = { true },
    ): RelayPollResult {
        if (!isConversationId(conversationId)) return RelayPollResult.Failed(RelayFailure.Failed)
        val base = baseUrl.trim().trimEnd('/')
        val started = clock()
        var attempt = 0
        var sawTrouble = false
        while (attempt < MAX_ATTEMPTS && clock() - started < TIMEOUT_MS) {
            if (!isCurrent()) return RelayPollResult.Cancelled
            coroutineContext.ensureActive()
            attempt++
            when (val outcome = once(base, conversationId, secret)) {
                is Attempt.Ready -> return RelayPollResult.Ready(outcome.reply)
                Attempt.NotReady -> Unit
                Attempt.Refused -> return RelayPollResult.Failed(RelayFailure.Refused)
                Attempt.Unreadable -> return RelayPollResult.Failed(RelayFailure.Unreadable)
                Attempt.GiveUp -> return RelayPollResult.Failed(RelayFailure.Failed)
                Attempt.Trouble -> sawTrouble = true
            }
            if (attempt >= MAX_ATTEMPTS || clock() - started >= TIMEOUT_MS) break
            if (!isCurrent()) return RelayPollResult.Cancelled
            sleep(INTERVAL_MS)
        }
        return RelayPollResult.Failed(if (sawTrouble) RelayFailure.Failed else RelayFailure.TimedOut)
    }

    private fun once(base: String, conversationId: String, secret: String): Attempt {
        val url = "$base/v1/replies/$conversationId"
        // The signature covers the path the server receives, including a prefix in front of /v1.
        val path = url.toHttpUrlOrNull()?.encodedPath ?: return Attempt.Trouble
        val timestamp = (clock() / 1000).toString()
        val headers = mapOf(
            AutoReplyRelay.HEADER_TIMESTAMP to timestamp,
            AutoReplyRelay.HEADER_SIGNATURE to AutoReplyRelay.signature(secret, timestamp, path),
        )
        val response = try {
            transport.get(url, headers)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Attempt.Trouble
        }
        return when (response.code) {
            200 -> parse(response.body)?.let(Attempt::Ready) ?: Attempt.Unreadable
            404 -> Attempt.NotReady
            401, 403 -> Attempt.Refused
            429, null -> Attempt.Trouble
            else -> if (response.code >= 500) Attempt.Trouble else Attempt.GiveUp
        }
    }

    private fun parse(body: String?): RelayReply? {
        if (body.isNullOrBlank()) return null
        return try {
            val json = com.google.gson.JsonParser.parseString(body).asJsonObject
            fun text(name: String): String? {
                val element = json.get(name)?.takeUnless { it.isJsonNull } ?: return null
                val primitive = element.takeIf { it.isJsonPrimitive }?.asJsonPrimitive ?: return null
                if (!primitive.isString) return null
                return primitive.asString
            }
            RelayReply(
                conversationId = text("conversationId").orEmpty(),
                botId = text("botId").orEmpty(),
                botName = text("botName").orEmpty(),
                text = text("text").orEmpty(),
                audioBase64 = text("audioBase64"),
                audioMime = text("audioMime"),
                createdAt = text("createdAt"),
            )
        } catch (e: Exception) {
            null
        }
    }

    private sealed class Attempt {
        data class Ready(val reply: RelayReply) : Attempt()
        data object NotReady : Attempt()
        data object Refused : Attempt()
        data object Unreadable : Attempt()
        data object Trouble : Attempt()
        data object GiveUp : Attempt()
    }

    companion object {
        const val INTERVAL_MS = 2_000L
        const val TIMEOUT_MS = 60_000L
        const val MAX_ATTEMPTS = 30
        /** Same shape the reply relay accepts. */
        val CONVERSATION_ID = Regex("^[A-Za-z0-9_-]{8,64}$")
        const val MAX_BODY_BYTES = 128 * 1024

        fun isConversationId(value: String): Boolean = CONVERSATION_ID.matches(value)
    }
}

/** OkHttp GET. Redirects are off, so the signed host is the one that answers. */
class OkHttpRelayTransport(
    private val client: OkHttpClient = defaultClient(),
) : RelayTransport {
    override fun get(url: String, headers: Map<String, String>): RelayHttpResponse {
        val request = Request.Builder().url(url).get().apply {
            headers.forEach { (name, value) -> header(name, value) }
        }.build()
        return try {
            client.newCall(request).execute().use { response ->
                val body = if (response.code == 200) readLimited(response) else null
                RelayHttpResponse(response.code, body)
            }
        } catch (e: IOException) {
            RelayHttpResponse(null, null)
        }
    }

    private fun readLimited(response: okhttp3.Response): String? {
        val source = response.body.source()
        if (source.request(AutoReplyRelayClient.MAX_BODY_BYTES + 1L)) return null
        return source.readUtf8()
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
