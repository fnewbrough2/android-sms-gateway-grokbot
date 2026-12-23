package me.capcom.smsgateway.modules.gbconfig

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Base64

class GbConfigEnvelopeTest {
    private val vector = SharedFiles.vectors.first()

    private fun envelope(text: String): GbConfigEnvelope =
        (GbConfigReader.read(text.toByteArray()) as ConfigPayload.Encrypted).envelope

    private fun changed(change: JsonObject.() -> Unit): String =
        JsonParser.parseString(vector.envelope).asJsonObject.apply(change).toString()

    @Test
    fun `decrypts what the python tool encrypted`() {
        assertEquals(2, SharedFiles.vectors.size)
        SharedFiles.vectors.forEach {
            val plain = envelope(it.envelope).decrypt(it.passphrase)
            assertArrayEquals(it.name, it.plaintext.toByteArray(), plain)

            val config = GbConfigReader.readPlain(plain)
            assertEquals(listOf("atlas", "juno", "hermes"), config.bots.map { bot -> bot.id })
            assertEquals(
                listOf("whk_vector_atlas", "whk_vector_juno", null),
                config.bots.map { bot -> bot.secret?.toByteArray()?.let(::String) }
            )
        }
    }

    @Test
    fun `a wrong passphrase is recognized`() {
        assertThrows(WrongPassphraseException::class.java) {
            envelope(vector.envelope).decrypt("correct horse battery stapler".toCharArray())
        }
    }

    @Test
    fun `a changed file is recognized`() {
        val text = changed {
            val bytes = Base64.getDecoder().decode(this["ciphertext"].asString)
            bytes[10] = (bytes[10].toInt() xor 1).toByte()
            addProperty("ciphertext", Base64.getEncoder().encodeToString(bytes))
        }
        assertThrows(WrongPassphraseException::class.java) { envelope(text).decrypt(vector.passphrase) }
    }

    @Test
    fun `unsafe or unknown parameters are refused`() {
        val changes = mapOf<String, JsonObject.() -> Unit>(
            "too few iterations" to { addProperty("iterations", 1) },
            "endless iterations" to { addProperty("iterations", Int.MAX_VALUE) },
            "no iterations" to { remove("iterations") },
            "another format" to { addProperty("format", "zip") },
            "a newer version" to { addProperty("version", 2) },
            "another kdf" to { addProperty("kdf", "PBKDF2WithHmacSHA1") },
            "another cipher" to { addProperty("cipher", "AES/CBC/PKCS5Padding") },
            "a short salt" to { addProperty("salt", "AAAA") },
            "a long iv" to { addProperty("iv", "AAAAAAAAAAAAAAAAAAAAAA==") },
            "invalid base64" to { addProperty("ciphertext", "not base64!") },
            "nothing but a tag" to { addProperty("ciphertext", "AAAAAAAAAAAAAAAAAAAAAA==") },
            "a missing field" to { remove("salt") },
        )
        changes.forEach { (name, change) ->
            assertThrows(name, GbConfigException::class.java) { envelope(changed(change)) }
        }
    }

    @Test
    fun `an encrypted file can't contain another one`() {
        assertThrows(GbConfigException::class.java) {
            GbConfigReader.readPlain(vector.envelope.toByteArray())
        }
    }
}
