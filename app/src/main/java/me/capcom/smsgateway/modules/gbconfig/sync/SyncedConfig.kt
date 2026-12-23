package me.capcom.smsgateway.modules.gbconfig.sync

import java.security.MessageDigest

enum class ConfigSource { Folder, Url, Other }

/** The exact bytes that were found, so the user reviews the same config that was compared. */
class SyncedConfig(val source: ConfigSource, private val content: ByteArray) {
    val sha256: String = sha256(content)

    /** The receiver has to wipe it. */
    fun copyContent(): ByteArray = content.copyOf()

    /** A config without encryption can contain keys. */
    fun wipe() = content.fill(0)

    companion object {
        fun sha256(content: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(content)
            .joinToString("") { "%02x".format(it) }
    }
}
