package me.capcom.smsgateway.modules.services

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.notifications.NotificationsService
import java.util.concurrent.ConcurrentHashMap

/**
 * Starts foreground services without letting a platform refusal crash the app.
 *
 * Android 12+ throws `ForegroundServiceStartNotAllowedException` for background starts that have
 * no exemption, Android 14+ throws for a missing type permission, and Android 15+ refuses types
 * that ran out of time. A refused service is remembered, the user gets a notification, and
 * [resumeRefused] starts it again once the app is visible, when starts are always allowed.
 */
class ForegroundServices(
    private val context: Context,
    private val notifications: NotificationsService,
    private val logs: LogsService,
) {
    private val refused: MutableSet<Class<out Service>> = ConcurrentHashMap.newKeySet()

    val hasRefused: Boolean
        get() = refused.isNotEmpty()

    fun start(service: Class<out Service>): Boolean = try {
        ContextCompat.startForegroundService(context, Intent(context, service))
        refused.remove(service)
        true
    } catch (e: IllegalStateException) {
        onRefused(service, e)
        false
    } catch (e: SecurityException) {
        onRefused(service, e)
        false
    }

    fun stop(service: Class<out Service>) {
        refused.remove(service)
        context.stopService(Intent(context, service))
    }

    /** Must be the first thing a service does in `onStartCommand`. Stops the service on refusal. */
    fun promote(service: Service, notificationId: Int, notification: Notification, type: Int): Boolean =
        try {
            ServiceCompat.startForeground(service, notificationId, notification, type)
            true
        } catch (e: IllegalStateException) {
            onRefused(service.javaClass, e)
            service.stopSelf()
            false
        } catch (e: SecurityException) {
            onRefused(service.javaClass, e)
            service.stopSelf()
            false
        }

    /** Handles `Service.onTimeout`: the service has a few seconds to stop before the app is killed. */
    fun onTimeout(service: Service, type: Int) {
        onRefused(
            service.javaClass,
            IllegalStateException("Foreground service time limit reached (type $type)")
        )
        ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_REMOVE)
        service.stopSelf()
    }

    fun resumeRefused() {
        val pending = refused.toList()
        if (pending.isEmpty()) return

        notifications.cancel(NotificationsService.NOTIFICATION_ID_RESUME_SERVICES)
        pending.forEach { start(it) }
    }

    private fun onRefused(service: Class<out Service>, cause: Exception) {
        refused.add(service)
        logs.insert(
            LogEntry.Priority.WARN,
            MODULE_NAME,
            "Android refused to run ${service.simpleName} in the foreground",
            mapOf("error" to cause.toString())
        )
        notifications.notify(
            context,
            NotificationsService.NOTIFICATION_ID_RESUME_SERVICES,
            context.getString(R.string.services_need_resume)
        )
    }

    companion object {
        private const val MODULE_NAME = "services"

        val TYPE_REMOTE_MESSAGING =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
            } else 0

        val TYPE_SPECIAL_USE =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else 0

        val TYPE_MEDIA_PLAYBACK =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else 0

        val TYPE_CONNECTED_DEVICE =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else 0
    }
}
