package me.capcom.smsgateway.helpers

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat

/**
 * Calls [onWake] on the main thread after a delay, also while the phone sleeps.
 *
 * A handler is on time while the phone is awake but stands still while it sleeps, so an alarm
 * backs it up. Without the "unrestricted battery" setting Android may deliver that alarm late.
 */
class WakeUpTimer(
    private val context: Context,
    name: String,
    private val onWake: () -> Unit,
) {
    private val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val handler = Handler(Looper.getMainLooper())
    private val action = "${context.packageName}.WAKE_UP.$name"
    private val intent = PendingIntent.getBroadcast(
        context, 0, Intent(action).setPackage(context.packageName),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    private val onHandler = Runnable { fire() }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = fire()
    }
    private var dueAt: Long? = null
    private var isClosed = false

    init {
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    /** Replaces the time that was set before. */
    @Synchronized
    fun schedule(delayMillis: Long) {
        if (isClosed) return
        cancel()
        val at = SystemClock.elapsedRealtime() + delayMillis
        dueAt = at
        handler.postDelayed(onHandler, delayMillis)

        val type = AlarmManager.ELAPSED_REALTIME_WAKEUP
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
            try {
                return alarms.setExactAndAllowWhileIdle(type, at, intent)
            } catch (_: SecurityException) {
                // The battery setting was changed between the check and the call.
            }
        }
        alarms.setAndAllowWhileIdle(type, at, intent)
    }

    @Synchronized
    fun cancel() {
        dueAt = null
        handler.removeCallbacks(onHandler)
        alarms.cancel(intent)
    }

    @Synchronized
    fun close() {
        if (isClosed) return
        cancel()
        isClosed = true
        context.unregisterReceiver(receiver)
    }

    private fun fire() {
        synchronized(this) {
            // An alarm that was already on its way when the time was changed.
            val at = dueAt ?: return
            if (SystemClock.elapsedRealtime() < at - TOLERANCE_MILLIS) return
            cancel()
        }
        onWake()
    }

    private companion object {
        const val TOLERANCE_MILLIS = 500L
    }
}
