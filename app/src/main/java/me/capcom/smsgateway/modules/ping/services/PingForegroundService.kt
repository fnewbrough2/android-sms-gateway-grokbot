package me.capcom.smsgateway.modules.ping.services

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import me.capcom.smsgateway.R
import me.capcom.smsgateway.domain.HealthResponse
import me.capcom.smsgateway.helpers.ShortWakeLock
import me.capcom.smsgateway.helpers.WakeUpTimer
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

class PingForegroundService : Service() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val settings: PingSettings by inject()

    private val eventBus = get<EventBus>()

    private val notificationsSvc: NotificationsService by inject()
    private val healthService: HealthService by inject()
    private val foregroundServices: ForegroundServices by inject()

    private val wakeLock by lazy { ShortWakeLock(this, "ping") }

    private val timer by lazy { WakeUpTimer(this, "ping", ::ping) }

    override fun onCreate() {
        super.onCreate()

        ping()
    }

    private fun ping() {
        val interval = settings.intervalSeconds ?: return
        wakeLock.hold()
        timer.schedule(interval * 1000L)

        Log.d(this.javaClass.name, "Sending ping")
        scope.launch {
            try {
                eventBus.emit(PingEvent(HealthResponse(healthService.healthCheck())))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("PingForegroundService", "Can't send a ping", e)
            }
        }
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
        timer.close()
        scope.cancel()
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