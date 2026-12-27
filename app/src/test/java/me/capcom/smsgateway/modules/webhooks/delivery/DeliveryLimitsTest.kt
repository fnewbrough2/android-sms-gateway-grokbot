package me.capcom.smsgateway.modules.webhooks.delivery

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.data.AppDatabase
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.WebHooksService
import me.capcom.smsgateway.modules.webhooks.db.WebhookQueueRepository
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.modules.webhooks.payload.SmsEventPayload
import me.capcom.smsgateway.testing.GatewayRule
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Date
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The hourly limit and the collection time of a bot. */
@RunWith(RobolectricTestRunner::class)
class DeliveryLimitsTest {
    @get:Rule
    val gateway = GatewayRule()

    private val deliveries get() = gateway.get<WebhookDeliveryService>()
    private val hour = DeliveryBudget.WINDOW_MS

    private fun respond(vararg codes: Int) =
        codes.forEach { gateway.server.enqueue(MockResponse(code = it)) }

    private suspend fun receive(text: String, sender: String = "+15555550100") =
        gateway.get<WebHooksService>().queue(
            gateway.context,
            WebHookEvent.SmsReceived,
            SmsEventPayload.SmsReceived("id-${text.take(10)}", sender, null, null, text, Date(gateway.now)),
        )

    private fun RecordedRequest.json(): JsonObject = JsonParser.parseString(body!!.utf8()).asJsonObject
    private val JsonObject.eventName: String get() = get("event").asString
    private val JsonObject.texts: List<String>
        get() = getAsJsonObject("payload").run {
            getAsJsonArray("messages")?.map { it.asJsonObject["message"].asString }
                ?: listOf(get("message").asString)
        }

    private fun takeTexts() = gateway.takeRequest().json().texts

    private fun limited(perHour: Int, path: String = "/limited") =
        gateway.addTarget(path) { copy(maxDeliveriesPerHour = perHour) }

    private fun collecting(seconds: Int = 10, change: WebhookTarget.() -> WebhookTarget = { this }) =
        gateway.addTarget { copy(coalesceWindowSeconds = seconds).change() }

    @Test
    fun `a bot over its limit waits until the oldest request is an hour old`() = runBlocking {
        limited(2)
        respond(200, 200, 200, 200)
        receive("one")
        deliveries.processDue()
        val first = gateway.now
        gateway.now += 60_000
        receive("two")
        receive("three")
        receive("four")

        assertEquals(first + hour, deliveries.processDue())
        assertEquals(2, gateway.server.requestCount)

        gateway.now = first + hour - 1
        receive("five")
        assertEquals("a new message waits too", first + hour, deliveries.processDue())
        assertEquals(2, gateway.server.requestCount)

        gateway.now = first + hour
        assertEquals("only one more is allowed", first + hour + 60_000, deliveries.processDue())
        assertEquals(listOf("one", "two", "three"), List(3) { takeTexts().single() })
    }

    @Test
    fun `another bot is not held up`() = runBlocking {
        val limited = limited(1)
        val free = gateway.addTarget("/free")
        respond(200, 200, 200, 200)
        repeat(3) {
            deliveries.queue(gateway.context, limited.destination, "sms:received", "{}")
            deliveries.queue(gateway.context, free.destination, "sms:received", "{}")
        }

        deliveries.processDue()

        val paths = List(4) { gateway.takeRequest().url.encodedPath }
        assertEquals(mapOf("/limited" to 1, "/free" to 3), paths.groupingBy { it }.eachCount())
    }

    @Test
    fun `the limit survives a restart`() = runBlocking {
        limited(1)
        respond(200, 200)
        receive("one")
        deliveries.processDue()
        receive("two")

        val fresh = DeliveryBudget(gateway.get())
        val id = gateway.get<WebhookTargetsService>().getAll().single().id
        assertEquals(gateway.now + hour, fresh.blockedUntil(id, 1))
        assertNull(fresh.blockedUntil(id, 2))
        assertNull("0 is no limit", fresh.blockedUntil(id, 0))
    }

    @Test
    fun `retries and test pings count, and a ping is never held back`() = runBlocking {
        val bot = limited(2)
        respond(500, 200, 200)
        receive("one")
        deliveries.processDue()
        gateway.get<WebhookTargetsService>().sendTestPing(bot)

        gateway.now += 5_000
        assertEquals(gateway.now - 5_000 + hour, deliveries.processDue())
        assertEquals(2, gateway.server.requestCount)
        assertEquals(200, gateway.get<WebhookTargetsService>().sendTestPing(bot).httpCode)
    }

    @Test
    fun `a clock that was set back doesn't block a bot for longer than an hour`() = runBlocking {
        limited(1)
        respond(200, 200)
        receive("one")
        deliveries.processDue()

        gateway.now -= 30 * hour
        receive("two")
        deliveries.processDue()

        assertEquals(2, gateway.server.requestCount)
    }

    @Test
    fun `by default every message is its own event`() = runBlocking {
        gateway.addTarget()
        respond(200, 200)
        receive("one")
        receive("two")
        deliveries.processDue()

        repeat(2) { assertEquals("sms:received", gateway.takeRequest().json().eventName) }
    }

    @Test
    fun `messages within the collection time arrive as one signed batch`() = runBlocking {
        val bot = collecting(10)
        respond(200)
        receive("one")
        gateway.now += 4_000
        receive("two", "+15555550101")
        gateway.now += 4_000
        receive("three")

        assertEquals("nothing is sent yet", gateway.now + 2_000, deliveries.processDue())
        assertEquals(0, gateway.server.requestCount)

        gateway.now += 2_000
        assertNull(deliveries.processDue())

        assertEquals(1, gateway.server.requestCount)
        val request = gateway.takeRequest()
        val batch = request.json()
        assertEquals("sms:batch:received", batch.eventName)
        assertEquals(bot.id, batch["webhookId"].asString)
        assertEquals(listOf("one", "two", "three"), batch.texts)
        val mac = Mac.getInstance("HmacSHA256")
            .apply { init(SecretKeySpec(GatewayRule.SECRET.toByteArray(), "HmacSHA256")) }
            .doFinal(request.body!!.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("sha256=$mac", request.headers["X-Hub-Signature-256"])
    }

    @Test
    fun `a single message stays the event it was`() = runBlocking {
        collecting(10)
        respond(200)
        receive("one")
        gateway.now += 10_000
        deliveries.processDue()

        assertEquals("sms:received", gateway.takeRequest().json().eventName)
    }

    @Test
    fun `a batch that failed is sent again unchanged, and newer messages don't join it`() = runBlocking {
        collecting(1)
        respond(503, 200, 200)
        receive("one")
        receive("two")
        gateway.now += 1_000
        deliveries.processDue()
        receive("three")
        receive("four")
        gateway.now += 60_000
        deliveries.processDue()

        val requests = List(3) { gateway.takeRequest() }
        val retry = requests.drop(1).single { it.json().texts == listOf("one", "two") }
        val next = requests.drop(1).single { it !== retry }
        assertEquals(requests[0].headers["X-SMSGate-Delivery"], retry.headers["X-SMSGate-Delivery"])
        assertEquals(requests[0].body, retry.body)
        assertEquals(listOf("three", "four"), next.json().texts)
        assertNotEquals(retry.headers["X-SMSGate-Delivery"], next.headers["X-SMSGate-Delivery"])
    }

    @Test
    fun `a message that may have arrived is sent again by itself`() = runBlocking {
        collecting(1)
        respond(503, 200, 200)
        receive("one")
        gateway.now += 1_000
        deliveries.processDue()
        val repository = gateway.get<WebhookQueueRepository>()
        receive("two")
        val killed = repository.getUnsentMessages(gateway.get<WebhookTargetsService>().getAll().single().id).single()
        repository.startProcessing(killed.id)
        receive("three")
        gateway.now += 60_000
        respond(200)
        deliveries.processDue()

        assertEquals(4, gateway.server.requestCount)
        repeat(4) { assertEquals("sms:received", gateway.takeRequest().json().eventName) }
    }

    @Test
    fun `a batch keeps to the largest request of the bot`() = runBlocking {
        collecting(1) { copy(maxBodyBytes = 16 * 1024) }
        repeat(6) { respond(200) }
        repeat(6) { receive("$it" + "é".repeat(3_000)) }
        gateway.now += 1_000
        deliveries.processDue()

        val requests = List(gateway.server.requestCount) { gateway.takeRequest() }
        requests.forEach { assertEquals(true, it.body!!.size <= 16 * 1024) }
        assertEquals(listOf(2, 2, 2), requests.map { it.json().texts.size })
        assertEquals(listOf("0", "1", "2", "3", "4", "5"), requests.flatMap { it.json().texts }.map { it.take(1) })
    }

    @Test
    fun `a bot that waits for its limit gets everything in one request`() = runBlocking {
        collecting(1) { copy(maxDeliveriesPerHour = 1) }
        respond(200, 200)
        receive("one")
        gateway.now += 1_000
        deliveries.processDue()
        repeat(5) {
            receive("later $it")
            gateway.now += 60_000
            deliveries.processDue()
        }
        assertEquals(1, gateway.server.requestCount)

        gateway.now += hour
        deliveries.processDue()

        takeTexts()
        assertEquals(List(5) { "later $it" }, takeTexts())
    }

    @Test
    fun `the messages of a batch leave nothing behind`() = runBlocking {
        collecting(1)
        respond(200)
        receive("one")
        receive("two")
        gateway.now += 1_000
        deliveries.processDue()

        val events = gateway.get<AppDatabase>().openHelper.readableDatabase
            .query("SELECT event FROM webhook_queue").use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
        assertEquals(listOf("sms:batch:received"), events)
        val files = File(gateway.context.filesDir, "webhook_payloads").list()
        assertEquals("the texts are deleted", emptyList<String>(), files!!.toList())
    }

    @Test
    fun `an event that can't be read ends the batch`() {
        fun body(text: String) = """{"id":"$text","event":"sms:received","payload":{"message":"$text"}}"""
        assertEquals(2, SmsBatch.merge(listOf(body("a"), body("b"), "broken", body("c")), 10_000)?.count)
        assertNull(SmsBatch.merge(listOf("broken", body("a"), body("b")), 10_000))
        assertNull(SmsBatch.merge(listOf(body("a")), 10_000))
        assertNull(SmsBatch.merge(emptyList(), 10_000))
        assertNull(SmsBatch.merge(listOf(body("a"), body("b")), 100))
    }
}
