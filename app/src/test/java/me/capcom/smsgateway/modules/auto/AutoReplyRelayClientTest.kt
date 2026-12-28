package me.capcom.smsgateway.modules.auto

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class AutoReplyRelayTest {
    @Test
    fun `the empty body hash is sha256 of nothing`() {
        val digest = MessageDigest.getInstance("SHA-256").digest(ByteArray(0))
            .joinToString("") { "%02x".format(it) }
        assertEquals(digest, AutoReplyRelay.EMPTY_SHA256)
    }

    @Test
    fun `signature matches the golden vector`() {
        val timestamp = "1700000000"
        val conversationId = "11111111-1111-1111-1111-111111111111"
        val path = "/v1/replies/$conversationId"
        val canonical = AutoReplyRelay.canonical(timestamp, path)
        assertEquals(
            "1700000000.GET./v1/replies/11111111-1111-1111-1111-111111111111." +
                    "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            canonical,
        )
        val expected = Mac.getInstance("HmacSHA256")
            .apply { init(SecretKeySpec("relay-secret".toByteArray(), "HmacSHA256")) }
            .doFinal(canonical.toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals("2f7f05e63f398555686d2c2f9cd0716019dfaf412657242e90bd0fe728472826", expected)
        assertEquals("sha256=$expected", AutoReplyRelay.signature("relay-secret", timestamp, path))
        val prefixed = "/relay/v1/replies/$conversationId"
        assertFalse(
            AutoReplyRelay.signature("relay-secret", timestamp, prefixed)
                == AutoReplyRelay.signature("relay-secret", timestamp, path)
        )
        assertFalse(AutoReplyRelay.signature("relay-secret", timestamp, path).contains("relay-secret"))
    }
}

class AutoReplyRelayClientTest {
    private var now = 1_700_000_000_000L
    private val calls = mutableListOf<Pair<String, Map<String, String>>>()
    private val script = ArrayDeque<RelayHttpResponse>()

    private val client = AutoReplyRelayClient(
        transport = RelayTransport { url, headers ->
            calls += url to headers
            script.removeFirst()
        },
        clock = { now },
        sleep = { ms -> now += ms },
    )

    private val conversationId = "11111111-1111-1111-1111-111111111111"

    private fun poll() = runBlocking {
        client.poll("https://example.com/reply-relay/", conversationId, "relay-secret") { true }
    }

    @Test
    fun `200 returns the reply and signs the empty get`() {
        script += RelayHttpResponse(
            200,
            """{"conversationId":"$conversationId","botId":"atlas","botName":"Atlas","text":"On my way.","createdAt":"2026-01-02T03:04:06Z"}""",
        )

        val result = poll() as RelayPollResult.Ready

        assertEquals("On my way.", result.reply.text)
        assertEquals("atlas", result.reply.botId)
        assertEquals(1, calls.size)
        assertEquals("https://example.com/reply-relay/v1/replies/$conversationId", calls[0].first)
        assertEquals("1700000000", calls[0].second[AutoReplyRelay.HEADER_TIMESTAMP])
        assertEquals(
            AutoReplyRelay.signature("relay-secret", "1700000000", "/reply-relay/v1/replies/$conversationId"),
            calls[0].second[AutoReplyRelay.HEADER_SIGNATURE],
        )
        assertFalse(calls[0].second.values.any { it.contains("relay-secret") })
    }

    @Test
    fun `404 keeps polling until the reply is ready`() {
        script += RelayHttpResponse(404, null)
        script += RelayHttpResponse(404, "")
        script += RelayHttpResponse(200, """{"text":"Ready","botId":"atlas","botName":"Atlas","conversationId":"$conversationId"}""")

        val result = poll() as RelayPollResult.Ready

        assertEquals("Ready", result.reply.text)
        assertEquals(3, calls.size)
        assertEquals(1_700_000_000_000L + 4_000L, now)
    }

    @Test
    fun `401 stops without another attempt`() {
        script += RelayHttpResponse(401, """{"error":"no"}""")
        val result = poll()
        assertEquals(RelayPollResult.Failed(RelayFailure.Refused), result)
        assertEquals(1, calls.size)
    }

    @Test
    fun `403 is refused and a 500 is tried again`() {
        script += RelayHttpResponse(403, null)
        assertEquals(RelayFailure.Refused, (poll() as RelayPollResult.Failed).failure)

        calls.clear()
        now = 1_700_000_000_000L
        script += RelayHttpResponse(500, null)
        script += RelayHttpResponse(200, """{"text":"Later","conversationId":"$conversationId","botId":"a","botName":"A"}""")
        assertEquals("Later", (poll() as RelayPollResult.Ready).reply.text)
        assertEquals(2, calls.size)
    }

    @Test
    fun `thirty misses time out`() {
        repeat(AutoReplyRelayClient.MAX_ATTEMPTS) { script += RelayHttpResponse(404, null) }
        val result = poll()
        assertEquals(RelayPollResult.Failed(RelayFailure.TimedOut), result)
        assertEquals(30, calls.size)
        assertTrue(now - 1_700_000_000_000L < AutoReplyRelayClient.TIMEOUT_MS)
    }

    @Test
    fun `a newer reply cancels the poll`() {
        script += RelayHttpResponse(404, null)
        script += RelayHttpResponse(200, """{"text":"too late","conversationId":"$conversationId","botId":"a","botName":"A"}""")
        var current = true
        val result = runBlocking {
            client.poll("https://example.com/reply-relay", conversationId, "relay-secret") {
                val allowed = current
                current = false
                allowed
            }
        }
        assertEquals(RelayPollResult.Cancelled, result)
        assertEquals(1, calls.size)
    }

    @Test
    fun `a root relay still signs the unprefixed path`() {
        script += RelayHttpResponse(200, """{"text":"Hi","conversationId":"$conversationId","botId":"a","botName":"A"}""")
        val result = runBlocking {
            client.poll("https://example.com/", conversationId, "relay-secret")
        }
        assertTrue(result is RelayPollResult.Ready)
        assertEquals(
            "sha256=2f7f05e63f398555686d2c2f9cd0716019dfaf412657242e90bd0fe728472826",
            calls.last().second[AutoReplyRelay.HEADER_SIGNATURE],
        )
    }

    @Test
    fun `a conversation id the relay would refuse is not requested`() {
        val result = runBlocking { client.poll("https://example.com", "short", "relay-secret") }
        assertEquals(RelayPollResult.Failed(RelayFailure.Failed), result)
        assertTrue(calls.isEmpty())
        assertFalse(AutoReplyRelayClient.isConversationId("has space"))
        assertTrue(AutoReplyRelayClient.isConversationId(conversationId))
    }

    @Test
    fun `network errors are retried and then fail`() {
        repeat(AutoReplyRelayClient.MAX_ATTEMPTS) { script += RelayHttpResponse(null, null) }
        val result = poll() as RelayPollResult.Failed
        assertEquals(RelayFailure.Failed, result.failure)
        assertEquals(AutoReplyRelayClient.MAX_ATTEMPTS, calls.size)
    }
}

class OkHttpRelayTransportTest {
    private val server = MockWebServer()

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.close()

    @Test
    fun `the signed get is what leaves the phone`() {
        val conversationId = "11111111-1111-1111-1111-111111111111"
        server.enqueue(
            MockResponse.Builder().code(200).body(
                """{"conversationId":"$conversationId","botId":"atlas","botName":"Atlas","text":"Hello"}"""
            ).build()
        )
        val client = AutoReplyRelayClient(
            transport = OkHttpRelayTransport(),
            clock = { 1_700_000_000_000L },
        )
        val result = runBlocking {
            client.poll(server.url("/relay").toString(), conversationId, "relay-secret")
        } as RelayPollResult.Ready

        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/relay/v1/replies/$conversationId", request.url.encodedPath)
        assertEquals("GET", request.method)
        assertEquals("1700000000", request.headers[AutoReplyRelay.HEADER_TIMESTAMP])
        assertEquals(
            AutoReplyRelay.signature("relay-secret", "1700000000", request.url.encodedPath),
            request.headers[AutoReplyRelay.HEADER_SIGNATURE],
        )
        assertEquals("Hello", result.reply.text)
        assertFalse(request.headers.toString().contains("relay-secret"))
    }
}
