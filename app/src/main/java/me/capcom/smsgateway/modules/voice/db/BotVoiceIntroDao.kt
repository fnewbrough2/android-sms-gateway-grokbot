package me.capcom.smsgateway.modules.voice.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface BotVoiceIntroDao {
    @Query("SELECT botId FROM bot_voice_intro")
    fun observeIds(): Flow<List<String>>

    @Query("SELECT * FROM bot_voice_intro WHERE botId = :botId")
    fun get(botId: String): BotVoiceIntro?

    @Upsert
    fun upsert(intro: BotVoiceIntro)

    @Query("DELETE FROM bot_voice_intro WHERE botId = :botId")
    fun delete(botId: String)
}
