package me.capcom.smsgateway.modules.filter

/**
 * What happens to an inbound message that matches no blocklist, no allowlist, no bot prefix,
 * no bot sender or keyword rule, and no contact or group route.
 *
 * [ROUTE_TO_DEFAULT_BOT] is the value stored when the setting has never been changed.
 */
enum class UnmatchedPolicy(val wire: String) {
    ROUTE_TO_DEFAULT_BOT("route_to_default_bot"),
    DROP_UNMATCHED("drop_unmatched"),
    ;

    companion object {
        fun fromWire(value: String): UnmatchedPolicy? = entries.find { it.wire == value }
    }
}
