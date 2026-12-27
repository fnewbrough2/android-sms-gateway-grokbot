package me.capcom.smsgateway.modules.rcs

import android.content.Context
import me.capcom.smsgateway.modules.health.domain.CheckResult
import me.capcom.smsgateway.modules.health.domain.Status

/** Whether notifications of the messaging apps reach this app. Without them no RCS message does. */
class RcsMonitor(
    private val context: Context,
    private val settings: RcsSettings,
) {
    @Volatile
    var isBound = false

    fun onNotification(postTime: Long) {
        // After a reconnect, notifications that are still on the screen come again.
        if (postTime > settings.lastNotificationAt) settings.lastNotificationAt = postTime
    }

    fun healthCheck(): Map<String, CheckResult> {
        val hasAccess = MessagesNotificationListener.hasAccess(context)
        return mapOf(
            "notificationAccess" to flag(hasAccess, "Notification access is allowed", "Notification access is missing. $HOW_TO_ALLOW"),
            "listener" to flag(
                hasAccess && isBound,
                "Android has connected the notification listener",
                "Android has not connected the notification listener. $HOW_TO_ALLOW"
            ),
            "lastNotificationAt" to CheckResult(
                Status.PASS,
                settings.lastNotificationAt,
                "ms since 1970",
                "Time of the latest notification from a messaging app, 0 if there was none"
            ),
        )
    }

    private fun flag(isOk: Boolean, ok: String, problem: String): CheckResult {
        val value = if (isOk) 1L else 0L
        return when {
            isOk -> CheckResult(Status.PASS, value, "boolean", ok)
            settings.enabled -> CheckResult(Status.WARN, value, "boolean", problem)
            else -> CheckResult(Status.PASS, value, "boolean", "Not needed, forwarding RCS is off")
        }
    }

    companion object {
        const val HOW_TO_ALLOW = "Open Notification access in the Android settings and turn it on for " +
                "this app, or off and on again. If Android says \"Restricted setting\", open the App info " +
                "of this app, tap the menu at the top right and choose \"Allow restricted settings\"."
    }
}
