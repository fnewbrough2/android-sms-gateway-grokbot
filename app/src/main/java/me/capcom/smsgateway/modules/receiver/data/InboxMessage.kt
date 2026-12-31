package me.capcom.smsgateway.modules.receiver.data

import me.capcom.smsgateway.modules.receiver.MmsGroup
import me.capcom.smsgateway.modules.receiver.encode
import me.capcom.smsgateway.modules.receiver.hashHex
import me.capcom.smsgateway.modules.receiver.headerKey
import java.util.Arrays
import java.util.Date

sealed class InboxMessage(
    val address: String,
    val date: Date,
    val subscriptionId: Int?,
) {
    /** The same id in webhooks, the inbox list, cloud uploads and attachment keys. */
    abstract val id: String

    class Text(val text: String, address: String, date: Date, subscriptionId: Int?) :
        InboxMessage(address, date, subscriptionId) {
        override val id: String
            get() = "text:" + hashCode().toUInt().toString(16)

        override fun equals(other: Any?): Boolean {
            return super.equals(other) && (other as? Text)?.text == this.text
        }

        override fun hashCode(): Int {
            return 31 * super.hashCode() + text.hashCode()
        }
    }

    /** Read from a Google Messages notification, because Android has no API for RCS. */
    class Notification(
        val text: String,
        val senderName: String?,
        val isGroup: Boolean,
        val groupName: String?,
        val hasMedia: Boolean,
        address: String,
        date: Date,
        val conversationTitle: String? = null,
        val conversationKey: String? = null,
        val replyCapable: Boolean = false,
    ) : InboxMessage(address, date, null) {
        override val id: String
            get() = "rcs:" + hashCode().toUInt().toString(16)

        override fun equals(other: Any?): Boolean {
            return super.equals(other) && other is Notification &&
                other.text == text && other.groupName == groupName
        }

        override fun hashCode(): Int {
            return 31 * (31 * super.hashCode() + text.hashCode()) + groupName.hashCode()
        }
    }

    class Data(val data: ByteArray?, address: String, date: Date, subscriptionId: Int?) :
        InboxMessage(address, date, subscriptionId) {
        override val id: String
            get() = "data:" + hashCode().toUInt().toString(16)

        override fun equals(other: Any?): Boolean {
            return super.equals(other) && Arrays.equals((other as? Data)?.data, this.data)
        }

        override fun hashCode(): Int {
            return 31 * super.hashCode() + (data?.contentHashCode() ?: 0)
        }
    }

    class MmsHeaders(
        val messageId: String?,
        val transactionId: String,
        val subject: String?,
        val size: Long,
        val contentClass: String?,
        address: String,
        date: Date,
        subscriptionId: Int?,
    ) : InboxMessage(address, date, subscriptionId) {
        override val id: String
            get() = "mms-header:" + (headerKey(messageId, transactionId) ?: headerDigest())

        /**
         * Used when the notification has neither a carrier Message-ID nor a
         * transaction id. Sender, time, subject, size, content class and the
         * SIM keep two such notifications from sharing one id.
         */
        private fun headerDigest(): String = hashHex(
            encode(
                address,
                date.time.toString(),
                subject,
                size.toString(),
                contentClass,
                subscriptionId?.toString(),
            ),
            12,
        )

        override fun equals(other: Any?): Boolean {
            return other is MmsHeaders && id == other.id
        }

        override fun hashCode(): Int {
            return id.hashCode()
        }
    }

    class MMS(
        /** Carrier `Message-ID` header (`m_id`), when the PDU carries one. */
        val messageId: String?,
        /** MMS `transaction-id` header (`tr_id`), when the PDU carries one. */
        val transactionId: String? = null,
        val body: String?,
        val subject: String?,
        val attachments: List<Attachment>,
        /** Addresses the digest is built from. Order does not matter. */
        val recipients: List<String> = emptyList(),
        address: String,
        date: Date,
        subscriptionId: Int?,
        /**
         * Telephony provider `_id`, when known. Only used to probe the legacy
         * `mms:<_id.hashCode()>` inbox id during dedupe; never part of [id].
         */
        val providerId: Long? = null,
        /**
         * Android message-store thread, when known. Included in the content
         * digest so two conversations that share a second and the same text
         * stay distinct. Never part of a carrier-header id.
         */
        val threadId: Long? = null,
        /** Null for a conversation with one person. */
        val group: MmsGroup? = null,
    ) : InboxMessage(address, date, subscriptionId) {
        class Attachment(
            val partId: Long,
            val contentType: String,
            val name: String?,
            val size: Long?,
            val data: String?,
            val omitted: Boolean = false,
        )

        override val id: String
            get() = "mms:" + (headerKey(messageId, transactionId) ?: contentDigest())

        override fun equals(other: Any?): Boolean {
            return other is MMS && id == other.id
        }

        override fun hashCode(): Int {
            return id.hashCode()
        }

        /**
         * Fallback key when neither carrier header is present: SHA-256 of the
         * canonical encoding of sender, timestamp, subject, body, sorted
         * recipients and sorted attachment metadata (content type, name, size).
         * This fork's recipient list includes To and Cc, because both are
         * members of the conversation. Provider row ids, part ids and attachment
         * bytes are left out. The Android thread id is included so two
         * conversations are not collapsed into one id.
         */
        private fun contentDigest(): String {
            val parts = attachments
                .asSequence()
                .map { encode(it.contentType, it.name, it.size?.toString()) }
                .sorted()
                .joinToString("")

            val recipientKey = recipients
                .asSequence()
                .map { encode(it) }
                .sorted()
                .joinToString("")

            val canonical = encode(
                address,
                date.time.toString(),
                subject,
                body,
                recipientKey,
                parts,
                threadId?.toString(),
            )

            return hashHex(canonical, 16)
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is InboxMessage) return false

        if (address != other.address) return false
        if (date != other.date) return false
        return subscriptionId == other.subscriptionId
    }

    override fun hashCode(): Int {
        var result = address.hashCode()
        result = 31 * result + date.hashCode()
        result = 31 * result + (subscriptionId ?: 0)
        return result
    }
}
