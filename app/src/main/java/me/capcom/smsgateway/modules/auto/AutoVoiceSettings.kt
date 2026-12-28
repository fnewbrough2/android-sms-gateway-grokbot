package me.capcom.smsgateway.modules.auto

import me.capcom.smsgateway.modules.gbconfig.ConfigReplyRelay
import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.settings.KeyValueStorage
import me.capcom.smsgateway.modules.settings.get

/**
 * Android Auto voice-reply cards. Off until the user turns them on.
 *
 * The relay address is a setting. The relay key is only in [SecretStore].
 */
class AutoVoiceSettings(
    private val storage: KeyValueStorage,
    private val secrets: SecretStore,
) {
    var enabled: Boolean
        get() = storage.get<Boolean>(ENABLED) ?: false
        set(value) = storage.set(ENABLED, value)

    /** Null when no relay is configured. A trailing slash is never stored. */
    var replyRelayUrl: String?
        get() = storage.get<String>(URL)?.trim()?.trimEnd('/')?.ifEmpty { null }
        set(value) {
            val normalized = value?.trim()?.trimEnd('/')?.ifEmpty { null }
            if (normalized == null) storage.remove(URL) else storage.set(URL, normalized)
        }

    fun replyRelaySecret(): String? = secrets.get(SECRET_NAME)

    fun setReplyRelaySecret(value: String?) {
        if (value.isNullOrEmpty()) secrets.remove(SECRET_NAME) else secrets.set(SECRET_NAME, value)
    }

    fun hasReplyRelaySecret(): Boolean = secrets.has(SECRET_NAME)

    /** Leaves the on/off switch as the user set it. A missing key keeps the key already stored. */
    fun applyImported(relay: ConfigReplyRelay) {
        replyRelayUrl = relay.url
        val secret = relay.secret ?: return
        val bytes = secret.toByteArray()
        try {
            secrets.setAll(mapOf(SECRET_NAME to bytes.copyOf()))
        } finally {
            bytes.fill(0)
        }
    }

    fun activeBotIds(): Set<String> =
        storage.get<String>(ACTIVE)?.split(',')?.filter { it.isNotEmpty() }?.toSet().orEmpty()

    fun rememberBot(botId: String) {
        val ids = activeBotIds() + botId
        storage.set(ACTIVE, ids.joinToString(","))
    }

    fun forgetBot(botId: String) {
        val ids = activeBotIds() - botId
        if (ids.isEmpty()) storage.remove(ACTIVE) else storage.set(ACTIVE, ids.joinToString(","))
    }

    fun clearBots() = storage.remove(ACTIVE)

    companion object {
        const val PREFIX = "android_auto"
        private const val ENABLED = "voice_chat"
        private const val URL = "reply_relay_url"
        private const val ACTIVE = "voice_chat_bots"

        const val KEY_ENABLED = "$PREFIX.$ENABLED"
        const val KEY_URL = "$PREFIX.$URL"
        const val KEY_SECRET = "$PREFIX.reply_relay_secret"

        /** Keystore name. Not a preferences key. */
        const val SECRET_NAME = "android_auto.reply_relay_secret"
    }
}
