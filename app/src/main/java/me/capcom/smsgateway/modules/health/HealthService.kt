package me.capcom.smsgateway.modules.health

import me.capcom.smsgateway.modules.connection.ConnectionService
import me.capcom.smsgateway.modules.health.domain.HealthResult
import me.capcom.smsgateway.modules.health.domain.Status
import me.capcom.smsgateway.modules.health.monitors.BatteryMonitor
import me.capcom.smsgateway.modules.messages.MessagesService
import me.capcom.smsgateway.modules.rcs.RcsMonitor
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDeliveryService

class HealthService(
    private val messagesSvc: MessagesService,
    private val connectionSvc: ConnectionService,
    private val batteryMon: BatteryMonitor,
    private val rcsMonitor: RcsMonitor,
    private val deliveries: WebhookDeliveryService,
) {

    suspend fun healthCheck(): HealthResult {
        val messagesChecks = messagesSvc.healthCheck()
        val connectionChecks = connectionSvc.healthCheck()
        val batteryChecks = batteryMon.healthCheck()

        val allChecks = messagesChecks.mapKeys { "messages:${it.key}" } +
                connectionChecks.mapKeys { "connection:${it.key}" } +
                batteryChecks.mapKeys { "battery:${it.key}" } +
                rcsMonitor.healthCheck().mapKeys { "rcs:${it.key}" } +
                deliveries.healthCheck().mapKeys { "webhooks:${it.key}" }

        return HealthResult(
            when {
                allChecks.values.any { it.status == Status.FAIL } -> Status.FAIL
                allChecks.values.any { it.status == Status.WARN } -> Status.WARN
                else -> Status.PASS
            },
            allChecks
        )
    }
}