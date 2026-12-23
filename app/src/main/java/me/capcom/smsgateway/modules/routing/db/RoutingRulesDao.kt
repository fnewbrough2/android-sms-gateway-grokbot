package me.capcom.smsgateway.modules.routing.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface RoutingRulesDao {
    @Query("SELECT * FROM routing_rule ORDER BY createdAt, id")
    fun observe(): Flow<List<RoutingRule>>

    @Query("SELECT * FROM routing_rule ORDER BY createdAt, id")
    fun getAll(): List<RoutingRule>

    @Query("SELECT * FROM routing_rule WHERE id = :id")
    fun get(id: String): RoutingRule?

    @Upsert
    fun upsert(rule: RoutingRule)

    @Query("DELETE FROM routing_rule WHERE id = :id")
    fun delete(id: String)

    @Query("DELETE FROM routing_rule WHERE targetBotId = :targetBotId")
    fun deleteForTarget(targetBotId: String)

    @Transaction
    fun saveAll(rules: List<RoutingRule>) {
        rules.forEach(::upsert)
    }
}
