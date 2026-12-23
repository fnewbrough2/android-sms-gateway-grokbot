package me.capcom.smsgateway.modules.routing

/**
 * Compares phone numbers written in different ways.
 *
 * `+15555550100`, `555-555-0100` and `15555550100` share one key: punctuation is ignored, and a
 * leading country code `1` is dropped when eleven digits remain. Numbers with at least ten digits
 * also match when one of them carries a longer country code and the other does not.
 */
object PhoneNumbers {
    fun digits(value: String): String = value.filter(Char::isDigit)

    /** Digits with a leading NANP country code removed. Empty when [value] has no digits. */
    fun matchKey(value: String): String {
        val digits = digits(value)
        return if (digits.length == 11 && digits.startsWith('1')) digits.substring(1) else digits
    }

    fun matches(rule: String, sender: String?): Boolean {
        if (sender.isNullOrBlank()) return false
        val left = digits(rule)
        val right = digits(sender)
        if (left.isEmpty() || right.isEmpty()) return false
        if (left == right || matchKey(rule) == matchKey(sender)) return true
        return left.length >= 10 && right.length >= 10 && left.takeLast(10) == right.takeLast(10)
    }

    /** Long enough to be a person-to-person number, rather than a short code. */
    fun isDialable(value: String?): Boolean = value != null && digits(value).length >= 8
}
