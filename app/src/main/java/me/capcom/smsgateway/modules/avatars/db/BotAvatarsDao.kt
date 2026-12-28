package me.capcom.smsgateway.modules.avatars.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface BotAvatarsDao {
    @Query("SELECT botId, digest FROM bot_avatar")
    fun observeVersions(): Flow<List<AvatarVersion>>

    @Query("SELECT botId, digest FROM bot_avatar")
    fun getVersions(): List<AvatarVersion>

    @Query("SELECT image FROM bot_avatar WHERE botId = :botId")
    fun getImage(botId: String): ByteArray?

    @Upsert
    fun upsert(avatar: BotAvatar)

    @Query("DELETE FROM bot_avatar WHERE botId = :botId")
    fun delete(botId: String)
}
