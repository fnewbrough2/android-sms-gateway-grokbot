package me.capcom.smsgateway.modules.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageFilterTest {
    private fun check(rules: FilterRules, sender: String = "+15551234567", text: String? = "Hello", name: String? = null) =
        MessageFilter.check(rules, MessageFacts(sender, name, text))

    @Test
    fun `everything passes without rules`() {
        assertNull(check(FilterRules()))
        assertNull(check(FilterRules(), sender = "72345", text = "Your code is 123456"))
    }

    @Test
    fun `blocklist drops a sender in any formatting`() {
        val rules = FilterRules(blockedSenders = listOf("(555) 123-4567"))
        assertEquals(DropReason.BlockedSender, check(rules))
        assertNull(check(rules, sender = "+15551234568"))
    }

    @Test
    fun `allowlist drops everyone else and matches names`() {
        val rules = FilterRules(allowedSenders = listOf("+15551234567", "Juno"))
        assertNull(check(rules))
        assertNull(check(rules, sender = "+15550000000", name = "juno"))
        assertEquals(DropReason.SenderNotAllowed, check(rules, sender = "+15550000000"))
    }

    @Test
    fun `blocklist wins over allowlist`() {
        val rules = FilterRules(
            allowedSenders = listOf("+1555*"),
            blockedSenders = listOf("+15551234567")
        )
        assertEquals(DropReason.BlockedSender, check(rules))
        assertNull(check(rules, sender = "+15550000000"))
    }

    @Test
    fun `short codes are dropped unless allowlisted`() {
        val rules = FilterRules(dropShortCodes = true)
        assertEquals(DropReason.ShortCode, check(rules, sender = "72345"))
        assertNull(check(rules))
        assertNull(
            check(rules.copy(allowedSenders = listOf("72345")), sender = "72345")
        )
    }

    @Test
    fun `one-time codes are dropped even from allowlisted senders`() {
        val rules = FilterRules(dropOneTimeCodes = true, allowedSenders = listOf("72345"))
        assertEquals(
            DropReason.OneTimeCode,
            check(rules, sender = "72345", text = "Your verification code is 482913")
        )
        assertNull(check(rules, sender = "72345", text = "Your table is ready"))
    }

    @Test
    fun `one required prefix or keyword is enough`() {
        val rules = FilterRules(
            requiredPrefixes = listOf("Atlas:", "Juno:"),
            requiredKeywords = listOf("urgent")
        )
        assertNull(check(rules, text = "  atlas: call me"))
        assertNull(check(rules, text = "This is URGENT!"))
        assertEquals(DropReason.NoRequiredMatch, check(rules, text = "Ask Atlas: he knows"))
        assertEquals(DropReason.NoRequiredMatch, check(rules, text = null))
    }

    @Test
    fun `blocked keywords match whole words`() {
        val rules = FilterRules(blockedKeywords = listOf("sale"))
        assertEquals(DropReason.BlockedKeyword, check(rules, text = "Big SALE today"))
        assertNull(check(rules, text = "Meet at the wholesaler"))
    }

    @Test
    fun `a prefix ends where its word ends`() {
        assertTrue(TextMatcher.hasPrefix("atlas", "Atlas: hi"))
        assertTrue(TextMatcher.hasPrefix("atlas", "atlas, are you there?"))
        assertTrue(TextMatcher.hasPrefix("atlas", " Atlas"))
        assertTrue(TextMatcher.hasPrefix("atlas:", "atlas:hi"))
        assertFalse(TextMatcher.hasPrefix("atlas", "atlases: hi"))
        assertFalse(TextMatcher.hasPrefix("atlas", "Atlas2: hi"))
        assertFalse(TextMatcher.hasPrefix("atlas:", "atlases: hi"))
        assertFalse(TextMatcher.hasPrefix("atlas", null))
        assertFalse(TextMatcher.hasPrefix(" ", "atlas"))
    }

    @Test
    fun `sender rules with a star match the beginning`() {
        val facts = MessageFacts("+15551234567", "Atlas Work")
        assertTrue(SenderMatcher.matches("+1555*", facts))
        assertTrue(SenderMatcher.matches("555*", facts))
        assertTrue(SenderMatcher.matches("Atlas*", facts))
        assertTrue(SenderMatcher.matches("*", facts))
        assertFalse(SenderMatcher.matches("+1666*", facts))
        assertFalse(SenderMatcher.matches("Atlas", facts))
        assertFalse(SenderMatcher.matches("", facts))
    }
}
