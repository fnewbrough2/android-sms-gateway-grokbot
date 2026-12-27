package me.capcom.smsgateway.modules.webhooks.delivery

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class WebhookSenderTest {
    private val server = MockWebServer()
    private val sender = WebhookSender()

    /** Characters of one to four UTF-8 bytes, and those that JSON writers like to escape. */
    private val body = """{"message":"Atlas: café – 你好 👋🏽 <b>it's</b> & \"ok\"\n"}""".toByteArray()

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.close()

    private fun send(mode: WebhookAuthMode, path: String = "/hook"): DeliveryResult =
        sender.send(WebhookRequest(server.url(path).toString(), mode, SECRET, body, "delivery-1"))

    private fun received(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS)!!

    /** Computed here on its own, the way a receiver does it. */
    private fun hmac(bytes: ByteArray): String = Mac.getInstance("HmacSHA256")
        .apply { init(SecretKeySpec(SECRET.toByteArray(), "HmacSHA256")) }
        .doFinal(bytes)
        .joinToString("") { "%02x".format(it) }

    @Test
    fun `hmac covers the exact bytes on the wire`() {
        server.enqueue(MockResponse(code = 200))

        val result = send(WebhookAuthMode.GROKBOT_HMAC)

        val request = received()
        val wireBytes = request.body!!.toByteArray()
        assertTrue(result.isSuccess)
        assertArrayEquals(body, wireBytes)
        assertEquals("sha256=" + hmac(wireBytes), request.headers["X-Hub-Signature-256"])
        assertEquals(wireBytes.size.toString(), request.headers["Content-Length"])
        assertEquals("application/json; charset=utf-8", request.headers["Content-Type"])
        assertEquals("delivery-1", request.headers["X-SMSGate-Delivery"])
        assertNull(request.headers["Content-Encoding"])
        assertNull(request.headers["Authorization"])
        assertFalse(request.headers.toString().contains(SECRET))
    }

    private fun answer(body: String, type: String? = "application/json", code: Int = 200, reads: Boolean = true): String? {
        val response = MockResponse.Builder().code(code).body(body)
        if (type != null) response.addHeader("Content-Type", type)
        server.enqueue(response.build())
        val result = sender.send(
            WebhookRequest(
                server.url("/hook").toString(), WebhookAuthMode.GROKBOT_HMAC, SECRET, this.body, "delivery-1", reads
            )
        )
        assertEquals(code in 200..299, result.isSuccess)
        return result.responseBody
    }

    @Test
    fun `a json answer is only read when it is wanted`() {
        val reply = """{"reply":"Hi 👋"}"""
        assertEquals(reply, answer(reply))
        assertEquals(reply, answer(reply, "application/vnd.example+json; charset=utf-8", 202))
        assertEquals(reply, answer(reply, type = null))

        assertNull(answer(reply, reads = false))
        assertNull(answer(reply, "text/html"))
        assertNull(answer("", type = null))
        assertNull(answer(reply, code = 400))
        assertNull(answer(reply, code = 500))
    }

    @Test
    fun `an answer over the limit is ignored as a whole`() {
        val limit = WebhookSender.MAX_RESPONSE_BYTES
        assertEquals(limit, answer("a".repeat(limit))!!.length)
        assertNull(answer("a".repeat(limit + 1)))
    }

    @Test
    fun `an answer that breaks off doesn't make a delivered event fail`() {
        server.enqueue(
            MockResponse.Builder().code(200).body("""{"reply":"Hi"}""")
                .onResponseBody(SocketEffect.ShutdownConnection).build()
        )
        val result = sender.send(
            WebhookRequest(
                server.url("/hook").toString(), WebhookAuthMode.GROKBOT_HMAC, SECRET, body, "delivery-1", true
            )
        )
        assertTrue(result.isSuccess)
        assertNull(result.responseBody)
    }

    @Test
    fun `bearer sends the token with the same bytes`() {
        server.enqueue(MockResponse(code = 200))

        send(WebhookAuthMode.BEARER)

        val request = received()
        assertArrayEquals(body, request.body!!.toByteArray())
        assertEquals("Bearer $SECRET", request.headers["Authorization"])
        assertNull(request.headers["X-Hub-Signature-256"])
        assertNull(request.headers["X-Signature"])
    }

    @Test
    fun `legacy signature covers the bytes on the wire and the timestamp`() {
        server.enqueue(MockResponse(code = 200))

        send(WebhookAuthMode.LEGACY_SMSGATE)

        val request = received()
        val timestamp = request.headers["X-Timestamp"]!!
        assertEquals(
            hmac(request.body!!.toByteArray() + timestamp.toByteArray()),
            request.headers["X-Signature"]
        )
        assertNull(request.headers["X-Hub-Signature-256"])
    }

    @Test
    fun `result has the status code and latency`() {
        server.enqueue(MockResponse(code = 202))
        val times = ArrayDeque(listOf(1_000_000L, 251_000_000L))

        val result = WebhookSender(nanoTime = { times.removeFirst() }).send(
            WebhookRequest(server.url("/").toString(), WebhookAuthMode.BEARER, SECRET, body, "1")
        )

        assertEquals(202, result.httpCode)
        assertEquals(250L, result.latencyMs)
        assertNull(result.error)
    }

    @Test
    fun `only errors that can go away are retried`() {
        mapOf(
            400 to false, 401 to true, 403 to true, 404 to true, 410 to false, 413 to false,
            429 to true, 500 to true, 503 to true,
        ).forEach { (code, retryable) ->
            server.enqueue(MockResponse(code = code, body = "nope"))
            val result = send(WebhookAuthMode.GROKBOT_HMAC)
            assertFalse(result.isSuccess)
            assertEquals(code, result.httpCode)
            assertEquals("HTTP $code: nope", result.error)
            assertEquals("HTTP $code", retryable, result.retryable)
        }
    }

    @Test
    fun `redirects are reported and not followed`() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/elsewhere").build())

        assertEquals(302, send(WebhookAuthMode.BEARER).httpCode)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a secret echoed by the receiver doesn't reach the log`() {
        server.enqueue(MockResponse(code = 401, body = "invalid token $SECRET"))

        assertEquals("HTTP 401: invalid token ***", send(WebhookAuthMode.BEARER).error)
    }

    @Test
    fun `no response is retryable and hides the query`() {
        val url = server.url("/hook?token=hidden").toString()
        server.close()

        val result =
            sender.send(WebhookRequest(url, WebhookAuthMode.BEARER, SECRET, body, "1"))

        assertNull(result.httpCode)
        assertTrue(result.retryable)
        assertFalse(result.error!!.contains("hidden"))
        assertFalse(result.error!!.contains(SECRET))
    }

    @Test
    fun `retry-after is read as seconds or as a date`() {
        val now = ZonedDateTime.of(2026, 12, 22, 10, 0, 0, 0, ZoneOffset.UTC)

        assertEquals(120_000L, WebhookSender.parseRetryAfter("120", now))
        assertEquals(
            60_000L,
            WebhookSender.parseRetryAfter("Tue, 22 Dec 2026 10:01:00 GMT", now)
        )
        assertEquals(0L, WebhookSender.parseRetryAfter("Tue, 22 Dec 2026 09:00:00 GMT", now))
        assertNull(WebhookSender.parseRetryAfter("soon", now))
        assertNull(WebhookSender.parseRetryAfter(null, now))
    }

    companion object {
        private const val SECRET = "whk_7f3a9c"
    }
}
