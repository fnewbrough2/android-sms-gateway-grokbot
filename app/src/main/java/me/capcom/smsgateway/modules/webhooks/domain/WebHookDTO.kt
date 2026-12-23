package me.capcom.smsgateway.modules.webhooks.domain

import me.capcom.smsgateway.domain.EntitySource
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode

data class WebHookDTO(
    val id: String?,
    val deviceId: String?,
    val url: String,
    val event: WebHookEvent,
    val source: EntitySource,

    /** Null uses the default auth mode of the device. */
    val authMode: WebhookAuthMode? = null,

    /** Write-only: accepted when a webhook is registered and never returned. */
    val secret: String? = null,
)
