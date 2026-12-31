package me.capcom.smsgateway.modules.gbconfig

import me.capcom.smsgateway.modules.filter.UnmatchedPolicy
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode

/** The message is for the user. It must never contain a secret or quote the file at large. */
class GbConfigException(message: String) : Exception(message)

/** Null means that the file says nothing about it, so an import leaves it as it is. */
data class GbConfig(
    val bots: List<ConfigBot>,
    val filters: ConfigFilters?,
    /**
     * Null when the file says nothing about routing, so an import leaves the rules on the phone
     * as they are. An empty list adds nothing and still deletes nothing.
     */
    val routes: List<ConfigRoute>? = null,
    /** Null when the file says nothing about the voice-reply relay, so an import leaves it. */
    val replyRelay: ConfigReplyRelay? = null,
    /** Notes that do not stop the import. Empty when the file has none. */
    val warnings: List<String> = emptyList(),
) {
    fun wipe() {
        bots.forEach { it.secret?.wipe() }
        replyRelay?.secret?.wipe()
    }
}

/** Where a spoken Android Auto reply is picked up. [secret] is null when the file doesn't set one. */
data class ConfigReplyRelay(
    val url: String,
    val secret: ConfigSecret?,
)

/** One contact or group routed to the bot with [botId]. */
data class ConfigRoute(
    /** [me.capcom.smsgateway.modules.routing.db.RoutingRule.KIND_CONTACT] or KIND_GROUP. */
    val kind: String,
    val botId: String,
    val phone: String?,
    val label: String?,
    val title: String?,
    val conversationKey: String?,
    val enabled: Boolean?,
)

data class ConfigBot(
    val id: String?,
    val name: String?,
    val prefix: ConfigPrefix?,
    val url: String,
    val authMode: WebhookAuthMode?,
    val enabled: Boolean?,
    val isDefault: Boolean?,
    val secret: ConfigSecret?,
    val autoReplyEnabled: Boolean? = null,
    val maxDeliveriesPerHour: Int? = null,
    val coalesceWindowSeconds: Int? = null,
    val includeRecent: Boolean? = null,
    val maxBodyBytes: Int? = null,
    val senders: List<String>? = null,
    val keywords: List<String>? = null,
    /** With it, the bot has exactly [prefix] and these. */
    val morePrefixes: List<String>? = null,
    /** Values of [me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent]. */
    val events: List<String>? = null,
    val avatar: ConfigAvatar? = null,
    /** Null when the file says nothing about it, so an import leaves the introduction on the phone. */
    val voiceIntro: ConfigVoiceIntro? = null,
)

/** @property value null when the bot has to have no prefix */
data class ConfigPrefix(val value: String?) {
    companion object {
        /** `Atlas:`, `atlas :` and `atlas` name the same bot. */
        fun normalize(prefix: String): String = prefix.trim().trimEnd(':').trimEnd().lowercase()
    }
}

data class ConfigFilters(
    val allowedSenders: List<String>?,
    val dropOneTimeCodes: Boolean?,
    val dedupWindowSeconds: Int?,
    /** Null leaves the phone's unmatched-message policy as it is. */
    val unmatchedPolicy: UnmatchedPolicy? = null,
    /** Null leaves the outbound-echo guard as it is. */
    val ignoreSelfEcho: Boolean? = null,
    /**
     * Null when the file says nothing about webhook filter rules, so an import leaves them.
     * An empty list adds nothing and still deletes nothing.
     */
    val rules: List<ConfigFilterRule>? = null,
    val blockedSenders: List<String>? = null,
    val blockedKeywords: List<String>? = null,
    val requiredPrefixes: List<String>? = null,
    val requiredKeywords: List<String>? = null,
    val dropShortCodes: Boolean? = null,
)

/** One blocklist or allowlist entry. [action] and [match] use the webhook filter constants. */
data class ConfigFilterRule(
    val action: String,
    val match: String,
    val value: String,
    val label: String?,
    val enabled: Boolean?,
)

/** A webhook secret on its way from the file to the Keystore. */
class ConfigSecret(private val bytes: ByteArray) {
    fun toByteArray(): ByteArray = bytes

    fun wipe() = bytes.fill(0)

    override fun toString() = "***"
}
