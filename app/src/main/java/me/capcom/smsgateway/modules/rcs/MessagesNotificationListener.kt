package me.capcom.smsgateway.modules.rcs

import android.content.ComponentName
import android.content.Context
import android.os.Process
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import org.koin.android.ext.android.inject

/** Bound by the system once the user grants Notification Access. Looks at Google Messages only. */
class MessagesNotificationListener : NotificationListenerService() {
    private val service: RcsMessagesService by inject()

    override fun onListenerConnected() {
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

    override fun onListenerDisconnected() {
        requestRebind(component(this))
    }

    private fun handle(sbn: StatusBarNotification) {
        if (sbn.packageName != RcsMessagesService.GOOGLE_MESSAGES) return
        // The same app in a work profile or Secure Folder belongs to someone else's inbox.
        if (sbn.user != Process.myUserHandle()) return

        try {
            service.onNotification(sbn.notification, sbn.postTime)
        } catch (e: Exception) {
            // An exception here would make Android disconnect the listener.
            Log.e("NotificationListener", "Can't read notification", e)
        }
    }

    companion object {
        fun component(context: Context) =
            ComponentName(context, MessagesNotificationListener::class.java)

        fun hasAccess(context: Context): Boolean =
            context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

        /** Android sometimes doesn't bind the listener again after an app update or a crash. */
        fun ensureBound(context: Context) {
            if (hasAccess(context)) requestRebind(component(context))
        }
    }
}
