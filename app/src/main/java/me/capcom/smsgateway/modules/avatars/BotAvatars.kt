package me.capcom.smsgateway.modules.avatars

import android.graphics.Bitmap
import android.util.LruCache
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import me.capcom.smsgateway.modules.avatars.db.AvatarVersion
import me.capcom.smsgateway.modules.avatars.db.BotAvatar
import me.capcom.smsgateway.modules.avatars.db.BotAvatarsDao
import java.security.MessageDigest

/** The pictures of the bots, by the id of the bot. Bots without one have no entry. */
class BotAvatars(private val dao: BotAvatarsDao) {
    /** By the content, so nothing in it can be out of date. */
    private val cache = object : LruCache<String, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun observe(): Flow<Map<String, Bitmap>> = dao.observeVersions().map(::load)

    fun getAll(): Map<String, Bitmap> = load(dao.getVersions())

    /** The stored file. */
    fun getImage(botId: String): ByteArray? = dao.getImage(botId)

    /** @param image from [AvatarImages.normalize], or null to remove the picture */
    fun set(botId: String, image: ByteArray?) {
        if (image == null) dao.delete(botId) else dao.upsert(BotAvatar(botId, image, digest(image)))
    }

    /** For the car, which can't draw initials itself. */
    fun initials(name: String, seed: String): Bitmap {
        val drawable = InitialsDrawable(name, seed)
        return cached("${drawable.color}:${drawable.initials}", drawable::toBitmap)!!
    }

    private fun load(versions: List<AvatarVersion>): Map<String, Bitmap> = buildMap {
        versions.forEach { (botId, digest) ->
            cached(digest) { dao.getImage(botId)?.let(AvatarImages::decode) }?.let { put(botId, it) }
        }
    }

    private fun cached(key: String, create: () -> Bitmap?): Bitmap? =
        cache.get(key) ?: create()?.also { cache.put(key, it) }

    private fun digest(image: ByteArray) = MessageDigest.getInstance("SHA-256").digest(image)
        .joinToString("") { "%02x".format(it) }

    private companion object {
        /** About 60 pictures. A config has at most 50 bots. */
        const val CACHE_BYTES = 4 * 1024 * 1024
    }
}
