package me.capcom.smsgateway.modules.filter

import me.capcom.smsgateway.modules.routing.LinkedConversation

/** What rules can look at. [text] is null when a message has none, or it isn't known yet. */
data class MessageFacts(
    val sender: String?,
    val senderName: String? = null,
    val text: String? = null,
    /** RCS or MMS group title, when the notification has one. */
    val conversationTitle: String? = null,
    val isGroupConversation: Boolean = false,
    /** Stable id of the thread, used to reply and to match a group rule. */
    val conversationKey: String? = null,
    /** The same MMS group as the messaging app names it. */
    val linked: LinkedConversation? = null,
)

object SenderMatcher {
    private const val SIGNIFICANT_DIGITS = 10
    private const val SHORT_CODE_MAX_DIGITS = 6
    private val PHONE = Regex("^\\+?[\\d\\s().-]+$")

    /**
     * Rules are phone numbers in any formatting, short codes, sender names, or any of these with
     * a trailing `*`. Country codes may be missing on either side.
     */
    fun matches(rule: String, facts: MessageFacts): Boolean {
        val pattern = rule.trim()
        val isPrefix = pattern.endsWith("*")
        val value = pattern.removeSuffix("*").trim()
        if (value.isEmpty()) return isPrefix

        if (isPhone(value)) {
            val sender = facts.sender?.takeIf(::isPhone) ?: return false
            return if (isPrefix) {
                digits(sender).startsWith(digits(value)) ||
                        (!value.startsWith("+") &&
                                significant(sender).startsWith(digits(value)))
            } else {
                samePhone(value, sender)
            }
        }

        return listOfNotNull(facts.sender, facts.senderName).any {
            val candidate = it.trim()
            if (isPrefix) candidate.startsWith(value, ignoreCase = true)
            else candidate.equals(value, ignoreCase = true)
        }
    }

    fun isPhone(value: String): Boolean = PHONE.matches(value) && value.any(Char::isDigit)

    fun isShortCode(sender: String?): Boolean =
        sender != null && isPhone(sender) && digits(sender).length <= SHORT_CODE_MAX_DIGITS

    fun samePhone(a: String, b: String): Boolean =
        isPhone(a) && isPhone(b) && significant(a) == significant(b)

    fun digits(value: String): String = value.filter(Char::isDigit)

    private fun significant(value: String) = digits(value).takeLast(SIGNIFICANT_DIGITS)
}

object TextMatcher {
    /** The prefix ends at a word boundary, so `atlas` doesn't match `atlases:`. */
    fun hasPrefix(prefix: String, text: String?): Boolean {
        val value = prefix.trim()
        val start = text?.trimStart().orEmpty()
        return value.isNotEmpty() && start.startsWith(value, ignoreCase = true) &&
                endsWord(value, start, value.length)
    }

    /** Matches whole words, so `bill` doesn't match `billion`. */
    fun hasKeyword(keyword: String, text: String?): Boolean {
        val value = keyword.trim()
        if (value.isEmpty() || text == null) return false

        var start = text.indexOf(value, ignoreCase = true)
        while (start >= 0) {
            val end = start + value.length
            val startsWord = !value.first().isLetterOrDigit() ||
                    start == 0 || !text[start - 1].isLetterOrDigit()
            if (startsWord && endsWord(value, text, end)) return true
            start = text.indexOf(value, start + 1, ignoreCase = true)
        }
        return false
    }

    private fun endsWord(value: String, text: String, end: Int): Boolean =
        !value.last().isLetterOrDigit() || end == text.length || !text[end].isLetterOrDigit()
}
