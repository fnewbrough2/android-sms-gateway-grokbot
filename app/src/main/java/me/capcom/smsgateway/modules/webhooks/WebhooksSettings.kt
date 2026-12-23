package me.capcom.smsgateway.modules.webhooks

import com.aventrix.jnanoid.jnanoid.NanoIdUtils
import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.settings.Exporter
import me.capcom.smsgateway.modules.settings.Importer
import me.capcom.smsgateway.modules.settings.KeyValueStorage
import me.capcom.smsgateway.modules.settings.get
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookSecret

class WebhooksSettings(
    private val storage: KeyValueStorage,
    private val secrets: SecretStore,
) : Exporter, Importer {
    val internetRequired: Boolean
        get() = storage.get<Boolean>(INTERNET_REQUIRED) ?: true

    val retryCount: Int
        get() = storage.get<Int>(RETRY_COUNT) ?: 15

    /** Used by every webhook that has no auth mode of its own. */
    var authMode: WebhookAuthMode
        get() = WebhookAuthMode.parse(storage.get<String>(AUTH_MODE)) ?: WebhookAuthMode.DEFAULT
        set(value) = storage.set(AUTH_MODE, value.name)

    /** Used by every webhook that has no secret of its own. */
    var defaultSecret: String?
        get() {
            migratePlaintextKey()
            return secrets.get(SecretStore.DEFAULT_WEBHOOK)
        }
        set(value) {
            storage.remove(SIGNING_KEY)
            secrets.set(SecretStore.DEFAULT_WEBHOOK, value)
        }

    /**
     * Signing modes get a random key when none is set, as upstream does. A bearer token is always
     * issued by the receiver, so there is nothing useful to generate.
     */
    fun defaultSecretFor(mode: WebhookAuthMode): String? =
        defaultSecret ?: when (mode) {
            WebhookAuthMode.BEARER -> null
            else -> NanoIdUtils.randomNanoId(
                NanoIdUtils.DEFAULT_NUMBER_GENERATOR,
                NanoIdUtils.DEFAULT_ALPHABET,
                32
            ).also { defaultSecret = it }
        }

    /** Upstream kept the key in the plain settings file. */
    private fun migratePlaintextKey() {
        val plaintext = storage.get<String>(SIGNING_KEY) ?: return
        if (!secrets.has(SecretStore.DEFAULT_WEBHOOK)) {
            secrets.set(SecretStore.DEFAULT_WEBHOOK, plaintext)
        }
        storage.remove(SIGNING_KEY)
    }

    companion object {
        const val INTERNET_REQUIRED = "internet_required"
        const val RETRY_COUNT = "retry_count"
        const val SIGNING_KEY = "signing_key"
        const val AUTH_MODE = "auth_mode"
    }

    override fun export(): Map<String, *> {
        return mapOf(
            INTERNET_REQUIRED to internetRequired,
            RETRY_COUNT to retryCount,
            AUTH_MODE to authMode.name,
        )
    }

    override fun import(data: Map<String, *>): Boolean {
        return data.map { (key, value) ->
            when (key) {
                INTERNET_REQUIRED -> {
                    val newValue = value?.toString()?.toBoolean()
                    val changed = this.internetRequired != (newValue ?: true)

                    storage.set(key, newValue)

                    changed
                }

                RETRY_COUNT -> {
                    val retryCount = value?.toString()?.toFloat()?.toInt() ?: 15
                    if (retryCount != null && retryCount < 1) {
                        throw IllegalArgumentException("Retry count must be >= 1")
                    }

                    val changed = this.retryCount != retryCount

                    storage.set(key, retryCount?.toString())

                    changed
                }

                SIGNING_KEY -> {
                    val newValue = value?.toString()?.let(WebhookSecret::normalize)
                    val changed = this.defaultSecret != newValue

                    this.defaultSecret = newValue

                    changed
                }

                AUTH_MODE -> {
                    val newValue = when (value) {
                        null -> WebhookAuthMode.DEFAULT
                        else -> requireNotNull(WebhookAuthMode.parse(value.toString())) {
                            "Unknown auth mode"
                        }
                    }
                    val changed = this.authMode != newValue

                    this.authMode = newValue

                    changed
                }

                else -> false
            }
        }.any { it }
    }
}