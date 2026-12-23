package me.capcom.smsgateway.modules.gbconfig

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Test data that `tools/test_gbconfig_gen.py` checks as well. */
object SharedFiles {
    class Vector(json: JsonObject) {
        val name: String = json["name"].asString
        val passphrase: CharArray get() = passphraseText.toCharArray()
        val plaintext: String = json["plaintext"].asString
        val envelope: String = json["envelope"].toString()
        private val passphraseText = json["passphrase"].asString
    }

    val vectors: List<Vector> = json("vectors.json").asJsonArray.map { Vector(it.asJsonObject) }

    /** Name and content. */
    fun cases(kind: String): List<Pair<String, String>> =
        (json("cases.json").asJsonObject[kind] as JsonArray).map {
            it.asJsonObject["name"].asString to it.asJsonObject["config"].toString()
        }

    fun bytes(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/gbconfig/$name")).use { it.readBytes() }

    private fun json(name: String) = JsonParser.parseString(String(bytes(name)))
}
