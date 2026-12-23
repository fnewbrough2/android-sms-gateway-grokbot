package me.capcom.smsgateway.modules.gbconfig

import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode

/** The message is for the user. It must never contain a secret or quote the file at large. */
class GbConfigException(message: String) : Exception(message)

/** Null means that the file says nothing about it, so an import leaves it as it is. */
data class GbConfig(
    val bots: List<ConfigBot>,
    val filters: ConfigFilters?,
) {
    fun wipe() = bots.forEach { it.secret?.wipe() }
}

data class ConfigBot(
    val id: String?,
    val name: String?,
    val prefix: ConfigPrefix?,
    val url: String,
    val authMode: WebhookAuthMode?,
    val enabled: Boolean?,
    val isDefault: Boolean?,
    val secret: ConfigSecret?,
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
)

/** A webhook secret on its way from the file to the Keystore. */
class ConfigSecret(private val bytes: ByteArray) {
    fun toByteArray(): ByteArray = bytes

    fun wipe() = bytes.fill(0)

    override fun toString() = "***"
}
