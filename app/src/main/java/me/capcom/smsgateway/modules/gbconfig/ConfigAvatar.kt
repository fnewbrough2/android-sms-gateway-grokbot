package me.capcom.smsgateway.modules.gbconfig

import me.capcom.smsgateway.modules.avatars.AvatarImages
import java.util.Base64

/**
 * The picture of a bot in a config.
 *
 * @property image null when the bot has to have none
 */
class ConfigAvatar(val image: ByteArray?) {
    /** For the config. Only for a [image] that the app stored, which is always WebP. */
    fun toDataUri(): String =
        if (image == null) "" else "data:image/webp;base64," + Base64.getEncoder().encodeToString(image)

    override fun toString() = if (image == null) "none" else "${image.size} bytes"

    companion object {
        private val HEADER = Regex("data:image/(webp|jpeg|png);base64,")

        /** @throws GbConfigException without the content of the picture */
        fun parse(uri: String, path: String): ConfigAvatar {
            if (uri.isEmpty()) return ConfigAvatar(null)
            val header = HEADER.matchAt(uri, 0)
                ?: fail("$path must be a data URI with a WebP, JPEG or PNG image in base64")
            val type = header.groupValues[1]
            val encoded = uri.substring(header.range.last + 1)
            if (encoded.length > (AvatarImages.MAX_BYTES + 2) / 3 * 4) fail("$path is larger than $MAX_KB KB")
            // The decoder also takes a text without padding, which the schema doesn't allow.
            if (encoded.length % 4 != 0) fail("$path is not valid base64")
            val image = try {
                Base64.getDecoder().decode(encoded)
            } catch (_: IllegalArgumentException) {
                fail("$path is not valid base64")
            }
            if (image.size > AvatarImages.MAX_BYTES) fail("$path is larger than $MAX_KB KB")
            if (!isType(image, type)) fail("$path is not a $type image")
            return ConfigAvatar(image)
        }

        private const val MAX_KB = AvatarImages.MAX_BYTES / 1024

        private fun isType(image: ByteArray, type: String): Boolean {
            val start = String(image, 0, minOf(image.size, 12), Charsets.ISO_8859_1)
            return when (type) {
                "webp" -> start.startsWith("RIFF") && start.startsWith("WEBP", 8)
                "jpeg" -> start.startsWith("\u00FF\u00D8\u00FF")
                else -> start.startsWith("\u0089PNG\r\n\u001A\n")
            }
        }

        private fun fail(message: String): Nothing = throw GbConfigException(message)
    }
}
