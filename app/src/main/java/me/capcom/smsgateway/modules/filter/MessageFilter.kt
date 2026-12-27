package me.capcom.smsgateway.modules.filter

/** Why a message was not forwarded. The names are stored with the message. */
enum class DropReason(val description: String) {
    BlockedSender("sender is on the blocklist"),
    ShortCode("sender is a short code"),
    OneTimeCode("message is a one-time code"),
    SenderNotAllowed("sender is not on the allowlist"),
    BlockedKeyword("message contains a blocked keyword"),
    NoRequiredMatch("message has none of the required prefixes or keywords"),
    Duplicate("it was already received another way"),
    BlockedByRule("it matches a blocklist rule"),
    Echo("it repeats a message this phone just sent"),
    Unmatched("it matched no bot, route, or allowlist"),
    NoBot("no bot or webhook wants it"),
}

data class FilterRules(
    val blockedSenders: List<String> = emptyList(),
    /** When not empty, everyone else is dropped. */
    val allowedSenders: List<String> = emptyList(),
    val blockedKeywords: List<String> = emptyList(),
    /** When these or [requiredKeywords] are not empty, a message has to match one of them. */
    val requiredPrefixes: List<String> = emptyList(),
    val requiredKeywords: List<String> = emptyList(),
    val dropShortCodes: Boolean = false,
    val dropOneTimeCodes: Boolean = false,
)

/** Runs before anything leaves the phone. */
object MessageFilter {
    /** @return why the message is dropped, or null to let it through */
    fun check(rules: FilterRules, facts: MessageFacts): DropReason? {
        val isAllowlisted = rules.allowedSenders.any { SenderMatcher.matches(it, facts) }
        val hasRequiredText =
            rules.requiredPrefixes.isNotEmpty() || rules.requiredKeywords.isNotEmpty()

        return when {
            rules.blockedSenders.any { SenderMatcher.matches(it, facts) } ->
                DropReason.BlockedSender

            // Someone who allowlists a short code wants its messages.
            rules.dropShortCodes && !isAllowlisted && SenderMatcher.isShortCode(facts.sender) ->
                DropReason.ShortCode

            rules.dropOneTimeCodes && OtpDetector.isOtp(facts.sender, facts.text) ->
                DropReason.OneTimeCode

            rules.allowedSenders.isNotEmpty() && !isAllowlisted ->
                DropReason.SenderNotAllowed

            rules.blockedKeywords.any { TextMatcher.hasKeyword(it, facts.text) } ->
                DropReason.BlockedKeyword

            hasRequiredText &&
                    rules.requiredPrefixes.none { TextMatcher.hasPrefix(it, facts.text) } &&
                    rules.requiredKeywords.none { TextMatcher.hasKeyword(it, facts.text) } ->
                DropReason.NoRequiredMatch

            else -> null
        }
    }
}
