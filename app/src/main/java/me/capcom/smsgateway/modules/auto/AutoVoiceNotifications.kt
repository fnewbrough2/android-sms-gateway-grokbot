package me.capcom.smsgateway.modules.auto

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.notifications.NotificationsService

data class AutoVoiceLine(
    val fromBot: Boolean,
    val text: String,
    val at: Long,
)

/** One voice-reply card. [botName] is the name that can be shown in the car. */
data class AutoVoiceCard(
    val botId: String,
    val botName: String,
    val conversationId: String,
    val portrait: Bitmap?,
    val lines: List<AutoVoiceLine>,
    /** When true, Android Auto reads the newest line aloud. */
    val announce: Boolean,
)

/**
 * Messaging notifications on the high-importance `auto-voice-chat` channel.
 * Posting is skipped when notification permission is denied.
 */
open class AutoVoiceNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    open fun post(card: AutoVoiceCard) {
        if (!canPost()) return
        try {
            manager.notify(notificationId(card.botId), build(card))
        } catch (e: SecurityException) {
            // Permission was taken away between the check and the post.
        }
    }

    open fun cancel(botId: String) {
        manager.cancel(notificationId(botId))
    }

    fun canPost(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
    }

    fun build(card: AutoVoiceCard): Notification {
        NotificationsService.ensureAutoVoiceChannel(context)
        val you = Person.Builder()
            .setName(context.getString(R.string.auto_voice_you))
            .setKey(USER_KEY)
            .build()
        val bot = Person.Builder()
            .setName(card.botName)
            .setKey(card.botId)
            .apply { card.portrait?.let { setIcon(IconCompat.createWithBitmap(it)) } }
            .build()
        val style = NotificationCompat.MessagingStyle(you)
            .setConversationTitle(card.botName)
            .setGroupConversation(false)
        card.lines.forEach { line ->
            style.addMessage(line.text, line.at, if (line.fromBot) bot else null)
        }
        return NotificationCompat.Builder(context, NotificationsService.AUTO_VOICE_CHANNEL_ID)
            .setSmallIcon(R.drawable.notif_send)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setStyle(style)
            .setContentTitle(card.botName)
            .setOnlyAlertOnce(!card.announce)
            .setAutoCancel(false)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(replyAction(card))
            .addAction(readAction(card))
            .build()
    }

    private fun replyAction(card: AutoVoiceCard): NotificationCompat.Action {
        val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
            .setLabel(context.getString(R.string.auto_voice_reply))
            .build()
        return NotificationCompat.Action.Builder(
            R.drawable.ic_sms,
            context.getString(R.string.auto_voice_reply),
            pending(card, AutoReplyReceiver.ACTION_REPLY, mutable = true),
        )
            .addRemoteInput(remoteInput)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build()
    }

    private fun readAction(card: AutoVoiceCard): NotificationCompat.Action =
        NotificationCompat.Action.Builder(
            R.drawable.ic_sms,
            context.getString(R.string.auto_voice_mark_read),
            pending(card, AutoReplyReceiver.ACTION_MARK_AS_READ, mutable = false),
        )
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()

    /**
     * Android 14 and newer only fill a RemoteInput when the PendingIntent is mutable and the
     * Intent names its component. Mark-as-read stays immutable.
     */
    private fun pending(card: AutoVoiceCard, action: String, mutable: Boolean): PendingIntent {
        val intent = android.content.Intent(context, AutoReplyReceiver::class.java).apply {
            this.action = action
            component = ComponentName(context, AutoReplyReceiver::class.java)
            putExtra(AutoReplyReceiver.EXTRA_BOT_ID, card.botId)
            putExtra(AutoReplyReceiver.EXTRA_CONVERSATION_ID, card.conversationId)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, requestCode(card.botId, action), intent, flags)
    }

    companion object {
        const val KEY_TEXT_REPLY = "key_text_reply"
        private const val USER_KEY = "you"

        fun notificationId(botId: String): Int = 20_000 + (botId.hashCode() and 0x0FFF)

        private fun requestCode(botId: String, action: String): Int =
            (botId.hashCode() and 0x7FFF) * 2 + if (action == AutoReplyReceiver.ACTION_REPLY) 1 else 0
    }
}
