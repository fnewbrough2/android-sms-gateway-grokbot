package me.capcom.smsgateway.modules.webhooks.delivery

import androidx.work.WorkManager
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.data.AppDatabase
import me.capcom.smsgateway.domain.EntitySource
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.WebHooksService
import me.capcom.smsgateway.modules.webhooks.WebhooksSettings
import me.capcom.smsgateway.modules.webhooks.db.WebhookQueueDao
import me.capcom.smsgateway.modules.webhooks.db.WebhookQueueEntity
import me.capcom.smsgateway.modules.webhooks.db.WebhookQueueRepository
import me.capcom.smsgateway.modules.webhooks.db.WebhookStatus
import me.capcom.smsgateway.modules.webhooks.domain.WebHookDTO
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.modules.webhooks.workers.WebhookQueueProcessorWorker
import me.capcom.smsgateway.testing.GatewayRule
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
class WebhookDeliveryServiceTest {
    @get:Rule
    val gateway = GatewayRule()

    private val deliveries get() = gateway.get<WebhookDeliveryService>()
    private val repository get() = gateway.get<WebhookQueueRepository>()
    private val json = """{"message":"café 👋 it's"}"""

    private suspend fun enqueue(destination: WebhookDestination, body: String = json) {
        deliveries.queue(gateway.context, destination, "sms:received", body)
    }

    private suspend fun log(): List<WebhookQueueEntity> =
        gateway.get<AppDatabase>().openHelper.readableDatabase
            .query("SELECT id FROM webhook_queue ORDER BY created_at, id").use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            .map { gateway.get<WebhookQueueDao>().getById(it) }

    private fun respond(vararg codes: Int) =
        codes.forEach { gateway.server.enqueue(MockResponse(code = it)) }

    private fun signature(secret: String, body: ByteArray) = "sha256=" + Mac.getInstance("HmacSHA256")
        .apply { init(SecretKeySpec(secret.toByteArray(), "HmacSHA256")) }
        .doFinal(body).joinToString("") { "%02x".format(it) }

    @Test
    fun `a queued event is signed, sent and logged`() = runBlocking {
        val target = gateway.addTarget()
        respond(200)

        enqueue(target.destination)
        assertNull(deliveries.processDue())

        val request = gateway.takeRequest()
        val body = request.body!!.toByteArray()
        assertEquals(json, String(body))
        assertEquals(signature(GatewayRule.SECRET, body), request.headers["X-Hub-Signature-256"])

        val entry = log().single()
        assertEquals(WebhookStatus.COMPLETED, entry.status)
        assertEquals(200, entry.httpCode)
        assertEquals("/bot", entry.targetName)
        assertEquals("sms:received", entry.event)
        assertEquals(gateway.now, entry.lastAttemptAt)
        assertNotNull(entry.latencyMs)
        assertNull(entry.lastError)
    }

    @Test
    fun `a failed delivery is retried with backoff until it works`() = runBlocking {
        enqueue(gateway.addTarget().destination)
        respond(500, 503, 200)

        assertEquals(gateway.now + 5_000, deliveries.processDue())
        log().single().let {
            assertEquals(WebhookStatus.FAILED, it.status)
            assertEquals(500, it.httpCode)
            assertEquals("HTTP 500", it.lastError)
        }

        gateway.now += 4_999
        deliveries.processDue()
        assertEquals(1, gateway.server.requestCount)

        gateway.now += 1
        assertEquals(gateway.now + 10_000, deliveries.processDue())

        gateway.now += 10_000
        assertNull(deliveries.processDue())
        assertEquals(WebhookStatus.COMPLETED, log().single().status)

        val ids = List(3) { gateway.takeRequest().headers["X-SMSGate-Delivery"] }
        assertEquals("every attempt has the same delivery id", 1, ids.distinct().size)
    }

    @Test
    fun `retry-after postpones the next attempt`() = runBlocking {
        enqueue(gateway.addTarget().destination)
        gateway.server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "600").build())

        assertEquals(gateway.now + 600_000, deliveries.processDue())
    }

    @Test
    fun `backoff doubles up to six hours`() {
        assertEquals(5_000L, WebhookQueueRepository.backoffDelayMs(1))
        assertEquals(40_000L, WebhookQueueRepository.backoffDelayMs(4))
        assertEquals(6 * 60 * 60 * 1000L, WebhookQueueRepository.backoffDelayMs(15))
        assertEquals(6 * 60 * 60 * 1000L, WebhookQueueRepository.backoffDelayMs(1000))
    }

    @Test
    fun `a rejected request is given up and can be retried by hand`() = runBlocking {
        enqueue(gateway.addTarget().destination)
        respond(400, 200)

        assertNull(deliveries.processDue())
        val failed = log().single()
        assertEquals(WebhookStatus.PERMANENTLY_FAILED, failed.status)

        assertTrue(deliveries.retry(gateway.context, failed.id))
        assertNull(deliveries.processDue())

        assertEquals(WebhookStatus.COMPLETED, log().single().status)
        assertFalse("a delivered event can't be sent again", deliveries.retry(gateway.context, failed.id))
    }

    @Test
    fun `retries stop at the limit and retry all starts over`() = runBlocking {
        gateway.get<WebhooksSettings>().import(mapOf("retry_count" to 2))
        enqueue(gateway.addTarget().destination)
        respond(500, 500, 500, 200)

        repeat(3) {
            deliveries.processDue()
            gateway.now += 60_000
        }
        assertEquals(WebhookStatus.PERMANENTLY_FAILED, log().single().status)

        assertEquals(1, deliveries.retryAllFailed(gateway.context))
        deliveries.processDue()
        assertEquals(WebhookStatus.COMPLETED, log().single().status)
    }

    @Test
    fun `a wrong secret fixed on the phone applies to queued events`() = runBlocking {
        val target = gateway.addTarget(secret = "wrong_key")
        enqueue(target.destination)
        respond(401, 200)
        deliveries.processDue()

        gateway.get<WebhookTargetsService>()
            .save(target.copy(authMode = WebhookAuthMode.BEARER), "right_key")
        gateway.now += 5_000
        deliveries.processDue()

        gateway.takeRequest()
        assertEquals("Bearer right_key", gateway.takeRequest().headers["Authorization"])
    }

    @Test
    fun `an unreachable bot doesn't hold up the others`() = runBlocking {
        val dead = gateway.addTarget("/dead") { copy(url = "http://127.0.0.1:1/dead") }
        val alive = gateway.addTarget("/alive")
        repeat(3) { enqueue(dead.destination) }
        enqueue(alive.destination)
        respond(200)

        assertNotNull(deliveries.processDue())

        assertEquals("/alive", gateway.takeRequest().url.encodedPath)
        val attempted = log().filter { it.targetId == dead.id && it.lastAttemptAt != null }
        assertEquals("the rest waits after the first failure", 1, attempted.size)
        assertEquals("connection errors have no status", null, attempted.single().httpCode)
    }

    private suspend fun attemptsAt(target: WebhookTarget) =
        log().count { it.targetId == target.id && it.lastAttemptAt != null }

    @Test
    fun `a bot that fails or asks to wait gets one request, not its whole backlog`() = runBlocking {
        listOf(429, 500, 503).forEach { code ->
            val target = gateway.addTarget("/$code")
            repeat(30) { enqueue(target.destination) }
            gateway.server.enqueue(
                MockResponse.Builder().code(code).addHeader("Retry-After", "600").build()
            )

            assertEquals(gateway.now + 600_000, deliveries.processDue())
            assertEquals(1, attemptsAt(target))

            enqueue(target.destination)
            deliveries.processDue()
            assertEquals("a new event waits as well", 1, attemptsAt(target))
        }
        assertEquals(3, gateway.server.requestCount)
    }

    @Test
    fun `sending again by hand doesn't wait for the pause`() = runBlocking {
        val target = gateway.addTarget()
        enqueue(target.destination)
        gateway.server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "600").build())
        deliveries.processDue()
        respond(200)

        assertTrue(deliveries.retry(gateway.context, log().single().id))
        deliveries.processDue()

        assertEquals(WebhookStatus.COMPLETED, log().single().status)
    }

    @Test
    fun `a bot that stays down is asked less and less`() = runBlocking {
        val target = gateway.addTarget()
        repeat(3) { enqueue(target.destination) }
        respond(500, 500, 500)

        val delays = List(3) {
            val next = deliveries.processDue()!!
            (next - gateway.now).also { gateway.now = next }
        }

        assertEquals(listOf(5_000L, 10_000L, 20_000L), delays)
        assertEquals("a different event each time", 3, attemptsAt(target))
    }

    @Test
    fun `an event the bot can't handle doesn't block the others`() = runBlocking {
        val target = gateway.addTarget()
        gateway.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse(code = if (request.body!!.utf8().contains("poison")) 500 else 200)
        }
        enqueue(target.destination, """{"message":"poison"}""")
        repeat(3) { enqueue(target.destination) }

        deliveries.processDue()
        gateway.now += 5_000
        deliveries.processDue()

        assertEquals(3, log().count { it.status == WebhookStatus.COMPLETED })
    }

    @Test
    fun `a slow bot doesn't hold up an event that arrives in the meantime`() = runBlocking {
        val slow = gateway.addTarget("/slow")
        val fast = gateway.addTarget("/fast")
        val fastArrived = CountDownLatch(1)
        gateway.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.url.encodedPath == "/fast") {
                    fastArrived.countDown()
                } else {
                    runBlocking { enqueue(fast.destination) }
                    if (!fastArrived.await(10, TimeUnit.SECONDS)) return MockResponse(code = 400)
                }
                return MockResponse(code = 200)
            }
        }
        enqueue(slow.destination)

        deliveries.processDue()

        assertTrue(log().all { it.status == WebhookStatus.COMPLETED })
    }

    private fun currentWork() = WorkManager.getInstance(gateway.context)
        .getWorkInfosForUniqueWork(WebhookQueueProcessorWorker.WORK_NAME).get().single()

    @Test
    fun `a burst doesn't cancel the work that is sending it`() = runBlocking {
        val target = gateway.addTarget()
        deliveries.start(gateway.context)
        val work = currentWork().id
        gateway.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.exchangeIndex < 3) runBlocking {
                    enqueue(target.destination)
                    deliveries.start(gateway.context)
                }
                return MockResponse(code = 200)
            }
        }
        enqueue(target.destination)

        deliveries.processDue()

        assertEquals(work, currentWork().id)
        assertEquals(4, log().count { it.status == WebhookStatus.COMPLETED })

        deliveries.start(gateway.context)
        assertNotEquals("work that may be ending isn't relied on", work, currentWork().id)
    }

    @Test
    fun `jitter only makes a delay longer`() = runBlocking {
        gateway.jitter = { it / 10 }
        enqueue(gateway.addTarget().destination)
        gateway.server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "60").build())

        assertEquals(gateway.now + 66_000, deliveries.processDue())
    }

    @Test
    fun `events for a deleted or switched off bot are not sent`() = runBlocking {
        val targets = gateway.get<WebhookTargetsService>()
        val deleted = gateway.addTarget("/deleted")
        val off = gateway.addTarget("/off")
        enqueue(deleted.destination)
        enqueue(off.destination)
        targets.delete(deleted.id)
        targets.setEnabled(off.id, false)

        assertNull(deliveries.processDue())

        assertEquals(0, gateway.server.requestCount)
        assertTrue(log().all { it.status == WebhookStatus.PERMANENTLY_FAILED })
    }

    @Test
    fun `a delivery interrupted by a crash is sent again`() = runBlocking {
        enqueue(gateway.addTarget().destination)
        repository.startProcessing(log().single().id)
        respond(200)

        deliveries.processDue()

        assertEquals(WebhookStatus.COMPLETED, log().single().status)
        assertNull(log().single().lastError)
    }

    @Test
    fun `a test ping is a real signed request that is logged and never retried`() = runBlocking {
        val target = gateway.addTarget()
        respond(403)

        val result = gateway.get<WebhookTargetsService>().sendTestPing(target)

        assertEquals(403, result.httpCode)
        val request = gateway.takeRequest()
        val body = request.body!!.toByteArray()
        assertEquals("POST", request.method)
        assertEquals(signature(GatewayRule.SECRET, body), request.headers["X-Hub-Signature-256"])
        assertTrue(String(body).contains("\"event\":\"system:ping\""))

        val entry = log().single()
        assertEquals("system:ping", entry.event)
        assertEquals(403, entry.httpCode)
        assertEquals(WebhookStatus.PERMANENTLY_FAILED, entry.status)
        assertEquals("there is no payload to send again", 0, deliveries.retryAllFailed(gateway.context))
        assertFalse(deliveries.retry(gateway.context, entry.id))
    }

    @Test
    fun `a registered webhook uses its own auth mode and secret`() = runBlocking {
        val webhooks = gateway.get<WebHooksService>()
        val webhook = webhooks.replace(
            EntitySource.Cloud,
            WebHookDTO(
                id = "w1",
                deviceId = null,
                url = gateway.url("/registered"),
                event = WebHookEvent.SmsReceived,
                source = EntitySource.Cloud,
                authMode = WebhookAuthMode.BEARER,
                secret = "own_key",
            )
        )
        assertNull("secrets are write-only", webhook.secret)

        enqueue(WebhookDestination(null, "w1", null, webhook.url))
        respond(200, 200)
        deliveries.processDue()
        assertEquals("Bearer own_key", gateway.takeRequest().headers["Authorization"])

        gateway.get<WebhooksSettings>().defaultSecret = "default_key"
        webhooks.setAuth("w1", null, "")
        enqueue(WebhookDestination(null, "w1", null, webhook.url))
        deliveries.processDue()
        val request = gateway.takeRequest()
        assertEquals(
            signature("default_key", request.body!!.toByteArray()),
            request.headers["X-Hub-Signature-256"]
        )
    }

    @Test
    fun `a default signing secret is never sent as a bearer token`() = runBlocking {
        gateway.get<WebhooksSettings>().defaultSecret = "signing_only"
        gateway.get<WebHooksService>().replace(
            EntitySource.Cloud,
            WebHookDTO("w1", null, gateway.url("/w"), WebHookEvent.SmsReceived, EntitySource.Cloud, WebhookAuthMode.BEARER)
        )
        enqueue(WebhookDestination(null, "w1", null, gateway.url("/w")))

        deliveries.processDue()

        assertEquals(0, gateway.server.requestCount)
        assertEquals(WebhookCredentials.NO_SECRET, log().single().lastError)
    }

    @Test
    fun `secrets are not in the database, the settings or the logs`() = runBlocking {
        enqueue(gateway.addTarget(secret = "whk_topsecret").destination)
        gateway.server.enqueue(MockResponse(code = 401, body = "bad whk_topsecret"))
        deliveries.processDue()

        val logs = gateway.get<LogsService>().select()
        assertTrue(logs.isNotEmpty())
        assertFalse(logs.toString().contains("whk_topsecret"))

        val files = gateway.context.dataDir.walk().filter { it.isFile }.toList()
        assertTrue(files.any { it.name == "gateway" })
        files.forEach {
            assertFalse(it.path, it.readText(Charsets.ISO_8859_1).contains("whk_topsecret"))
        }
    }

    @Test
    fun `an upstream signing key is moved into the encrypted store`() {
        val storage = me.capcom.smsgateway.modules.settings.PreferencesStorage(
            gateway.context.getSharedPreferences("old", 0), "webhooks"
        )
        storage.set("signing_key", "upstream_key")
        val settings = WebhooksSettings(storage, gateway.get())

        assertEquals("upstream_key", settings.defaultSecret)
        assertEquals("upstream_key", settings.defaultSecret)
        assertFalse(gateway.context.getSharedPreferences("old", 0).all.toString().contains("upstream_key"))
    }
}
