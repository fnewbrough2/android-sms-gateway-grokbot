package me.capcom.smsgateway.modules.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import me.capcom.smsgateway.MainActivity
import me.capcom.smsgateway.R

class NotificationsService(
    context: Context
) {
    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as
                NotificationManager

    private val icons = mapOf(
        NOTIFICATION_ID_LOCAL_SERVICE to R.drawable.notif_server,
        NOTIFICATION_ID_SEND_WORKER to R.drawable.notif_send,
        NOTIFICATION_ID_WEBHOOK_WORKER to R.drawable.notif_webhook,
        NOTIFICATION_ID_PING_SERVICE to R.drawable.notif_ping,
        NOTIFICATION_ID_SETTINGS_CHANGED to R.drawable.notif_settings,
        NOTIFICATION_ID_SMS_RECEIVED_WEBHOOK to R.drawable.notif_webhook_registered,
        NOTIFICATION_ID_REALTIME_EVENTS to R.drawable.notif_realtime_events,
        NOTIFICATION_ID_INBOX_WORKER to R.drawable.notif_webhook,
        NOTIFICATION_ID_RESUME_SERVICES to R.drawable.notif_server,
        NOTIFICATION_ID_AUTO_STATUS to R.drawable.ic_car,
    )

    private val builders = mapOf<Int, (NotificationCompat.Builder) -> NotificationCompat.Builder>(
        NOTIFICATION_ID_SETTINGS_CHANGED to {
            it.setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
        },
        NOTIFICATION_ID_SMS_RECEIVED_WEBHOOK to {
            it.setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
        },
        NOTIFICATION_ID_RESUME_SERVICES to { it.setAutoCancel(true) },
    )

    private val contentIntentFactories = mapOf(
        NOTIFICATION_ID_SMS_RECEIVED_WEBHOOK to { context: Context ->
            MainActivity.starter(context, MainActivity.TAB_INDEX_SETTINGS)
        }
    )

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = context.getString(R.string.sms_gateway)
            val descriptionText = context.getString(R.string.local_sms_gateway_notifications)
            val importance = NotificationManager.IMPORTANCE_LOW
            val mChannel = NotificationChannel(NOTIFICATION_CHANNEL_ID, name, importance)
            mChannel.description = descriptionText
            // Register the channel with the system; you can't change the importance
            // or other notification behaviors after this
            notificationManager.createNotificationChannel(mChannel)
        }
        ensureAutoVoiceChannel(context)
    }

    fun notify(context: Context, id: Int, contentText: String) {
        notificationManager.notify(id, makeNotification(context, id, contentText))
    }

    fun cancel(id: Int) {
        notificationManager.cancel(id)
    }

    fun makeNotification(
        context: Context,
        id: Int,
        contentText: String,
        contentIntent: PendingIntent? = null
    ): Notification {
        return NotificationCompat.Builder(context, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(context.getText(R.string.sms_gateway))
            .setContentText(contentText)
            .setSmallIcon(icons[id] ?: R.drawable.ic_sms)
            .setContentIntent(
                contentIntent
                    ?: PendingIntent.getActivity(
                        context,
                        0,
                        contentIntentFactories[id]?.invoke(context)
                            ?: context.packageManager.getLaunchIntentForPackage(context.packageName),
                        PendingIntent.FLAG_IMMUTABLE
                    )
            )
            .apply { builders[id]?.invoke(this) }
            .build()
    }

    companion object {
        const val NOTIFICATION_CHANNEL_ID = "sms-gateway"

        /** High importance: Android Auto hides the low-importance gateway channel. */
        const val AUTO_VOICE_CHANNEL_ID = "auto-voice-chat"

        fun ensureAutoVoiceChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(AUTO_VOICE_CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                AUTO_VOICE_CHANNEL_ID,
                context.getString(R.string.auto_voice_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            )
            channel.description = context.getString(R.string.auto_voice_channel_description)
            manager.createNotificationChannel(channel)
        }

        const val NOTIFICATION_ID_LOCAL_SERVICE = 1
        const val NOTIFICATION_ID_SEND_WORKER = 2
        const val NOTIFICATION_ID_WEBHOOK_WORKER = 3
        const val NOTIFICATION_ID_PING_SERVICE = 4
        const val NOTIFICATION_ID_SETTINGS_CHANGED = 5
        const val NOTIFICATION_ID_SMS_RECEIVED_WEBHOOK = 6
        const val NOTIFICATION_ID_REALTIME_EVENTS = 7
        const val NOTIFICATION_ID_INBOX_WORKER = 8
        const val NOTIFICATION_ID_RESUME_SERVICES = 9
        const val NOTIFICATION_ID_AUTO_STATUS = 10
    }
}