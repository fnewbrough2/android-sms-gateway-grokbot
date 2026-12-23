package me.capcom.smsgateway.modules.ping.services

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import me.capcom.smsgateway.R
import me.capcom.smsgateway.domain.HealthResponse
import me.capcom.smsgateway.modules.events.EventBus
import me.capcom.smsgateway.modules.health.HealthService
import me.capcom.smsgateway.modules.notifications.NotificationsService
import me.capcom.smsgateway.modules.ping.PingSettings
import me.capcom.smsgateway.modules.ping.events.PingEvent
import me.capcom.smsgateway.modules.services.ForegroundServices
import org.koin.android.ext.android.get
import org.koin.android.ext.android.inject
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import kotlin.concurrent.thread

class PingForegroundService : Service() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val settings: PingSettings by inject()

    private val eventBus = get<EventBus>()

    private val notificationsSvc: NotificationsService by inject()
    private val healthService: HealthService by inject()
    private val foregroundServices: ForegroundServices by inject()

    private val wakeLock: PowerManager.WakeLock by lazy {
        (getSystemService(Context.POWER_SERVICE) as PowerManager).run {
            newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, this.javaClass.name)
        }
    }
    private val wifiLock: WifiManager.WifiLock by lazy {
        (getSystemService(Context.WIFI_SERVICE) as WifiManager).createWifiLock(
            WifiManager.WIFI_MODE_FULL_HIGH_PERF,
            this.javaClass.name
        )
    }

    @Volatile
    private var stopRequested = false

    private val workingThread = thread(start = false, priority = Thread.MIN_PRIORITY) {
        val interval = settings.intervalSeconds ?: return@thread
        while (!stopRequested) {
            try {
                Log.d(this.javaClass.name, "Sending ping")
                scope.launch {
                    eventBus.emit(PingEvent(HealthResponse(healthService.healthCheck())))
                }

                Thread.sleep(interval * 1000L)
            } catch (_: Throwable) {

            }
        }
    }

    override fun onCreate() {
        super.onCreate()

        wakeLock.acquire()
        wifiLock.acquire()
        workingThread.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notificationsSvc.makeNotification(
            this,
            NotificationsService.NOTIFICATION_ID_PING_SERVICE,
            getString(R.string.ping_service_is_active)
        )

        val promoted = foregroundServices.promote(
            this,
            NotificationsService.NOTIFICATION_ID_PING_SERVICE,
            notification,
            ForegroundServices.TYPE_SPECIAL_USE,
        )

        return if (promoted) START_STICKY else START_NOT_STICKY
    }

    override fun onBind(intent: Intent): IBinder? = null

    override fun onTimeout(startId: Int) {
        foregroundServices.onTimeout(this, 0)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        foregroundServices.onTimeout(this, fgsType)
    }

    override fun onDestroy() {
        stopRequested = true
        scope.cancel()
        workingThread.interrupt()
        workingThread.join()
        wifiLock.release()
        wakeLock.release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)

        super.onDestroy()
    }

    companion object : KoinComponent {
        fun start() {
            get<ForegroundServices>().start(PingForegroundService::class.java)
        }

        fun stop() {
            get<ForegroundServices>().stop(PingForegroundService::class.java)
        }
    }
}