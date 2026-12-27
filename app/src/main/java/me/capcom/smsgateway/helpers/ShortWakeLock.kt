package me.capcom.smsgateway.helpers

import android.content.Context
import android.os.PowerManager

/** Keeps the phone awake for one piece of work. Android ends it when the time is over. */
class ShortWakeLock(context: Context, name: String) {
    private val lock = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "smsgateway:$name")
        .apply { setReferenceCounted(false) }

    /** Holding it again starts the time over. */
    @Synchronized
    fun hold(millis: Long = DEFAULT_MILLIS) = lock.acquire(millis)

    @Synchronized
    fun release() {
        if (lock.isHeld) lock.release()
    }

    companion object {
        const val DEFAULT_MILLIS = 10_000L
    }
}
