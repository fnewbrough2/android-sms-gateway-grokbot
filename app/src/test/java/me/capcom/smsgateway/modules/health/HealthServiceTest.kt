package me.capcom.smsgateway.modules.health

import android.provider.Settings
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.modules.health.domain.Status
import me.capcom.smsgateway.modules.rcs.MessagesNotificationListener
import me.capcom.smsgateway.modules.rcs.RcsMonitor
import me.capcom.smsgateway.modules.rcs.RcsSettings
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDeliveryService
import me.capcom.smsgateway.testing.GatewayRule
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HealthServiceTest {
    @get:Rule
    val gateway = GatewayRule()

    private fun check() = runBlocking { gateway.get<HealthService>().healthCheck() }
    private fun check(name: String) = check().checks.getValue(name)

    /** AndroidX remembers the last value for the whole process, so later tests need it reset. */
    @Before
    @After
    fun revokeNotificationAccess() = setListeners("")

    private fun allowNotificationAccess() =
        setListeners(MessagesNotificationListener.component(gateway.context).flattenToString())

    private fun setListeners(value: String) {
        Settings.Secure.putString(gateway.context.contentResolver, "enabled_notification_listeners", value)
        MessagesNotificationListener.hasAccess(gateway.context)
    }

    @Test
    fun `without rcs a missing listener is no problem`() {
        listOf("rcs:notificationAccess", "rcs:listener").forEach {
            assertEquals(Status.PASS, check(it).status)
            assertEquals(0, check(it).observedValue)
        }
    }

    @Test
    fun `missing access and a listener that isn't bound come with a remedy`() {
        gateway.get<RcsSettings>().enabled = true

        val access = check("rcs:notificationAccess")
        assertEquals(Status.WARN, access.status)
        assertTrue("Allow restricted settings" in access.description)

        allowNotificationAccess()
        assertEquals(Status.PASS, check("rcs:notificationAccess").status)
        val listener = check("rcs:listener")
        assertEquals(Status.WARN, listener.status)
        assertTrue("Allow restricted settings" in listener.description)

        gateway.get<RcsMonitor>().isBound = true
        val bound = check("rcs:listener")
        assertEquals(Status.PASS, bound.status)
        assertEquals(1, bound.observedValue)
        assertFalse("Allow restricted settings" in bound.description)
    }

    @Test
    fun `the latest notification survives a restart and repeats of old ones`() {
        assertEquals(0, check("rcs:lastNotificationAt").observedValue)
        val monitor = gateway.get<RcsMonitor>()
        monitor.onNotification(2_000)
        monitor.onNotification(1_000)

        assertEquals(2_000, check("rcs:lastNotificationAt").observedValue)
        assertEquals(2_000L, gateway.get<RcsSettings>().lastNotificationAt)
    }

    private fun depth() = check().checks.filterKeys { it.startsWith("webhooks:") }
        .map { (name, check) -> Triple(name.removePrefix("webhooks:"), check.status, check.observedValue) }

    @Test
    fun `the queue shows what waits, what failed and what was given up`() = runBlocking {
        assertEquals(
            listOf("pending", "failed", "permanentlyFailed").map { Triple(it, Status.PASS, 0L) }, depth()
        )

        val deliveries = gateway.get<WebhookDeliveryService>()
        val down = gateway.addTarget("/down")
        val wrong = gateway.addTarget("/wrong")
        gateway.server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest) =
                MockResponse(code = if (request.url.encodedPath == "/down") 503 else 400)
        }
        repeat(3) { deliveries.queue(gateway.context, down.destination, "sms:received", "{}") }
        deliveries.queue(gateway.context, wrong.destination, "sms:received", "{}")
        deliveries.processDue()

        assertEquals(
            listOf(
                Triple("pending", Status.PASS, 2L),
                Triple("failed", Status.WARN, 1L),
                Triple("permanentlyFailed", Status.WARN, 1L),
            ),
            depth()
        )

        gateway.now += 2 * 60 * 60 * 1000
        assertEquals("only the last hour counts", 0L, check("webhooks:permanentlyFailed").observedValue)
    }
}
