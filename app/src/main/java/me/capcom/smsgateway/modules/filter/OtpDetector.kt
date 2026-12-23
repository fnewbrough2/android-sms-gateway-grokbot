package me.capcom.smsgateway.modules.filter

/**
 * Recognizes messages whose purpose is to deliver a one-time code.
 *
 * Losing a real message is worse than forwarding a code, so the text has to say what the code is
 * for. Only short codes, which send nothing but automated texts, need no more than "code: 123456".
 * A name is no such sign: RCS senders have the name from the contacts when their number is unknown.
 */
object OtpDetector {
    private const val PURPOSE =
        "(?:verification|verify|security|authentication|authorization|confirmation|" +
                "log[- ]?in|sign[- ]?in|one[- ]?time|single[- ]use|2fa|two[- ]factor|access|activation|" +
                "temporary|account recovery|reset)"
    private const val NOUN = "(?:codes?|passcodes?|pass ?codes?|pins?|passwords?|otps?)"

    /** 4-10 digits, `123-456`, `123 456`, `G-123456`, or a short mix like `7KX2P9`. */
    private val CODE = Regex(
        "(?<![\\w$€£.,/-])(?:[A-Z]{1,3}-\\d{4,8}|\\d{3}[- ]\\d{3}|\\d{4,10}|" +
                "(?=[A-Z0-9]*\\d)(?=[A-Z0-9]*[A-Z])[A-Z0-9]{5,8})(?![\\w/]|[.,-]\\d)"
    )

    private val STRONG = listOf(
        Regex("\\b$PURPOSE\\b(?:\\W+\\w+){0,2}\\W+$NOUN\\b", RegexOption.IGNORE_CASE),
        Regex("\\b$NOUN\\b(?:\\W+\\w+){0,4}\\W+(?:to|for)\\W+(?:\\w+\\W+){0,3}$PURPOSE\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(?:otp|2fa|passcode)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(?:code|pin)\\b.{0,80}\\b(?:do not|don't|don’t|never)\\s+(?:share|give|disclose|forward)", RegexOption.IGNORE_CASE),
        Regex("\\b(?:do not|don't|don’t|never)\\s+(?:share|give|disclose|forward)\\b.{0,60}\\b(?:code|pin)\\b", RegexOption.IGNORE_CASE),
    )

    private val WEAK = Regex("\\b$NOUN\\b", RegexOption.IGNORE_CASE)

    /** WebOTP: the last line is `@example.com #123456`. */
    private val WEB_OTP = Regex("(?m)^@\\S+\\s+#\\S+\\s*$")

    fun isOtp(sender: String?, text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        if (WEB_OTP.containsMatchIn(text)) return true
        if (!CODE.containsMatchIn(text)) return false
        if (STRONG.any { it.containsMatchIn(text) }) return true

        return SenderMatcher.isShortCode(sender) && WEAK.containsMatchIn(text)
    }
}
