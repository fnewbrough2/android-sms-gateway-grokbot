package me.capcom.smsgateway.helpers

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class SSEManagerTest {
    private val server = MockWebServer()
    private val connected = LinkedBlockingQueue<Unit>()
    private val events = LinkedBlockingQueue<String>()
    private val retries = LinkedBlockingQueue<Long>()
    private val refused = LinkedBlockingQueue<Int>()

    @Volatile
    private var token: String? = "first"

    @Volatile
    private var now = 0L
    private lateinit var manager: SSEManager

    @Before
    fun start() {
        server.start()
        manager = SSEManager(server.url("/events").toString(), { token }, { now }).apply {
            onConnected = { connected.add(Unit) }
            onEvent = { _, data -> events.add(data) }
            onRetryScheduled = { retries.add(it) }
            onRefused = { refused.add(it) }
        }
    }

    @After
    fun stop() {
        manager.disconnect()
        server.close()
    }

    private fun <T> LinkedBlockingQueue<T>.next(): T =
        requireNotNull(poll(5, TimeUnit.SECONDS)) { "Nothing happened" }

    private fun answer(status: Int) = server.enqueue(MockResponse(code = status))

    /** One event, then the connection stays open. */
    private fun answerWithStream(data: String) = server.enqueue(
        MockResponse.Builder()
            .setHeader("Content-Type", "text/event-stream")
            .body("data: $data\n\n" + ": keepalive\n\n".repeat(20))
            .throttleBody(20, 1, TimeUnit.SECONDS)
            .build()
    )

    private fun assertNoRequest() = assertNull(server.takeRequest(300, TimeUnit.MILLISECONDS))

    @Test
    fun `a refused token waits longer every time and is reported once`() {
        answer(401)
        manager.connect()
        assertTrue(retries.next() in 300_000L..360_000L)
        assertEquals(401, refused.next())

        answer(403)
        manager.connect()
        assertTrue(retries.next() in 600_000L..720_000L)
        assertTrue(refused.isEmpty())
    }

    @Test
    fun `the network coming back doesn't hurry a refused token`() {
        answer(401)
        manager.connect()
        retries.next()
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))

        manager.retryNow()
        assertNoRequest()
    }

    @Test
    fun `a new token is used at once`() {
        answer(401)
        manager.connect()
        retries.next()
        server.takeRequest()

        token = "second"
        answerWithStream("hello")
        manager.connect()

        assertEquals("hello", events.next())
        assertEquals("Bearer second", server.takeRequest().headers["Authorization"])
    }

    @Test
    fun `an outage is retried soon and at once when the network is back`() {
        answer(503)
        manager.connect()
        assertTrue(retries.next() in 5_000L..6_000L)
        server.takeRequest()

        answerWithStream("back")
        manager.retryNow()
        assertEquals("back", events.next())

        manager.retryNow()
        server.takeRequest()
        assertNoRequest()
    }

    @Test
    fun `a stream that went quiet during sleep is replaced`() {
        answerWithStream("one")
        manager.connect()
        assertEquals("one", events.next())
        server.takeRequest()

        manager.reconnectIfSilent()
        assertNoRequest()

        answerWithStream("two")
        now += 60_000
        manager.reconnectIfSilent()
        assertEquals("two", events.next())
        assertTrue(retries.isEmpty())
    }

    @Test
    fun `no retry after a disconnect`() {
        answer(503)
        manager.connect()
        retries.next()
        server.takeRequest()
        manager.disconnect()

        manager.retryNow()
        manager.reconnectIfSilent()
        assertNoRequest()
    }

    @Test
    fun `the delay doubles up to a limit`() {
        fun delay(attempt: Int, random: Double = 0.0) = SSEManager.retryDelay(attempt, 5, 300, random)
        assertEquals(listOf(5L, 10L, 20L), (1..3).map { delay(it) })
        assertEquals(300L, delay(7))
        assertEquals(300L, delay(1000))
        assertEquals(360L, delay(1000, 1.0))
    }
}
