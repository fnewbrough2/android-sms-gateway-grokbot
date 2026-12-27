package me.capcom.smsgateway.modules.receiver

import me.capcom.smsgateway.modules.routing.PhoneNumbers

/** The group conversation that an MMS belongs to. */
data class MmsGroup(val key: String, val title: String) {
    companion object {
        private const val KEY_PREFIX = "mms-thread:"

        fun key(threadId: Long): String = KEY_PREFIX + threadId

        fun isKey(value: String): Boolean = value.startsWith(KEY_PREFIX)

        /**
         * Null for a conversation with one person.
         *
         * @param ownNumbers of the SIM cards. Many carriers don't tell the phone its number, or it is
         * an old one, so it may be missing among the recipients. Two recipients are a group then,
         * because only one of them can be this phone.
         * @param nameOf the name of a number in the contacts, or null
         */
        fun of(
            sender: String,
            recipients: List<String>,
            threadId: Long?,
            ownNumbers: List<String>,
            nameOf: (String) -> String?,
        ): MmsGroup? {
            if (threadId == null) return null
            fun isOwn(number: String) = ownNumbers.any { PhoneNumbers.matches(it, number) }

            val others = recipients.filterNot { isOwn(it) || isSame(it, sender) }.distinctBy(::identity)
            val isOwnKnown = recipients.any(::isOwn)
            if (others.size < if (isOwnKnown) 1 else 2) return null

            val title = (others + sender).map { nameOf(it) ?: it }.distinct()
                .sortedWith(String.CASE_INSENSITIVE_ORDER)
                .joinToString()
            return MmsGroup(key(threadId), title)
        }

        private fun identity(address: String) = PhoneNumbers.matchKey(address).ifEmpty { address.lowercase() }

        private fun isSame(a: String, b: String) = PhoneNumbers.matches(a, b) || a.equals(b, ignoreCase = true)
    }
}
