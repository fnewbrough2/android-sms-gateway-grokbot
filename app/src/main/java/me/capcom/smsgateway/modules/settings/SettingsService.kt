package me.capcom.smsgateway.modules.settings

import android.content.Context
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.device.DeviceSettings
import me.capcom.smsgateway.modules.encryption.EncryptionSettings
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.incoming.IncomingMessagesSettings
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.LogsSettings
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.messages.MessagesSettings
import me.capcom.smsgateway.modules.notifications.NotificationsService
import me.capcom.smsgateway.modules.ping.PingSettings
import me.capcom.smsgateway.modules.receiver.ReceiverSettings
import me.capcom.smsgateway.modules.webhooks.WebhooksSettings

class SettingsService(
    private val context: Context,
    private val notificationsService: NotificationsService,
    private val logsService: LogsService,
    encryptionSettings: EncryptionSettings,
    gatewaySettings: GatewaySettings,
    incomingMessagesSettings: IncomingMessagesSettings,
    messagesSettings: MessagesSettings,
    pingSettings: PingSettings,
    logsSettings: LogsSettings,
    webhooksSettings: WebhooksSettings,
    deviceSettings: DeviceSettings,
    receiverSettings: ReceiverSettings,
) {
    private val settings = mapOf(
        "encryption" to encryptionSettings,
        "gateway" to gatewaySettings,
        "incoming" to incomingMessagesSettings,
        "messages" to messagesSettings,
        "ping" to pingSettings,
        "logs" to logsSettings,
        "webhooks" to webhooksSettings,
        "device" to deviceSettings,
        "receiver" to receiverSettings,
    )

    fun getAll(): Map<String, *> {
        return settings.mapValues { (it.value as? Exporter)?.export() }
    }

    /**
     * Applies settings from the cloud server. What decides who can read messages, and where they
     * go, is only changed on the phone or with the login of its Local Server.
     */
    fun updateFromCloud(data: Map<String, *>) {
        val refused = mutableListOf<String>()
        val allowed = data.mapValues { (group, values) ->
            val protected = DEVICE_ONLY[group]
            if (protected == null || values !is Map<*, *>) return@mapValues values
            values.filterKeys { key ->
                (key !in protected).also { if (!it) refused += "$group.$key" }
            }
        }

        if (refused.isNotEmpty()) {
            logsService.insert(
                LogEntry.Priority.WARN,
                "settings",
                "The server can't change these settings, they were ignored",
                mapOf("settings" to refused)
            )
        }
        update(allowed)
    }

    fun update(data: Map<String, *>) {
        if (data.isEmpty()) {
            return
        }

        val changed = data.map { (key, value) ->
            try {
                settings[key]?.let {
                    (it as? Importer)?.import(value as Map<String, *>)
                }
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("Failed to import $key: ${e.message}", e)
            }
        }

        if (changed.none { it == true }) {
            return
        }

        notificationsService.notify(
            context,
            NotificationsService.NOTIFICATION_ID_SETTINGS_CHANGED,
            context.getString(R.string.settings_changed_via_api_restart_the_app_to_apply_changes)
        )
    }

    companion object {
        private val DEVICE_ONLY = mapOf(
            "encryption" to setOf(EncryptionSettings.PASSPHRASE),
            "gateway" to setOf(GatewaySettings.CLOUD_URL, GatewaySettings.PRIVATE_TOKEN),
            // With the bearer mode, a signing secret would be sent as it is.
            "webhooks" to setOf(WebhooksSettings.SIGNING_KEY, WebhooksSettings.AUTH_MODE),
        )
    }
}
