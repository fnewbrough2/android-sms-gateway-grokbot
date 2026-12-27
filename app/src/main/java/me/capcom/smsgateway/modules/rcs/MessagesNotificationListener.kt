package me.capcom.smsgateway.modules.rcs

import android.content.ComponentName
import android.content.Context
import android.os.Process
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import org.koin.android.ext.android.inject

/** Bound by the system once the user grants Notification Access. Looks at Google and Samsung Messages. */
class MessagesNotificationListener : NotificationListenerService() {
    private val service: RcsMessagesService by inject()
    private val monitor: RcsMonitor by inject()

    override fun onListenerConnected() {
        monitor.isBound = true
        // Messages that arrived while the listener was not connected.
        val active = try {
            activeNotifications
        } catch (e: SecurityException) {
            null
        }
        active?.sortedBy { it.postTime }?.forEach(::handle)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn?.let(::handle)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null || !accepts(sbn)) return
        try {
            service.onNotificationRemoved(sbn.key)
        } catch (e: Exception) {
            Log.e("NotificationListener", "Can't drop a reply handle", e)
        }
    }

    override fun onListenerDisconnected() {
        monitor.isBound = false
        requestRebind(component(this))
    }

    override fun onDestroy() {
        monitor.isBound = false
        super.onDestroy()
    }

    private fun handle(sbn: StatusBarNotification) {
        if (!accepts(sbn)) return

        try {
            monitor.onNotification(sbn.postTime)
            val notification = sbn.notification
            val key = notification.shortcutId?.takeIf { it.isNotBlank() } ?: sbn.key
            service.onNotification(
                notification,
                sbn.postTime,
                key,
                sbn.key,
                NotificationReplies.sender(applicationContext, notification),
            )
        } catch (e: Exception) {
            // An exception here would make Android disconnect the listener.
            Log.e("NotificationListener", "Can't read notification", e)
        }
    }

    private fun accepts(sbn: StatusBarNotification): Boolean {
        if (sbn.packageName !in RcsMessagesService.MESSAGING_APPS) return false
        // The same app in a work profile or Secure Folder belongs to someone else's inbox.
        return sbn.user == Process.myUserHandle()
    }

    companion object {
        fun component(context: Context) =
            ComponentName(context, MessagesNotificationListener::class.java)

        fun hasAccess(context: Context): Boolean =
            context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

        /** Android sometimes doesn't bind the listener again after an app update or a crash. */
        fun ensureBound(context: Context) {
            try {
                if (hasAccess(context)) requestRebind(component(context))
            } catch (e: RuntimeException) {
                Log.e("NotificationListener", "Can't bind the listener again", e)
            }
        }
    }
}
