package me.capcom.smsgateway.modules.auto

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * Whether Android Auto is connected, without a new library.
 *
 * The host publishes `content://androidx.car.app.connection`. When that provider is missing the
 * answer is null, and the media service going away is the signal instead.
 */
object CarConnectionProbe {
    const val ACTION_UPDATED = "androidx.car.app.connection.action.CAR_CONNECTION_UPDATED"
    const val EXTRA_STATE = "CarConnectionState"
    const val NOT_CONNECTED = 0

    val URI: Uri = Uri.parse("content://androidx.car.app.connection")

    fun isConnected(context: Context): Boolean? = try {
        context.contentResolver.query(URI, arrayOf(EXTRA_STATE), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return null
            val index = cursor.getColumnIndex(EXTRA_STATE)
            val state = if (index >= 0) cursor.getInt(index) else cursor.getInt(0)
            state != NOT_CONNECTED
        }
    } catch (e: Exception) {
        null
    }
}

/** Clears voice cards when the host says the car is gone. */
internal class CarConnectionWatcher(
    private val context: Context,
    private val onDisconnected: () -> Unit,
) {
    private var observer: ContentObserver? = null
    private var receiver: android.content.BroadcastReceiver? = null

    fun start() {
        if (observer != null) return
        val handler = Handler(Looper.getMainLooper())
        val watching = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                if (CarConnectionProbe.isConnected(context) == false) onDisconnected()
            }
        }
        observer = watching
        try {
            context.contentResolver.registerContentObserver(CarConnectionProbe.URI, true, watching)
        } catch (e: Exception) {
            observer = null
        }
        val broadcast = object : android.content.BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: android.content.Intent) {
                val state = intent.getIntExtra(CarConnectionProbe.EXTRA_STATE, -1)
                if (state == CarConnectionProbe.NOT_CONNECTED) onDisconnected()
            }
        }
        receiver = broadcast
        try {
            ContextCompat.registerReceiver(
                context,
                broadcast,
                android.content.IntentFilter(CarConnectionProbe.ACTION_UPDATED),
                ContextCompat.RECEIVER_EXPORTED,
            )
        } catch (e: Exception) {
            receiver = null
        }
    }

    fun stop() {
        observer?.let {
            try {
                context.contentResolver.unregisterContentObserver(it)
            } catch (e: Exception) {
                // Already unregistered.
            }
        }
        receiver?.let {
            try {
                context.unregisterReceiver(it)
            } catch (e: Exception) {
                // Already unregistered.
            }
        }
        observer = null
        receiver = null
    }
}
