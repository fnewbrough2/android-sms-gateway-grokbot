package me.capcom.smsgateway.modules.gateway.services

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import me.capcom.smsgateway.R
import me.capcom.smsgateway.helpers.SSEManager
import me.capcom.smsgateway.helpers.ShortWakeLock
import me.capcom.smsgateway.helpers.WakeUpTimer
import me.capcom.smsgateway.modules.events.ExternalEvent
import me.capcom.smsgateway.modules.events.ExternalEventType
import me.capcom.smsgateway.modules.gateway.CloudMonitor
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.gateway.workers.PullMessagesWorker
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.notifications.NotificationsService
import me.capcom.smsgateway.modules.orchestrator.EventsRouter
import me.capcom.smsgateway.modules.services.ForegroundServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

class SSEForegroundService : Service() {
    private val settings: GatewaySettings by inject()

    private val eventsRouter by inject<EventsRouter>()

    private val notificationsSvc: NotificationsService by inject()
    private val logsService: LogsService by inject()
    private val foregroundServices: ForegroundServices by inject()
    private val monitor: CloudMonitor by inject()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val wakeLock by lazy { ShortWakeLock(this, "events") }
    private val timer by lazy { WakeUpTimer(this, "events", ::onWake) }
    private val connectivity by lazy {
        getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = sseManager.retryNow()
    }

    private val sseManager by lazy {
        SSEManager(
            "${settings.serverUrl}/events",
            // Resolve the bearer token fresh on every connect() so account
            // replacement picks up the new credentials without recreating the
            // service. Returns null while unregistered, in which case connect()
            // tears down gracefully instead of throwing.
            tokenProvider = { settings.registrationInfo?.token }
        )
            .apply {
                onError = { monitor.onDisconnected() }
                onClosed = { monitor.onDisconnected() }
                onConnected = {
                    monitor.onConnected()
                    wakeLock.hold()
                    timer.schedule(CHECK_MILLIS)
                    Log.d("SSEForegroundService", "SSE connected, pulling pending messages")
                    try {
                        // T7: reconnect bursts coalesce to <=1 pull per cooldown window
                        PullMessagesWorker.startCoalesced(this@SSEForegroundService)
                    } catch (e: Throwable) {
                        e.printStackTrace()
                        logsService.insert(
                            LogEntry.Priority.ERROR,
                            "SSEForegroundService",
                            "Failed to start PullMessagesWorker on connect",
                        )
                    }
                }
                onRetryScheduled = { timer.schedule(it) }
                onRefused = { status ->
                    monitor.onRefused()
                    logsService.insert(
                        LogEntry.Priority.WARN,
                        "SSEForegroundService",
                        "The server refused this device's login, the next attempts are far apart",
                        mapOf("status" to status)
                    )
                }
                onEvent = { event, data ->
                    wakeLock.hold()
                    Log.d("SSEForegroundService", "$event: $data")

                    try {
                        processEvent(event, data)
                    } catch (e: Throwable) {
                        e.printStackTrace()

                        logsService.insert(
                            LogEntry.Priority.ERROR,
                            "SSEForegroundService",
                            "Failed to process event",
                            mapOf("event" to event, "data" to data)
                        )
                    }
                }
            }
    }

    override fun onCreate() {
        super.onCreate()

        connectivity.registerDefaultNetworkCallback(networkCallback)
    }

    private fun onWake() {
        wakeLock.hold()
        timer.schedule(CHECK_MILLIS)
        scope.launch {
            // Data that came in during sleep is read first.
            delay(SETTLE_MILLIS)
            sseManager.reconnectIfSilent()
        }
        sseManager.connect()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notificationsSvc.makeNotification(
            this,
            NotificationsService.NOTIFICATION_ID_REALTIME_EVENTS,
            getString(R.string.listening_to_the_server_events)
        )

        val promoted = foregroundServices.promote(
            this,
            NotificationsService.NOTIFICATION_ID_REALTIME_EVENTS,
            notification,
            ForegroundServices.TYPE_REMOTE_MESSAGING,
        )
        if (!promoted) return START_NOT_STICKY

        wakeLock.hold()
        sseManager.connect()

        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder? {
        return null
    }

    override fun onTimeout(startId: Int) {
        foregroundServices.onTimeout(this, 0)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        foregroundServices.onTimeout(this, fgsType)
    }

    private fun processEvent(event: String?, data: String) {
        val type = try {
            event?.let { ExternalEventType.valueOf(it) }
                ?: ExternalEventType.MessageEnqueued
        } catch (e: Throwable) {
            throw RuntimeException("Unknown event type: $event", e)
        }

        eventsRouter.route(
            ExternalEvent(
                type = type,
                data = data
            )
        )
    }

    override fun onDestroy() {
        connectivity.unregisterNetworkCallback(networkCallback)
        scope.cancel()
        sseManager.disconnect()
        monitor.onStopped()
        timer.close()
        wakeLock.release()

        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)

        super.onDestroy()
    }

    companion object : KoinComponent {
        private const val CHECK_MILLIS = 10 * 60_000L
        private const val SETTLE_MILLIS = 5_000L

        fun start() {
            get<ForegroundServices>().start(SSEForegroundService::class.java)
        }

        fun stop() {
            get<ForegroundServices>().stop(SSEForegroundService::class.java)
        }
    }
}