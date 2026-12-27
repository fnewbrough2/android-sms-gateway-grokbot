package me.capcom.smsgateway.modules.gbconfig

import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import me.capcom.smsgateway.modules.gbconfig.GbConfigReader.int
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class WrongPassphraseException : Exception()

/** A `.gbconfig.enc` file: a config encrypted with a key made from a passphrase. */
class GbConfigEnvelope private constructor(
    private val iterations: Int,
    private val salt: ByteArray,
    private val iv: ByteArray,
    private val ciphertext: ByteArray,
) {
    /**
     * Takes about a second on a phone, on purpose. The caller has to wipe the passphrase and the
     * result.
     *
     * @throws WrongPassphraseException also when the file was changed, there is no way to tell
     */
    fun decrypt(passphrase: CharArray): ByteArray = try {
        run(Cipher.DECRYPT_MODE, ciphertext, passphrase, salt, iv, iterations)
    } catch (e: AEADBadTagException) {
        throw WrongPassphraseException()
    }

    fun toJson() = JsonObject().apply {
        val base64 = Base64.getEncoder()
        addProperty("format", FORMAT)
        addProperty("version", VERSION)
        addProperty("kdf", KDF)
        addProperty("iterations", iterations)
        addProperty("salt", base64.encodeToString(salt))
        addProperty("cipher", CIPHER)
        addProperty("iv", base64.encodeToString(iv))
        addProperty("ciphertext", base64.encodeToString(ciphertext))
    }

    companion object {
        const val FORMAT = "gbconfig-enc"
        const val VERSION = 1
        const val KDF = "PBKDF2WithHmacSHA256"
        const val CIPHER = "AES/GCM/NoPadding"
        const val KEY_BITS = 256
        const val SALT_BYTES = 16
        const val IV_BYTES = 12
        const val TAG_BYTES = 16

        /** What new files should use. */
        const val RECOMMENDED_ITERATIONS = 600_000

        /** Same as in `tools/gbconfig_gen.py`. */
        const val MIN_PASSPHRASE = 12

        /** Far fewer is unsafe, far more would block the phone for minutes. */
        private val ITERATIONS = 100_000..2_000_000

        /** As slow as [decrypt]. The caller has to wipe the plaintext and the passphrase. */
        fun encrypt(plaintext: ByteArray, passphrase: CharArray): GbConfigEnvelope {
            require(passphrase.size >= MIN_PASSPHRASE) { "The passphrase is too short" }
            return encrypt(plaintext, passphrase, random(SALT_BYTES), random(IV_BYTES))
        }

        /** Only for test vectors, a salt and an IV must never repeat. */
        internal fun encrypt(plaintext: ByteArray, passphrase: CharArray, salt: ByteArray, iv: ByteArray) =
            GbConfigEnvelope(
                RECOMMENDED_ITERATIONS, salt, iv,
                run(Cipher.ENCRYPT_MODE, plaintext, passphrase, salt, iv, RECOMMENDED_ITERATIONS)
            )

        private fun random(size: Int) = ByteArray(size).also(SecureRandom()::nextBytes)

        private fun run(
            mode: Int,
            input: ByteArray,
            passphrase: CharArray,
            salt: ByteArray,
            iv: ByteArray,
            iterations: Int,
        ): ByteArray {
            val spec = PBEKeySpec(passphrase, salt, iterations, KEY_BITS)
            var key: ByteArray? = null
            try {
                key = SecretKeyFactory.getInstance(KDF).generateSecret(spec).encoded
                val cipher = Cipher.getInstance(CIPHER)
                cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, iv))
                return cipher.doFinal(input)
            } finally {
                key?.fill(0)
                spec.clearPassword()
            }
        }

        fun from(json: JsonObject): GbConfigEnvelope {
            if (json.text("format") != FORMAT) fail("This file has an unknown format")
            if (json.int("version", "") != VERSION) {
                fail("This version of encrypted configs is not supported")
            }
            if (json.text("kdf") != KDF || json.text("cipher") != CIPHER) {
                fail("This file is encrypted in a way the app doesn't support")
            }
            val iterations = json.int("iterations", "")
            if (iterations == null || iterations !in ITERATIONS) {
                fail("iterations must be from ${ITERATIONS.first} to ${ITERATIONS.last}")
            }
            return GbConfigEnvelope(
                iterations = iterations,
                salt = json.bytes("salt") { it == SALT_BYTES },
                iv = json.bytes("iv") { it == IV_BYTES },
                ciphertext = json.bytes("ciphertext") { it > TAG_BYTES },
            )
        }

        private fun JsonObject.text(name: String): String? =
            (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.asString

        private fun JsonObject.bytes(name: String, isValidSize: (Int) -> Boolean): ByteArray = try {
            Base64.getDecoder().decode(text(name)).also { require(isValidSize(it.size)) }
        } catch (e: Exception) {
            fail("The file is damaged: $name")
        }

        private fun fail(message: String): Nothing = throw GbConfigException(message)
    }
}
