package me.capcom.smsgateway.testing

import me.capcom.smsgateway.modules.secrets.AesGcmCipher
import javax.crypto.KeyGenerator

/** The production cipher with a key in memory, because Robolectric has no Android Keystore. */
class TestCipher : AesGcmCipher(
    KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().let { key -> { key } }
)
