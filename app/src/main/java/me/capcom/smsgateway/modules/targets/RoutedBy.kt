package me.capcom.smsgateway.modules.targets

import me.capcom.smsgateway.modules.targets.db.WebhookTarget

/** What made a message go to a bot. [id] is sent to the bot as `routedBy`. */
enum class RoutedBy(val id: String) {
    Prefix("prefix"),
    KeywordRule("keyword_rule"),
    SenderRule("sender_rule"),
    ContactRule("contact_rule"),
    GroupRule("group_rule"),
    Allowlist("allowlist"),
    Default("default"),
}

/** @property by null for events that are no received messages, for example delivery receipts */
data class BotRoute(val bot: WebhookTarget, val by: RoutedBy?)
