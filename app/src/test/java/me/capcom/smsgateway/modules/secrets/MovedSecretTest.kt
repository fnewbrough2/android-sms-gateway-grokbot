package me.capcom.smsgateway.modules.secrets

import android.content.Context
import android.content.SharedPreferences
import me.capcom.smsgateway.modules.encryption.EncryptionSettings
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.localserver.LocalServerSettings
import me.capcom.smsgateway.modules.settings.PreferencesStorage
import me.capcom.smsgateway.testing.GatewayRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MovedSecretTest {
    @get:Rule
    val gateway = GatewayRule()

    private val preferences get() = gateway.get<SharedPreferences>()

    /** As version 1.2.0 left them. */
    private fun useOldInstall() {
        preferences.edit()
            .putInt("encryption.version", 1)
            .putString("encryption.passphrase", "old passphrase")
            .putString("localserver.PASSWORD", "old_password")
            .putString("localserver.JWT_SECRET", "old_jwt_secret")
            .putString("gateway.private_token", "old_private")
            .putString(
                "gateway.REGISTRATION_INFO",
                """{"id":"device-1","token":"old_token","login":"user","password":"old_login"}"""
            )
            .commit()
    }

    private fun check() {
        assertEquals("old passphrase", gateway.get<EncryptionSettings>().passphrase)
        val local = gateway.get<LocalServerSettings>()
        assertEquals("old_password", local.password)
        assertEquals("old_jwt_secret", local.jwtSecret)
        val cloud = gateway.get<GatewaySettings>()
        assertEquals("old_private", cloud.privateToken)
        assertEquals("device-1", cloud.deviceId)
        assertEquals("old_token", cloud.registrationInfo?.token)
        assertEquals("old_login", cloud.password)
    }

    @Test
    fun `an update keeps every secret and leaves no plain text`() {
        useOldInstall()

        check()
        check()

        assertFalse(preferences.all.toString(), "old" in preferences.all.toString())
        val files = gateway.context.dataDir.resolve("shared_prefs").listFiles().orEmpty()
        assertTrue(files.any { it.name == "secrets.xml" })
        files.forEach { file ->
            listOf("old passphrase", "old_").forEach { assertFalse(file.path, it in file.readText()) }
        }
    }

    @Test
    fun `secrets stay in use when the keystore is broken`() {
        useOldInstall()
        val broken = SecretStore(
            gateway.context.getSharedPreferences("broken", Context.MODE_PRIVATE),
            object : SecretCipher {
                override fun encrypt(plaintext: ByteArray, context: ByteArray) = error("no key")
                override fun decrypt(blob: ByteArray, context: ByteArray) = error("no key")
            }
        )
        fun local() = LocalServerSettings(PreferencesStorage(preferences, "localserver"), broken)

        assertEquals("old_password", local().password)
        assertEquals("old_password", local().password)

        local().password = "new_password"
        assertEquals("new_password", local().password)

        val generated = LocalServerSettings(PreferencesStorage(preferences, "other"), broken).password
        assertEquals(
            generated,
            LocalServerSettings(PreferencesStorage(preferences, "other"), broken).password
        )
    }

    @Test
    fun `an encrypted copy that can't be read back doesn't replace the plain text`() {
        useOldInstall()
        val lossy = SecretStore(
            gateway.context.getSharedPreferences("lossy", Context.MODE_PRIVATE),
            object : SecretCipher {
                override fun encrypt(plaintext: ByteArray, context: ByteArray) = plaintext
                override fun decrypt(blob: ByteArray, context: ByteArray) = error("key is gone")
            }
        )

        assertEquals(
            "old passphrase",
            EncryptionSettings(PreferencesStorage(preferences, "encryption"), lossy).passphrase
        )
        assertTrue(preferences.contains("encryption.passphrase"))
    }

    @Test
    fun `an empty passphrase means none`() {
        preferences.edit().putString("encryption.passphrase", "").commit()
        val settings = gateway.get<EncryptionSettings>()
        assertNull(settings.passphrase)

        settings.passphrase = "set"
        assertEquals("set", gateway.get<EncryptionSettings>().passphrase)
        settings.passphrase = ""
        assertNull(gateway.get<EncryptionSettings>().passphrase)
    }

    @Test
    fun `generated logins are kept until they are changed`() {
        val local = gateway.get<LocalServerSettings>()
        val password = local.password
        val jwtSecret = local.jwtSecret

        assertEquals(password, gateway.get<LocalServerSettings>().password)
        assertEquals(jwtSecret, gateway.get<LocalServerSettings>().jwtSecret)
        assertNotEquals(jwtSecret, local.regenerateJwtSecret())
        assertNotEquals(jwtSecret, gateway.get<LocalServerSettings>().jwtSecret)
        assertFalse(password in preferences.all.toString())
    }

    @Test
    fun `unregistering removes the login`() {
        useOldInstall()
        gateway.get<GatewaySettings>().registrationInfo = null

        assertNull(gateway.get<GatewaySettings>().registrationInfo)
        assertFalse(gateway.get<SecretStore>().has(SecretStore.CLOUD_REGISTRATION))
    }
}
