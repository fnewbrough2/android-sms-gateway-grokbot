package me.capcom.smsgateway.modules.localserver

import com.aventrix.jnanoid.jnanoid.NanoIdUtils
import me.capcom.smsgateway.modules.secrets.MovedSecret
import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.settings.KeyValueStorage
import me.capcom.smsgateway.modules.settings.get

class LocalServerSettings(
    private val storage: KeyValueStorage,
    secrets: SecretStore,
) {
    private val storedPassword =
        MovedSecret(secrets, SecretStore.LOCAL_PASSWORD, storage, PASSWORD)
    private val storedJwtSecret =
        MovedSecret(secrets, SecretStore.LOCAL_JWT_SECRET, storage, JWT_SECRET)

    init {
        storedPassword.move()
        storedJwtSecret.move()
    }

    var enabled: Boolean
        get() = storage.get<Boolean>(ENABLED) ?: false
        set(value) = storage.set(ENABLED, value)

    var deviceId: String?
        get() = storage.get<String?>(DEVICE_ID)
        set(value) = storage.set(DEVICE_ID, value)

    val port: Int
        get() = storage.get<Int>(PORT) ?: 8080

    val username: String
        get() = storage.get<String?>(USERNAME)
            ?: "sms"
    var password: String
        get() = storedPassword.getOrCreate { randomId(8) }
        set(value) {
            storedPassword.value = value
        }

    val jwtSecret: String
        get() = storedJwtSecret.getOrCreate { randomId(48) }

    var jwtTtlSeconds: Long
        get() = storage.get<Long>(JWT_TTL_SECONDS) ?: (24L * 60L * 60L)
        set(value) = storage.set(JWT_TTL_SECONDS, value)

    fun regenerateJwtSecret(): String = randomId(48).also { storedJwtSecret.value = it }

    private fun randomId(length: Int): String = NanoIdUtils.randomNanoId(
        NanoIdUtils.DEFAULT_NUMBER_GENERATOR,
        NanoIdUtils.DEFAULT_ALPHABET,
        length
    )

    companion object {
        private const val ENABLED = "ENABLED"

        private const val DEVICE_ID = "DEVICE_ID"
        private const val PORT = "PORT"
        private const val USERNAME = "USERNAME"
        const val PASSWORD = "PASSWORD"
        private const val JWT_SECRET = "JWT_SECRET"
        private const val JWT_TTL_SECONDS = "JWT_TTL_SECONDS"

        const val MAX_JWT_TTL_SECONDS: Long = 365L * 24L * 60L * 60L
    }
}