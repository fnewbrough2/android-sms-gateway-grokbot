package me.capcom.smsgateway.modules.targets

import me.capcom.smsgateway.modules.filter.MessageFacts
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
    private val mum = target("mum", senders = listOf("+15551234567"))
    private val all = listOf(fallback, atlas, juno, mum)

    private fun route(
        text: String?,
        sender: String = "+15550000000",
        targets: List<WebhookTarget> = all,
        event: WebHookEvent = WebHookEvent.SmsReceived,
    ) = MessageRouter.route(event, MessageFacts(sender, null, text), targets).map { it.id }

    @Test
    fun `a prefix picks its bot`() {
        assertEquals(listOf("atlas"), route("Atlas: book a table"))
        assertEquals(listOf("juno"), route("juno: hi"))
    }

    @Test
    fun `a sender picks its bot`() {
        assertEquals(listOf("mum"), route("hi", sender = "(555) 123-4567"))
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
        assertEquals(listOf("atlas", "mum"), route("Atlas: hi", sender = "+15551234567"))
    }

    @Test
    fun `sender and prefix rules both have to match`() {
        val strict = target("strict", senders = listOf("+15551234567"), prefixes = listOf("Bot:"))
        assertEquals(listOf("strict"), route("Bot: go", "+15551234567", listOf(fallback, strict)))
        assertEquals(listOf("fallback"), route("go", "+15551234567", listOf(fallback, strict)))
        assertEquals(listOf("fallback"), route("Bot: go", "+15550000000", listOf(fallback, strict)))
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
            route(null, sender = "+15550000000", event = WebHookEvent.SmsFailed)
        )
        assertEquals(
            listOf("fallback", "atlas", "juno", "mum"),
            route(null, sender = "+15551234567", event = WebHookEvent.SmsFailed)
        )
    }
}
