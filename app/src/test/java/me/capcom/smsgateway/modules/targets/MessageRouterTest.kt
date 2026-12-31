package me.capcom.smsgateway.modules.targets

import me.capcom.smsgateway.modules.filter.MessageFacts
import me.capcom.smsgateway.modules.filter.UnmatchedPolicy
import me.capcom.smsgateway.modules.filter.db.WebhookFilterRule
import me.capcom.smsgateway.modules.routing.db.RoutingRule
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageRouterTest {
    private fun target(
        id: String,
        isDefault: Boolean = false,
        enabled: Boolean = true,
        senders: List<String> = emptyList(),
        prefixes: List<String> = emptyList(),
        keywords: List<String> = emptyList(),
        events: List<WebHookEvent> = listOf(WebHookEvent.SmsReceived, WebHookEvent.SmsFailed),
    ) = WebhookTarget(
        id = id,
        name = id,
        url = "https://example.com/$id",
        authMode = WebhookAuthMode.DEFAULT,
        enabled = enabled,
        isDefault = isDefault,
        senders = senders,
        prefixes = prefixes,
        keywords = keywords,
        events = events.map { it.value },
        createdAt = 0,
    )

    private val fallback = target("fallback", isDefault = true)
    private val atlas = target("atlas", prefixes = listOf("Atlas:"))
    private val juno = target("juno", prefixes = listOf("Juno:"))
    private val mum = target("mum", senders = listOf("+15555550167"))
    private val all = listOf(fallback, atlas, juno, mum)

    private fun route(
        text: String?,
        sender: String = "+15555550180",
        targets: List<WebhookTarget> = all,
        event: WebHookEvent = WebHookEvent.SmsReceived,
        rules: List<RoutingRule> = emptyList(),
        title: String? = null,
        group: Boolean = false,
        conversationKey: String? = null,
        filters: List<WebhookFilterRule> = emptyList(),
        policy: UnmatchedPolicy = UnmatchedPolicy.ROUTE_TO_DEFAULT_BOT,
        name: String? = null,
    ) = routes(text, sender, targets, event, rules, title, group, conversationKey, filters, policy, name)
        .map { it.bot.id }

    private fun routes(
        text: String?,
        sender: String = "+15555550180",
        targets: List<WebhookTarget> = all,
        event: WebHookEvent = WebHookEvent.SmsReceived,
        rules: List<RoutingRule> = emptyList(),
        title: String? = null,
        group: Boolean = false,
        conversationKey: String? = null,
        filters: List<WebhookFilterRule> = emptyList(),
        policy: UnmatchedPolicy = UnmatchedPolicy.ROUTE_TO_DEFAULT_BOT,
        name: String? = null,
    ) = MessageRouter.route(
        event,
        MessageFacts(
            sender = sender,
            senderName = name,
            text = text,
            conversationTitle = title,
            isGroupConversation = group,
            conversationKey = conversationKey,
        ),
        targets,
        rules,
        filters,
        policy,
    )

    private fun rule(
        id: String,
        kind: String,
        bot: String,
        enabled: Boolean = true,
        phone: String? = null,
        title: String? = null,
        key: String? = null,
        createdAt: Long = 1,
    ) = RoutingRule(
        id = id,
        kind = kind,
        enabled = enabled,
        label = null,
        phone = phone,
        conversationTitle = title,
        conversationKey = key,
        targetBotId = bot,
        createdAt = createdAt,
        updatedAt = createdAt,
    )

    @Test
    fun `a prefix picks its bot`() {
        assertEquals(listOf("atlas"), route("Atlas: book a table"))
        assertEquals(listOf("juno"), route("juno: hi"))
    }

    @Test
    fun `a sender picks its bot`() {
        assertEquals(listOf("mum"), route("hi", sender = "(555) 555-0167"))
    }

    @Test
    fun `the default bot gets what nobody else wants`() {
        assertEquals(listOf("fallback"), route("hello"))
        assertEquals(listOf("fallback"), route(null))
    }

    @Test
    fun `without a default an unmatched message goes nowhere`() {
        assertEquals(emptyList<String>(), route("hello", targets = listOf(atlas, mum)))
    }

    @Test
    fun `every matching bot gets the message`() {
        assertEquals(listOf("atlas", "mum"), route("Atlas: hi", sender = "+15555550167"))
    }

    @Test
    fun `sender and prefix rules both have to match`() {
        val strict = target("strict", senders = listOf("+15555550167"), prefixes = listOf("Bot:"))
        assertEquals(listOf("strict"), route("Bot: go", "+15555550167", listOf(fallback, strict)))
        assertEquals(listOf("fallback"), route("go", "+15555550167", listOf(fallback, strict)))
        assertEquals(listOf("fallback"), route("Bot: go", "+15555550180", listOf(fallback, strict)))
    }

    @Test
    fun `a bot without rules gets nothing unless it is the default`() {
        val plain = target("plain")
        assertEquals(listOf("fallback"), route("hello", targets = listOf(fallback, plain)))
        assertEquals(
            listOf("plain"),
            route("hello", targets = listOf(fallback.copy(isDefault = false), plain.copy(isDefault = true)))
        )
    }

    @Test
    fun `a star as the sender gets everything and leaves nothing for the default`() {
        val open = target("open", senders = listOf("*"))
        assertEquals(listOf("open"), route("hello", targets = listOf(fallback, open)))
        assertEquals(listOf("atlas", "open"), route("Atlas: hi", targets = listOf(fallback, atlas, open)))
    }

    @Test
    fun `a default bot can have rules of its own`() {
        val both = target("both", isDefault = true, keywords = listOf("urgent"))
        assertEquals(listOf("atlas", "both"), route("Atlas: urgent", targets = listOf(atlas, both)))
        assertEquals(listOf("atlas"), route("Atlas: later", targets = listOf(atlas, both)))
        assertEquals(listOf("both"), route("hello", targets = listOf(atlas, both)))
    }

    @Test
    fun `bots that are off or not subscribed are skipped`() {
        val off = atlas.copy(enabled = false)
        assertEquals(listOf("fallback"), route("Atlas: hi", targets = listOf(fallback, off)))
        assertEquals(
            emptyList<String>(),
            route(null, targets = all, event = WebHookEvent.MmsDownloaded)
        )
    }

    @Test
    fun `delivery receipts ignore text rules but respect senders`() {
        assertEquals(
            listOf("fallback", "atlas", "juno"),
            route(null, sender = "+15555550180", event = WebHookEvent.SmsFailed)
        )
        assertEquals(
            listOf("fallback", "atlas", "juno", "mum"),
            route(null, sender = "+15555550167", event = WebHookEvent.SmsFailed)
        )
    }

    @Test
    fun `a contact rule beats the default and ignores how the number is written`() {
        val contact = rule("ada", RoutingRule.KIND_CONTACT, "atlas", phone = "+15555550100")
        listOf("+15555550100", "555-555-0100", "15555550100", "+1 (555) 555-0100").forEach { sender ->
            assertEquals(listOf("atlas"), route("hello", sender = sender, rules = listOf(contact)))
        }
        assertEquals(listOf("fallback"), route("hello", sender = "+15555550199", rules = listOf(contact)))
    }

    @Test
    fun `an explicit prefix beats a contact rule and a group rule`() {
        val contact = rule("ada", RoutingRule.KIND_CONTACT, "atlas", phone = "+15555550100")
        val group = rule("family", RoutingRule.KIND_GROUP, "atlas", title = "Family", key = "conv-family")
        assertEquals(
            listOf("juno"),
            route("juno: book it", sender = "+15555550100", rules = listOf(contact))
        )
        assertEquals(
            listOf("juno"),
            route(
                "Juno: hi",
                sender = "+15555550100",
                rules = listOf(group),
                title = " family ",
                group = true,
                conversationKey = "conv-family",
            )
        )
    }

    @Test
    fun `a prefix still shares the message with a sender rule`() {
        val contact = rule("ada", RoutingRule.KIND_CONTACT, "juno", phone = "+15555550167")
        assertEquals(
            listOf("atlas", "mum"),
            route("Atlas: hi", sender = "+15555550167", rules = listOf(contact))
        )
    }

    @Test
    fun `a group title or key routes the thread and beats a contact rule`() {
        val contact = rule("ada", RoutingRule.KIND_CONTACT, "mum", phone = "+15555550100", createdAt = 1)
        val byTitle = rule("family", RoutingRule.KIND_GROUP, "atlas", title = "Family", createdAt = 2)
        val byKey = rule("trip", RoutingRule.KIND_GROUP, "juno", title = "Old name", key = "conv-trip", createdAt = 3)
        assertEquals(
            listOf("atlas"),
            route(
                "dinner?",
                sender = "+15555550100",
                rules = listOf(contact, byTitle),
                title = " FAMILY ",
                group = true,
            )
        )
        assertEquals(
            listOf("juno"),
            route(
                "dinner?",
                sender = "+15555550100",
                rules = listOf(contact, byTitle, byKey),
                title = "Family",
                group = true,
                conversationKey = "conv-trip",
            )
        )
        // A direct chat uses the contact, even when its title happens to match a group.
        assertEquals(
            listOf("mum"),
            route("hello", sender = "555-555-0100", rules = listOf(contact, byTitle), title = "Family")
        )
    }

    @Test
    fun `disabled rules and disabled bots are ignored`() {
        val off = rule("ada", RoutingRule.KIND_CONTACT, "atlas", enabled = false, phone = "+15555550100")
        assertEquals(listOf("fallback"), route("hello", sender = "+15555550100", rules = listOf(off)))

        val toJuno = rule("ada", RoutingRule.KIND_CONTACT, "juno", phone = "+15555550100")
        val targets = listOf(fallback, atlas, juno.copy(enabled = false))
        assertEquals(listOf("fallback"), route("hello", sender = "+15555550100", targets = targets, rules = listOf(toJuno)))
    }

    @Test
    fun `dropping unmatched messages leaves a prefix and a route alone`() {
        val contact = rule("ada", RoutingRule.KIND_CONTACT, "atlas", phone = "+15555550100")
        assertEquals(
            emptyList<String>(),
            route("hello", policy = UnmatchedPolicy.DROP_UNMATCHED)
        )
        assertEquals(
            listOf("atlas"),
            route("Atlas: book it", policy = UnmatchedPolicy.DROP_UNMATCHED)
        )
        assertEquals(
            listOf("atlas"),
            route("hello", sender = "555-555-0100", rules = listOf(contact), policy = UnmatchedPolicy.DROP_UNMATCHED)
        )
        assertEquals(listOf("fallback"), route("hello"))
    }

    @Test
    fun `a blocklist drops the message before a prefix or a route`() {
        val blocked = filter(WebhookFilterRule.ACTION_BLOCK, WebhookFilterRule.MATCH_SENDER, "(555) 555-0100")
        val contact = rule("ada", RoutingRule.KIND_CONTACT, "atlas", phone = "+15555550100")
        assertEquals(
            emptyList<String>(),
            route("Atlas: hi", sender = "+15555550100", rules = listOf(contact), filters = listOf(blocked))
        )
        assertEquals(
            listOf("atlas"),
            route("Atlas: hi", sender = "+15555550199", filters = listOf(blocked))
        )
        val keyword = filter(WebhookFilterRule.ACTION_BLOCK, WebhookFilterRule.MATCH_KEYWORD, "Promo")
        assertEquals(emptyList<String>(), route("big PROMO today", filters = listOf(keyword)))
        assertEquals(listOf("fallback"), route("promotion today", filters = listOf(keyword)))
        val off = keyword.copy(enabled = false)
        assertEquals(listOf("fallback"), route("big PROMO today", filters = listOf(off)))
    }

    @Test
    fun `an allowlist keeps a message for the default bot when nothing else matches`() {
        val allowed = filter(WebhookFilterRule.ACTION_ALLOW, WebhookFilterRule.MATCH_SENDER, "Example Person")
        assertEquals(
            listOf("fallback"),
            route(
                "hello",
                sender = "+15555550199",
                name = "example person",
                filters = listOf(allowed),
                policy = UnmatchedPolicy.DROP_UNMATCHED,
            )
        )
        assertEquals(
            emptyList<String>(),
            route("hello", sender = "+15555550199", filters = listOf(allowed), policy = UnmatchedPolicy.DROP_UNMATCHED)
        )
        val prefix = filter(WebhookFilterRule.ACTION_ALLOW, WebhookFilterRule.MATCH_PREFIX, "ping")
        assertEquals(
            listOf("fallback"),
            route("Ping the gate", filters = listOf(prefix), policy = UnmatchedPolicy.DROP_UNMATCHED)
        )
    }

    private fun List<BotRoute>.reasons() = associate { it.bot.id to it.by }

    @Test
    fun `every route says what it was chosen for`() {
        val words = target("words", prefixes = listOf("Bot:"), keywords = listOf("urgent"), senders = listOf("+1555*"))
        val bots = listOf(fallback, atlas, mum, words)
        assertEquals(
            mapOf("atlas" to RoutedBy.Prefix, "mum" to RoutedBy.SenderRule, "words" to RoutedBy.KeywordRule),
            routes("Atlas: urgent", sender = "+15555550167", targets = bots).reasons()
        )
        assertEquals(mapOf("words" to RoutedBy.Prefix), routes("bot: urgent", targets = bots).reasons())
        assertEquals(mapOf("fallback" to RoutedBy.Default), routes("hello").reasons())

        val contact = rule("ada", RoutingRule.KIND_CONTACT, "atlas", phone = "+15555550100")
        val group = rule("family", RoutingRule.KIND_GROUP, "juno", title = "Family", key = "conv-family")
        val rules = listOf(contact, group)
        assertEquals(
            mapOf("atlas" to RoutedBy.ContactRule),
            routes("hi", sender = "+15555550100", rules = rules).reasons()
        )
        val byGroup = mapOf("juno" to RoutedBy.GroupRule)
        assertEquals(byGroup, routes("hi", rules = rules, title = "Family", group = true).reasons())
        assertEquals(byGroup, routes("hi", rules = rules, conversationKey = "conv-family").reasons())

        val allowed = listOf(filter(WebhookFilterRule.ACTION_ALLOW, WebhookFilterRule.MATCH_KEYWORD, "hello"))
        assertEquals(
            mapOf("fallback" to RoutedBy.Allowlist),
            routes("hello", filters = allowed, policy = UnmatchedPolicy.DROP_UNMATCHED).reasons()
        )
        assertEquals("it gets it anyway", mapOf("fallback" to RoutedBy.Default), routes("hello", filters = allowed).reasons())
        assertEquals(setOf(null), routes(null, event = WebHookEvent.SmsFailed).map { it.by }.toSet())
    }

    @Test
    fun `a blocklist wins over an allowlist`() {
        val rules = listOf(
            filter(WebhookFilterRule.ACTION_ALLOW, WebhookFilterRule.MATCH_SENDER, "+15555550100"),
            filter(WebhookFilterRule.ACTION_BLOCK, WebhookFilterRule.MATCH_KEYWORD, "promo"),
        )
        assertEquals(
            emptyList<String>(),
            route("promo", sender = "+15555550100", filters = rules, policy = UnmatchedPolicy.DROP_UNMATCHED)
        )
    }

    private fun filter(action: String, match: String, value: String) = WebhookFilterRule(
        id = "$action-$match-$value",
        enabled = true,
        action = action,
        match = match,
        value = value,
        label = null,
        createdAt = 1,
        updatedAt = 1,
    )
}
