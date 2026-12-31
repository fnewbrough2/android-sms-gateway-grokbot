package me.capcom.smsgateway.modules.targets

import android.os.Build
import com.aventrix.jnanoid.jnanoid.NanoIdUtils
import me.capcom.smsgateway.modules.avatars.BotAvatars
import me.capcom.smsgateway.modules.voice.BotVoiceIntros
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.localserver.LocalServerSettings
import me.capcom.smsgateway.modules.routing.db.RoutingRulesDao
import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.targets.db.WebhookTargetsDao
import me.capcom.smsgateway.modules.webhooks.delivery.DeliveryResult
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDeliveryService
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookJson
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookSecret
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookUrls
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEventDTO
import java.util.Date

class WebhookTargetsService(
    private val dao: WebhookTargetsDao,
    private val secrets: SecretStore,
    private val deliveries: WebhookDeliveryService,
    private val gatewaySettings: GatewaySettings,
    private val localServerSettings: LocalServerSettings,
    private val routingRules: RoutingRulesDao,
    private val avatars: BotAvatars,
    private val voiceIntros: BotVoiceIntros,
) {
    /** Targets work without the cloud and local server modes, so neither id may exist. */
    val deviceId: String
        get() = gatewaySettings.deviceId ?: localServerSettings.deviceId ?: Build.MODEL

    fun observe() = dao.observe()

    fun observeSecrets() = secrets.changes

    fun getAll(): List<WebhookTarget> = dao.getAll()

    fun get(id: String): WebhookTarget? = dao.get(id)

    fun hasSecret(id: String): Boolean = secrets.has(SecretStore.target(id))

    fun newTarget(): WebhookTarget = WebhookTarget(
        id = NanoIdUtils.randomNanoId(),
        name = "",
        url = "",
        authMode = WebhookAuthMode.DEFAULT,
        enabled = true,
        isDefault = dao.getAll().none { it.isDefault },
        senders = emptyList(),
        prefixes = emptyList(),
        keywords = emptyList(),
        events = DEFAULT_EVENTS,
        createdAt = System.currentTimeMillis(),
    )

    /**
     * @param secret null or blank keeps the stored secret
     * @throws IllegalArgumentException with a message for the user
     */
    fun save(target: WebhookTarget, secret: String?): WebhookTarget {
        val cleaned = target.copy(
            name = target.name.trim().ifEmpty { DEFAULT_NAME },
            url = WebhookUrls.requireValid(target.url),
            senders = clean(target.senders),
            prefixes = clean(target.prefixes),
            keywords = clean(target.keywords),
        )
        val newSecret = secret?.takeIf { it.isNotBlank() }?.let(WebhookSecret::normalize)
        // An imported bot may still lack its secret, and its other settings can be changed anyway.
        require(newSecret != null || hasSecret(target.id) || dao.get(target.id) != null) {
            "Enter the webhook secret"
        }

        // Without its secret a target can't send, so a failure here must not leave the row behind.
        newSecret?.let { secrets.set(SecretStore.target(cleaned.id), it) }
        dao.save(cleaned)
        return cleaned
    }

    /**
     * All or none. Bots may come without a secret, the user enters it later.
     *
     * @param pictures by the id of the bot, null removes the picture
     * @param voiceIntros by the id of the bot. The pair is the audio and its mime type, and null removes it.
     */
    fun saveImported(
        targets: List<WebhookTarget>,
        newSecrets: Map<String, ByteArray>,
        pictures: Map<String, ByteArray?> = emptyMap(),
        voiceIntros: Map<String, Pair<ByteArray, String>?> = emptyMap(),
    ) =
        dao.saveAll(targets) {
            pictures.forEach(avatars::set)
            voiceIntros.forEach { (id, clip) -> this.voiceIntros.set(id, clip?.first, clip?.second) }
            secrets.setAll(newSecrets.mapKeys { (id, _) -> SecretStore.target(id) })
        }

    /** @throws IllegalArgumentException with a message for the user */
    fun setSecret(id: String, secret: String) =
        secrets.set(SecretStore.target(id), WebhookSecret.normalize(secret))

    fun setDefault(id: String) {
        dao.get(id)?.let { dao.save(it.copy(isDefault = true)) }
    }

    fun setEnabled(id: String, enabled: Boolean) {
        dao.get(id)?.let { dao.save(it.copy(enabled = enabled)) }
    }

    fun delete(id: String) {
        dao.delete(id)
        routingRules.deleteForTarget(id)
        secrets.remove(SecretStore.target(id))
    }

    /** A real signed request. The receiver treats it like any other event. */
    suspend fun sendTestPing(target: WebhookTarget): DeliveryResult {
        val event = WebHookEventDTO(
            id = NanoIdUtils.randomNanoId(),
            webhookId = target.id,
            event = WebHookEvent.SystemPing,
            deviceId = deviceId,
            payload = mapOf(
                "test" to true,
                "message" to "Test ping from SMS Gateway (Grok Bot). No reply is needed.",
                "sentAt" to Date(),
            ),
        )
        return deliveries.sendNow(
            target.destination,
            WebHookEvent.SystemPing.value,
            WebhookJson.gson.toJson(event)
        )
    }

    private fun clean(rules: List<String>) =
        rules.map(String::trim).filter(String::isNotEmpty).distinct()

    companion object {
        const val DEFAULT_NAME = "Grok Bot"

        /** Everything a bot can listen to. */
        val EVENTS = listOf(
            WebHookEvent.SmsReceived,
            WebHookEvent.MmsDownloaded,
            WebHookEvent.MmsReceived,
            WebHookEvent.MessageSent,
            WebHookEvent.MessageDelivered,
            WebHookEvent.MessageFailed,
            WebHookEvent.MessageCancelled,
            WebHookEvent.SmsSent,
            WebHookEvent.SmsDelivered,
            WebHookEvent.SmsFailed,
            WebHookEvent.SmsCancelled,
            WebHookEvent.SmsDataReceived,
            WebHookEvent.SystemPing,
            WebHookEvent.AppStarted,
        )

        /** RCS messages are sent as `sms:received` with `source` set to `rcs_notification`. */
        val DEFAULT_EVENTS = listOf(
            WebHookEvent.SmsReceived.value,
            WebHookEvent.MmsDownloaded.value,
        )

        /** The same outgoing state under the older name and the new name. */
        val DUPLICATE_EVENT_PAIRS = listOf(
            WebHookEvent.SmsSent.value to WebHookEvent.MessageSent.value,
            WebHookEvent.SmsDelivered.value to WebHookEvent.MessageDelivered.value,
            WebHookEvent.SmsFailed.value to WebHookEvent.MessageFailed.value,
            WebHookEvent.SmsCancelled.value to WebHookEvent.MessageCancelled.value,
        )

        /** Pairs this list subscribes to twice. A bot that has both gets two requests. */
        fun duplicateEventNames(events: Collection<String>): List<Pair<String, String>> =
            DUPLICATE_EVENT_PAIRS.filter { (legacy, modern) -> legacy in events && modern in events }
    }
}
