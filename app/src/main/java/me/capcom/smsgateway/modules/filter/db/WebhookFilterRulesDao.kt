package me.capcom.smsgateway.modules.filter.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

@Dao
interface WebhookFilterRulesDao {
    @Query("SELECT * FROM webhook_filter ORDER BY createdAt, id")
    fun getAll(): List<WebhookFilterRule>

    @Query("SELECT * FROM webhook_filter WHERE id = :id")
    fun get(id: String): WebhookFilterRule?

    @Upsert
    fun upsert(rule: WebhookFilterRule)

    @Query("DELETE FROM webhook_filter WHERE id = :id")
    fun delete(id: String)

    @Transaction
    fun saveAll(rules: List<WebhookFilterRule>) {
        rules.forEach(::upsert)
    }
}
