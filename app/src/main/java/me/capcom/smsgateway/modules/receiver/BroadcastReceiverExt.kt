package me.capcom.smsgateway.modules.receiver

import android.content.BroadcastReceiver
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** Leaves the main thread, and keeps the process alive until [block] is done. */
internal fun BroadcastReceiver.processInBackground(block: suspend () -> Unit) {
    val pending: BroadcastReceiver.PendingResult? = goAsync()
    scope.launch {
        try {
            block()
        } catch (e: Exception) {
            Log.e("BroadcastReceiver", "Failed to process a message", e)
        } finally {
            pending?.finish()
        }
    }
}
