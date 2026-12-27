package me.capcom.smsgateway.modules.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SafeNameTest {
    @Test
    fun `ordinary names stay`() {
        listOf("Ada", "Atlas 2", "St. Mary's", "Agent 007", "Åsa Öberg", "山田", "Dr. Who?").forEach {
            assertEquals(it, SafeName.of(it))
        }
        assertEquals("Ada Example", SafeName.of("  Ada\n\u202E Example "))
    }

    @Test
    fun `a name that could be a number, a code, an address or a key is dropped`() {
        listOf(
            null, "", " ", "...", "+15555550100", "Ada (555) 555-0100", "Ada 5.5.5.0.1", "Code 482913",
            "PIN 4 8 2 9", "٤٨٢٩ Ada", "48\u200B29 Ada", "https://example.com/hook", "example.com",
            "Bot at hooks.example.com/x", "ada@example.com", "whk_7f3a9c", "Atlas WHK_abc",
            "abcdefghijklmnopqrstuvwxyz"
        ).forEach { assertNull(it, SafeName.of(it)) }
    }

    @Test
    fun `a long name is cut between characters`() {
        assertEquals("word ".repeat(8).trim() + "…", SafeName.of("word ".repeat(20)))
        assertEquals("a b ".repeat(9) + "a b…", SafeName.of("a b ".repeat(9) + "a b\uD83D\uDE00 end").also {
            assertEquals(40, it!!.length)
        })
    }
}
