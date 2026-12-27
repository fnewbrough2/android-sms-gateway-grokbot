package me.capcom.smsgateway.modules.incoming.repositories

import androidx.lifecycle.LiveData
import androidx.lifecycle.distinctUntilChanged
import me.capcom.smsgateway.modules.filter.DropReason
import me.capcom.smsgateway.modules.filter.SenderMatcher
import me.capcom.smsgateway.modules.incoming.db.IncomingMessage
import me.capcom.smsgateway.modules.incoming.db.IncomingMessageTotals
import me.capcom.smsgateway.modules.incoming.db.IncomingMessageType
import me.capcom.smsgateway.modules.incoming.db.IncomingMessagesDao
import me.capcom.smsgateway.modules.incoming.db.IncomingTrace
import me.capcom.smsgateway.modules.routing.PhoneNumbers

class IncomingMessagesRepository(private val dao: IncomingMessagesDao) {
    fun selectLast(limit: Int): LiveData<List<IncomingMessage>> =
        dao.selectLast(limit).distinctUntilChanged()

    fun selectLast(limit: Int, type: IncomingMessageType? = null): LiveData<List<IncomingMessage>> =
        dao.selectLastFiltered(limit, type?.name).distinctUntilChanged()

    suspend fun count(
        type: IncomingMessageType?,
        from: Long,
        to: Long,
        conversationKey: String? = null,
        sender: String? = null,
    ): Int = dao.count(type, from, to, conversationKey, sender, sender?.let(::lastDigits))

    suspend fun select(
        type: IncomingMessageType?,
        from: Long,
        to: Long,
        limit: Int,
        offset: Int,
        conversationKey: String? = null,
        sender: String? = null,
    ): List<IncomingMessage> = dao.select(
        type, from, to, limit, offset, conversationKey, sender, sender?.let(::lastDigits)
    )

    private fun lastDigits(sender: String): String? =
        PhoneNumbers.digits(sender).takeIf { SenderMatcher.isPhone(sender) && it.length >= 10 }?.takeLast(10)

    suspend fun selectTraces(limit: Int): List<IncomingTrace> = dao.selectTraces(limit)

    suspend fun getLastForwardedAt(): Long? = dao.getLastForwardedAt()

    fun selectPeriod(from: Long, to: Long): List<IncomingMessage> = dao.selectPeriod(from, to)

    fun selectById(id: String): IncomingMessage? = dao.selectById(id)

    val totals: LiveData<IncomingMessageTotals> = dao.getStats().distinctUntilChanged()

    fun setTrace(ids: List<String>, dropReason: DropReason?, forwardedTo: List<String>?) =
        dao.setTrace(ids, dropReason, forwardedTo)

    fun insert(message: IncomingMessage) = dao.insert(message)

    fun delete(from: Long, to: Long, types: Set<IncomingMessageType>) = dao.delete(from, to, types)
    suspend fun truncate(until: Long) = dao.truncate(until)
}
