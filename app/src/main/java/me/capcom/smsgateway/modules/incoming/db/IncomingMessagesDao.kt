package me.capcom.smsgateway.modules.incoming.db

import androidx.lifecycle.LiveData
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import me.capcom.smsgateway.modules.filter.DropReason

@Dao
interface IncomingMessagesDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(message: IncomingMessage)

    @Query("UPDATE incoming_messages SET dropReason = :dropReason, forwardedTo = :forwardedTo WHERE id IN (:ids)")
    fun setTrace(ids: List<String>, dropReason: DropReason?, forwardedTo: List<String>?)

    @Query("SELECT * FROM incoming_messages ORDER BY createdAt DESC, id DESC LIMIT :limit")
    fun selectLast(limit: Int): LiveData<List<IncomingMessage>>

    @Query(
        """
        SELECT * FROM incoming_messages
        WHERE (:type IS NULL OR
              (:type = 'MMS' AND type IN ('MMS', 'MMS_DOWNLOADED')) OR
              type = :type)
        ORDER BY createdAt DESC, id DESC
        LIMIT :limit
        """
    )
    fun selectLastFiltered(limit: Int, type: String? = null): LiveData<List<IncomingMessage>>

    @Query(
        """
        SELECT COUNT(*)
        FROM incoming_messages
        WHERE (:type IS NULL OR type = :type)
          AND createdAt BETWEEN :from AND :to
          AND (:conversationKey IS NULL OR conversationKey = :conversationKey)
          AND (:sender IS NULL OR sender = :sender COLLATE NOCASE
               OR (sender NOT GLOB '*[A-Za-z]*' AND $SENDER_DIGITS LIKE '%' || :senderDigits))
        """
    )
    suspend fun count(
        type: IncomingMessageType?,
        from: Long,
        to: Long,
        conversationKey: String?,
        sender: String?,
        senderDigits: String?,
    ): Int

    /**
     * @param senderDigits the last 10 digits of [sender], which match a number however it is
     * written. Null for names and short codes, which only match as a whole.
     */
    @Query(
        """
        SELECT *
        FROM incoming_messages
        WHERE (:type IS NULL OR type = :type)
          AND createdAt BETWEEN :from AND :to
          AND (:conversationKey IS NULL OR conversationKey = :conversationKey)
          AND (:sender IS NULL OR sender = :sender COLLATE NOCASE
               OR (sender NOT GLOB '*[A-Za-z]*' AND $SENDER_DIGITS LIKE '%' || :senderDigits))
        ORDER BY createdAt DESC, id DESC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun select(
        type: IncomingMessageType?,
        from: Long,
        to: Long,
        limit: Int,
        offset: Int,
        conversationKey: String?,
        sender: String?,
        senderDigits: String?,
    ): List<IncomingMessage>

    /**
     * What was forwarded or dropped, newest first and without any content. The second copy of a
     * message is left out, because the first one is in the list.
     */
    @Query(
        """
        SELECT sender, createdAt, dropReason, forwardedTo FROM incoming_messages
        WHERE forwardedTo IS NOT NULL OR (dropReason IS NOT NULL AND dropReason != 'Duplicate')
        ORDER BY createdAt DESC, id DESC
        LIMIT :limit
        """
    )
    suspend fun selectTraces(limit: Int): List<IncomingTrace>

    @Query("SELECT MAX(createdAt) FROM incoming_messages WHERE forwardedTo IS NOT NULL")
    suspend fun getLastForwardedAt(): Long?

    @Query("SELECT * FROM incoming_messages WHERE createdAt BETWEEN :from AND :to ORDER BY createdAt")
    fun selectPeriod(from: Long, to: Long): List<IncomingMessage>

    @Query("SELECT * FROM incoming_messages WHERE id = :id LIMIT 1")
    fun selectById(id: String): IncomingMessage?

    @Query(
        """
        SELECT
            COUNT(*) as total,
            COALESCE(SUM(CASE WHEN type = 'SMS' THEN 1 ELSE 0 END), 0) as sms,
            COALESCE(SUM(CASE WHEN type = 'DATA_SMS' THEN 1 ELSE 0 END), 0) as dataSms,
            COALESCE(SUM(CASE WHEN type = 'MMS' OR type = 'MMS_DOWNLOADED' THEN 1 ELSE 0 END), 0) as mms,
            COALESCE(SUM(CASE WHEN type = 'RCS' THEN 1 ELSE 0 END), 0) as rcs
        FROM incoming_messages
        """
    )
    fun getStats(): LiveData<IncomingMessageTotals>

    @Query(
        """
            DELETE FROM incoming_messages
            WHERE type IN (:types) AND createdAt BETWEEN :from and :to 
        """
    )
    fun delete(from: Long, to: Long, types: Set<IncomingMessageType>)

    @Query("DELETE FROM incoming_messages WHERE createdAt < :until")
    suspend fun truncate(until: Long)

    companion object {
        private const val SENDER_DIGITS =
            "REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(sender, ' ', ''), '-', ''), '(', ''), ')', ''), '.', '')"
    }
}
