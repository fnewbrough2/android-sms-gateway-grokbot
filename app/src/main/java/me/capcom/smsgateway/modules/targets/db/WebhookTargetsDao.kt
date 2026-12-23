package me.capcom.smsgateway.modules.targets.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface WebhookTargetsDao {
    /** In the order they were added, so the list doesn't jump when another bot becomes default. */
    @Query("SELECT * FROM webhook_target ORDER BY createdAt, id")
    fun observe(): Flow<List<WebhookTarget>>

    @Query("SELECT * FROM webhook_target ORDER BY isDefault DESC, createdAt")
    fun getAll(): List<WebhookTarget>

    @Query("SELECT * FROM webhook_target WHERE id = :id")
    fun get(id: String): WebhookTarget?

    @Upsert
    fun upsert(target: WebhookTarget)

    @Query("UPDATE webhook_target SET isDefault = 0 WHERE id != :id")
    fun clearDefaultExcept(id: String)

    @Query("DELETE FROM webhook_target WHERE id = :id")
    fun delete(id: String)

    /** Keeps at most one default target. */
    @Transaction
    fun save(target: WebhookTarget) {
        upsert(target)
        if (target.isDefault) clearDefaultExcept(target.id)
    }

    /** All or none, also when [andThen] fails. */
    @Transaction
    fun saveAll(targets: List<WebhookTarget>, andThen: () -> Unit) {
        targets.forEach(::save)
        andThen()
    }
}
