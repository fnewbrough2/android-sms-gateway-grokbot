package me.capcom.smsgateway.modules.auto

import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.delivery.DeliveryResult
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookJson
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookRequest
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookSender
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEventDTO
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Sends `auto:voice` to the bot's own webhook, signed with that bot's key.
 *
 * The signature is always [WebhookAuthMode.GROKBOT_HMAC], the same check the bot's routine uses.
 * The transcript is in the body and nowhere else.
 */
class AutoVoiceWebhook(
    private val targets: WebhookTargetsService,
    private val secrets: SecretStore,
    private val sender: WebhookSender,
) {
    /** Overridden in tests so the body and the signature stay fixed. */
    internal var ids: () -> String = { UUID.randomUUID().toString() }
    internal var clock: () -> Instant = Instant::now
    fun send(bot: WebhookTarget, conversationId: String, transcript: String): DeliveryResult {
        val secret = secrets.get(SecretStore.target(bot.id))
            ?: return DeliveryResult(null, 0, "No secret is set", retryable = false)
        val payload = AutoVoicePayload(
            conversationId = conversationId,
            botId = bot.id,
            botName = bot.name,
            transcript = transcript,
            sentAt = DateTimeFormatter.ISO_INSTANT.format(clock()),
        )
        val event = WebHookEventDTO(
            id = ids(),
            webhookId = bot.id,
            event = WebHookEvent.AutoVoice,
            deviceId = targets.deviceId,
            payload = payload,
        )
        val body = WebhookJson.gson.toJson(event).toByteArray(Charsets.UTF_8)
        return try {
            sender.send(
                WebhookRequest(
                    url = bot.url,
                    mode = WebhookAuthMode.GROKBOT_HMAC,
                    secret = secret,
                    body = body,
                    deliveryId = ids(),
                )
            )
        } finally {
            body.fill(0)
        }
    }
}
