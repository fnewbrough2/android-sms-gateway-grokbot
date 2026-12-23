package me.capcom.smsgateway.modules.ping

import android.content.Context
import me.capcom.smsgateway.modules.ping.services.PingForegroundService

class PingService(
    private val settings: PingSettings,
) {
    fun start(context: Context) {
        if (!settings.enabled) return
        PingForegroundService.start()
    }

    fun stop(context: Context) {
        PingForegroundService.stop()
    }
}