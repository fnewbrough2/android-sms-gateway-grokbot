package me.capcom.smsgateway.modules.encryption.providers

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import me.capcom.smsgateway.modules.encryption.EncryptionSettings
import me.capcom.smsgateway.modules.secrets.KeystoreCipher
import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.settings.PreferencesStorage
import java.util.UUID

/** Settings of their own for every call, so a test can have two passphrases. */
internal fun encryptionSettings(passphrase: String): EncryptionSettings {
    fun preferences() = InstrumentationRegistry.getInstrumentation().targetContext
        .getSharedPreferences("test-${UUID.randomUUID()}", Context.MODE_PRIVATE)
    return EncryptionSettings(
        PreferencesStorage(preferences(), "encryption"),
        SecretStore(preferences(), KeystoreCipher()),
    ).also { it.passphrase = passphrase }
}
