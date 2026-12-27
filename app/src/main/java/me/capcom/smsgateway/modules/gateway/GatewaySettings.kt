package me.capcom.smsgateway.modules.gateway

import me.capcom.smsgateway.modules.secrets.MovedSecret
import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.settings.Exporter
import me.capcom.smsgateway.modules.settings.Importer
import me.capcom.smsgateway.modules.settings.KeyValueStorage
import me.capcom.smsgateway.modules.settings.ValueSerializer
import me.capcom.smsgateway.modules.settings.get

class GatewaySettings(
    private val storage: KeyValueStorage,
    secrets: SecretStore,
) : Exporter, Importer {
    private val serializer = ValueSerializer()

    /** Has the device token and the account password. */
    private val storedRegistration =
        MovedSecret(secrets, SecretStore.CLOUD_REGISTRATION, storage, REGISTRATION_INFO)
    private val storedPrivateToken =
        MovedSecret(secrets, SecretStore.CLOUD_PRIVATE_TOKEN, storage, PRIVATE_TOKEN)

    init {
        storedRegistration.move()
        storedPrivateToken.move()
    }

    enum class NotificationChannel {
        AUTO,
        SSE_ONLY,
    }

    /** On until the user turns it off. */
    var enabled: Boolean
        get() = storage.get<Boolean>(ENABLED) ?: true
        set(value) = storage.set(ENABLED, value)

    /**
     * Cloud was off by default before. An update must not turn it on for somebody who never chose
     * it, so this has to run at every start, before anything reads [enabled].
     */
    fun settleDefault(isNewInstall: Boolean) {
        if (storage.get<Boolean>(ENABLED) == null) enabled = isNewInstall
    }

    val deviceId: String?
        get() = registrationInfo?.id

    var registrationInfo: GatewayApi.DeviceRegisterResponse?
        get() = storedRegistration.value?.let {
            serializer.deserialize(it, GatewayApi.DeviceRegisterResponse::class.java)
        }
        set(value) {
            storedRegistration.value = value?.let(serializer::serialize)
        }

    var fcmToken: String?
        get() = storage.get(FCM_TOKEN)
        set(value) = storage.set(FCM_TOKEN, value)

    var pushTokenType: String?
        get() = storage.get(PUSH_TOKEN_TYPE)
        set(value) = storage.set(PUSH_TOKEN_TYPE, value)

    val username: String?
        get() = registrationInfo?.login
    val password: String?
        get() = registrationInfo?.password
    val hasPassword: Boolean
        get() = registrationInfo?.password != null

    fun clearPassword() {
        registrationInfo = registrationInfo?.copy(password = null)
    }

    val serverUrl: String
        get() = storage.get<String?>(CLOUD_URL) ?: PUBLIC_URL
    var privateToken: String? by storedPrivateToken::value

    val notificationChannel: NotificationChannel
        get() = storage.get<NotificationChannel>(NOTIFICATION_CHANNEL) ?: NotificationChannel.AUTO

    /** Server events arrive over the SSE stream unless a Firebase token is active. */
    val usesSse: Boolean
        get() = notificationChannel == NotificationChannel.SSE_ONLY || fcmToken == null

    companion object {
        private const val REGISTRATION_INFO = "REGISTRATION_INFO"
        private const val ENABLED = "ENABLED"
        private const val FCM_TOKEN = "fcm_token"
        private const val PUSH_TOKEN_TYPE = "push_token_type"

        const val CLOUD_URL = "cloud_url"
        const val PRIVATE_TOKEN = "private_token"
        private const val NOTIFICATION_CHANNEL = "notification_channel"

        const val PUBLIC_URL = "https://api.sms-gate.app/mobile/v1"
    }

    override fun export(): Map<String, *> {
        return mapOf(
            CLOUD_URL to serverUrl,
            NOTIFICATION_CHANNEL to notificationChannel.name,
        )
    }

    override fun import(data: Map<String, *>): Boolean {
        return data.map {
            when (it.key) {
                CLOUD_URL -> {
                    val url = it.value?.toString() ?: PUBLIC_URL
                    if (url != null && !url.startsWith("https://")) {
                        throw IllegalArgumentException("url must start with https://")
                    }

                    val changed = serverUrl != url

                    storage.set(it.key, url)

                    changed
                }

                PRIVATE_TOKEN -> {
                    val newValue = it.value?.toString()?.ifEmpty { null }
                    val changed = privateToken != newValue

                    privateToken = newValue

                    changed
                }

                NOTIFICATION_CHANNEL -> {
                    val newValue = it.value?.let { NotificationChannel.valueOf(it.toString()) }
                        ?: NotificationChannel.AUTO
                    val changed = notificationChannel != newValue

                    storage.set(it.key, newValue.name)

                    changed
                }

                else -> false
            }
        }.any { it }
    }
}