package me.capcom.smsgateway.modules.filter

import me.capcom.smsgateway.modules.settings.KeyValueStorage
import me.capcom.smsgateway.modules.settings.get

class FilterSettings(
    private val storage: KeyValueStorage,
) {
    /** Stored as JSON. Rules that can't be read count as no rules. */
    var rules: FilterRules
        get() = FilterRules(
            blockedSenders = list(BLOCKED_SENDERS),
            allowedSenders = list(ALLOWED_SENDERS),
            blockedKeywords = list(BLOCKED_KEYWORDS),
            requiredPrefixes = list(REQUIRED_PREFIXES),
            requiredKeywords = list(REQUIRED_KEYWORDS),
            dropShortCodes = storage.get<Boolean>(DROP_SHORT_CODES) ?: false,
            dropOneTimeCodes = storage.get<Boolean>(DROP_ONE_TIME_CODES) ?: false,
        )
        set(value) {
            storage.set(BLOCKED_SENDERS, value.blockedSenders)
            storage.set(ALLOWED_SENDERS, value.allowedSenders)
            storage.set(BLOCKED_KEYWORDS, value.blockedKeywords)
            storage.set(REQUIRED_PREFIXES, value.requiredPrefixes)
            storage.set(REQUIRED_KEYWORDS, value.requiredKeywords)
            storage.set(DROP_SHORT_CODES, value.dropShortCodes)
            storage.set(DROP_ONE_TIME_CODES, value.dropOneTimeCodes)
        }

    /** Two equal messages on different channels within this time count as one. */
    var dedupWindowSeconds: Int
        get() = storage.get<Int>(DEDUP_WINDOW_SECONDS)?.takeIf { it in DEDUP_WINDOW_RANGE }
            ?: DEFAULT_DEDUP_WINDOW_SECONDS
        set(value) {
            require(value in DEDUP_WINDOW_RANGE)
            storage.set(DEDUP_WINDOW_SECONDS, value)
        }

    val dedupWindowMs: Long
        get() = dedupWindowSeconds * 1000L

    /**
     * [UnmatchedPolicy.ROUTE_TO_DEFAULT_BOT] when the setting has never been saved, so an update
     * keeps sending unmatched messages to the default bot.
     */
    var unmatchedPolicy: UnmatchedPolicy
        get() = storage.get<String>(UNMATCHED_POLICY)?.let(UnmatchedPolicy::fromWire)
            ?: UnmatchedPolicy.ROUTE_TO_DEFAULT_BOT
        set(value) {
            storage.set(UNMATCHED_POLICY, value.wire)
        }

    /** Off until the user turns it on, so a normal reply is never treated as an echo. */
    var ignoreSelfEcho: Boolean
        get() = storage.get<Boolean>(IGNORE_SELF_ECHO) ?: false
        set(value) {
            storage.set(IGNORE_SELF_ECHO, value)
        }

    private fun list(key: String): List<String> =
        storage.get<Array<String>>(key)?.toList().orEmpty()

    companion object {
        const val DEFAULT_DEDUP_WINDOW_SECONDS = 30

        /** Notifications wait up to 8 seconds for their SMS or MMS, so less would let doubles through. */
        val DEDUP_WINDOW_RANGE = 10..600

        private const val DEDUP_WINDOW_SECONDS = "dedup_window_seconds"
        private const val BLOCKED_SENDERS = "blocked_senders"
        private const val ALLOWED_SENDERS = "allowed_senders"
        private const val BLOCKED_KEYWORDS = "blocked_keywords"
        private const val REQUIRED_PREFIXES = "required_prefixes"
        private const val REQUIRED_KEYWORDS = "required_keywords"
        private const val DROP_SHORT_CODES = "drop_short_codes"
        private const val DROP_ONE_TIME_CODES = "drop_one_time_codes"
        private const val UNMATCHED_POLICY = "unmatched_policy"
        private const val IGNORE_SELF_ECHO = "ignore_self_echo"
    }
}
