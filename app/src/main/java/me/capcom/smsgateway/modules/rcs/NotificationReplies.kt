package me.capcom.smsgateway.modules.rcs

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle

/** Finds the Reply action on a Messages notification and fills its [RemoteInput]. */
object NotificationReplies {
    fun hasReply(notification: Notification): Boolean =
        notification.actions?.any { !it.remoteInputs.isNullOrEmpty() } == true

    /**
     * @return a function that types [text] into the notification, or null when it has no reply
     * action. The function keeps the [PendingIntent] in memory only.
     */
    fun sender(context: Context, notification: Notification): ((String) -> Boolean)? {
        val action = notification.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() }
            ?: return null
        val inputs = action.remoteInputs ?: return null
        val pending = action.actionIntent ?: return null
        return { text -> send(context, pending, inputs, text) }
    }

    private fun send(
        context: Context,
        pending: PendingIntent,
        inputs: Array<RemoteInput>,
        text: String,
    ): Boolean = try {
        val fillIn = Intent()
        val results = Bundle()
        inputs.forEach { input -> results.putCharSequence(input.resultKey, text) }
        RemoteInput.addResultsToIntent(inputs, fillIn, results)
        pending.send(context, 0, fillIn)
        true
    } catch (e: Exception) {
        // A dismissed notification cancels the PendingIntent. The caller reports that.
        false
    }
}
