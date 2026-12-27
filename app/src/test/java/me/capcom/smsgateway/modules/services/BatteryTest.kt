package me.capcom.smsgateway.modules.services

import android.app.AlarmManager
import android.app.Service
import android.content.Context
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestWorkerBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import me.capcom.smsgateway.helpers.ShortWakeLock
import me.capcom.smsgateway.helpers.WakeUpTimer
import me.capcom.smsgateway.modules.events.EventBus
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.gateway.services.SSEForegroundService
import me.capcom.smsgateway.modules.localserver.WebService
import me.capcom.smsgateway.modules.orchestrator.OrchestratorService
import me.capcom.smsgateway.modules.ping.PingSettings
import me.capcom.smsgateway.modules.ping.events.PingEvent
import me.capcom.smsgateway.modules.ping.services.PingForegroundService
import me.capcom.smsgateway.modules.rcs.ListenerRecoveryWorker
import me.capcom.smsgateway.modules.rcs.MessagesNotificationListener
import me.capcom.smsgateway.modules.settings.PreferencesStorage
import me.capcom.smsgateway.testing.GatewayRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNotificationListenerService
import org.robolectric.shadows.ShadowPowerManager
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class BatteryTest {
    @get:Rule
    val gateway = GatewayRule()

    private val alarms
        get() = shadowOf(gateway.context.getSystemService(Context.ALARM_SERVICE) as AlarmManager)

    private fun pass(time: Duration) = shadowOf(Looper.getMainLooper()).idleFor(time)

    private fun assertSleepsAfterAWhile(service: Class<out Service>) {
        ShadowPowerManager.clearWakeLocks()
        val controller = Robolectric.buildService(service).create().startCommand(0, 1)
        pass(Duration.ofSeconds(11))
        val lock: PowerManager.WakeLock? = ShadowPowerManager.getLatestWakeLock()
        assertFalse(service.simpleName, lock?.isHeld == true)
        controller.destroy()
    }

    @Test
    fun `no service keeps the phone awake for good`() {
        PreferencesStorage(gateway.get(), "localserver")
            .set("PORT", ServerSocket(0).use { it.localPort })
        gateway.get<PingSettings>().import(mapOf("interval_seconds" to 3600))

        assertSleepsAfterAWhile(SSEForegroundService::class.java)
        assertSleepsAfterAWhile(WebService::class.java)
        assertSleepsAfterAWhile(PingForegroundService::class.java)
    }

    @Test
    fun `a short lock ends by itself and can be released twice`() {
        val lock = ShortWakeLock(gateway.context, "test")
        lock.release()
        lock.hold(1000)
        assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
        pass(Duration.ofMillis(1001))
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
        lock.release()

        lock.hold()
        lock.hold()
        lock.release()
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
    }

    @Test
    fun `pings go on until the service stops`() {
        gateway.get<PingSettings>().import(mapOf("interval_seconds" to 60))
        val pings = LinkedBlockingQueue<PingEvent>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        scope.launch { gateway.get<EventBus>().collect<PingEvent> { pings.add(it) } }

        val service = Robolectric.buildService(PingForegroundService::class.java).create()
        assertNotNull(pings.poll(5, TimeUnit.SECONDS))
        assertNotNull(alarms.peekNextScheduledAlarm())

        repeat(2) {
            pass(Duration.ofSeconds(60))
            assertNotNull(pings.poll(5, TimeUnit.SECONDS))
        }

        service.destroy()
        assertNull(alarms.peekNextScheduledAlarm())
        pass(Duration.ofSeconds(120))
        assertNull(pings.poll(200, TimeUnit.MILLISECONDS))
        scope.cancel()
    }

    @Test
    fun `a timer fires once, whether the alarm or the handler is first`() {
        var fired = 0
        val timer = WakeUpTimer(gateway.context, "test") { fired++ }
        timer.schedule(60_000)
        timer.schedule(30_000)
        assertEquals(1, alarms.scheduledAlarms.size)
        val alarm = alarms.peekNextScheduledAlarm()!!
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, alarm.type)
        assertTrue(alarm.isAllowWhileIdle)

        alarm.operation!!.send()
        pass(Duration.ZERO)
        assertEquals("too early", 0, fired)

        pass(Duration.ofSeconds(30))
        alarm.operation!!.send()
        pass(Duration.ofSeconds(60))
        assertEquals(1, fired)

        timer.schedule(1000)
        timer.close()
        timer.close()
        timer.schedule(1000)
        pass(Duration.ofSeconds(5))
        assertEquals(1, fired)
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test
    fun `the notification listener is bound again without opening the app`() {
        gateway.get<GatewaySettings>().enabled = false
        val orchestrator = gateway.get<OrchestratorService>()
        ShadowNotificationListenerService.reset()

        orchestrator.start(gateway.context, false)
        assertEquals("no access", 0, ShadowNotificationListenerService.getRebindRequestCount())
        orchestrator.stop(gateway.context)

        Settings.Secure.putString(
            gateway.context.contentResolver, "enabled_notification_listeners",
            MessagesNotificationListener.component(gateway.context).flattenToString()
        )
        orchestrator.start(gateway.context, false)
        val afterStart = ShadowNotificationListenerService.getRebindRequestCount()
        assertTrue(afterStart > 0)

        fun work() = WorkManager.getInstance(gateway.context)
            .getWorkInfosForUniqueWork("ListenerRecoveryWorker").get().single().state
        assertFalse(work().isFinished)

        TestWorkerBuilder<ListenerRecoveryWorker>(gateway.context, Runnable::run).build().doWork()
        assertTrue(ShadowNotificationListenerService.getRebindRequestCount() > afterStart)

        orchestrator.stop(gateway.context)
        assertEquals(WorkInfo.State.CANCELLED, work())
    }
}
