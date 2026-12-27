package me.capcom.smsgateway.modules.webhooks.delivery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResponseReplyTest {
    @Test
    fun `a text or an object with a text is a reply`() {
        assertEquals(ResponseReply("On my way"), ResponseReply.parse("""{"reply": " On my way\n"}"""))
        assertEquals(ResponseReply("Hi 👋"), ResponseReply.parse("""{"ok": true, "reply": {"text": "Hi 👋"}}"""))
    }

    @Test
    fun `an sms is only a fallback when the bot says so`() {
        fun fallback(value: String) =
            ResponseReply.parse("""{"reply": {"text": "Hi", "smsFallback": $value}}""")!!.smsFallback

        assertEquals(true, fallback("true"))
        listOf("false", "null", "1", "\"true\"", "[true]", "{}").forEach { assertEquals(it, false, fallback(it)) }
    }

    @Test
    fun `everything else is not a reply`() {
        listOf(
            null, "", " ", "OK", "<html></html>", "null", "[]", "\"text\"", "{}",
            """{"reply": null}""", """{"reply": ""}""", """{"reply": "  "}""", """{"reply": 5}""",
            """{"reply": true}""", """{"reply": ["Hi"]}""", """{"reply": {}}""",
            """{"reply": {"text": null}}""", """{"reply": {"text": " "}}""", """{"reply": {"text": 5}}""",
            """{"reply": "Hi"""", """{"reply": "Hi"} {"reply": "Hi"}""", """{reply: Hi}""",
            """{"message": "Hi"}""", "[".repeat(8000),
        ).forEach { assertNull(it, ResponseReply.parse(it)) }
    }
}
