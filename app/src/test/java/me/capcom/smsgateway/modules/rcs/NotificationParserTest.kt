package me.capcom.smsgateway.modules.rcs

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NotificationParserTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val me = Person.Builder().setName("You").setKey("self").build()
    private val atlas =
        Person.Builder().setName("Atlas").setKey("1").setUri("tel:+15551234567").build()
    private val juno = Person.Builder().setName("Juno").setKey("2").build()

    private fun build(change: NotificationCompat.Builder.() -> Unit): Notification =
        NotificationCompat.Builder(context, "messages")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .apply(change)
            .build()

    private fun conversation(
        title: String? = null,
        isGroup: Boolean = false,
        messages: NotificationCompat.MessagingStyle.() -> Unit,
    ) = build {
        setStyle(
            NotificationCompat.MessagingStyle(me)
                .setConversationTitle(title)
                .setGroupConversation(isGroup)
                .apply(messages)
        )
    }

    private fun parse(notification: Notification) =
        (NotificationParser.parse(notification, POSTED_AT) as ParseResult.Messages).messages

    @Test
    fun `a direct message has its sender, text and time`() {
        val message = parse(conversation { addMessage("On my way", 1000, atlas) }).single()

        assertEquals(
            NotificationMessage("tel:+15551234567", "Atlas", "On my way", 1000, false, null, false),
            message
        )
    }

    @Test
    fun `group messages name the person and the group`() {
        val messages = parse(conversation("Family", isGroup = true) {
            addMessage("Dinner?", 1000, atlas)
            addMessage("Yes", 2000, juno)
        })

        assertEquals(listOf("Atlas", "Juno"), messages.map { it.senderName })
        assertTrue(messages.all { it.isGroup && it.groupName == "Family" && it.conversationTitle == "Family" })
    }

    @Test
    fun `a reply action and shortcut id are kept with the group`() {
        val remote = androidx.core.app.RemoteInput.Builder("reply").setLabel("Reply").build()
        val action = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            "Reply",
            android.app.PendingIntent.getBroadcast(
                context,
                0,
                android.content.Intent("reply"),
                android.app.PendingIntent.FLAG_IMMUTABLE,
            ),
        ).addRemoteInput(remote).build()

        val message = parse(build {
            setShortcutId("conv-family")
            setStyle(
                NotificationCompat.MessagingStyle(me)
                    .setConversationTitle("  Family  ")
                    .setGroupConversation(true)
                    .addMessage("Dinner?", 1000, atlas)
            )
            addAction(action)
        }).single()

        assertEquals("Family", message.conversationTitle)
        assertTrue(message.isGroup)
        assertEquals("conv-family", message.conversationKey)
        assertTrue(message.replyCapable)
        assertTrue(NotificationReplies.hasReply(build {
            setShortcutId("conv-family")
            addAction(action)
            setStyle(
                NotificationCompat.MessagingStyle(me)
                    .setGroupConversation(true)
                    .setConversationTitle("Family")
                    .addMessage("Dinner?", 1000, atlas)
            )
        }))
    }

    @Test
    fun `replies from the phone's owner are skipped`() {
        val messages = parse(conversation {
            addMessage("Coming?", 1000, atlas)
            addMessage("Yes", 2000, null as Person?)
            addMessage("In five", 3000, me)
        })

        assertEquals(listOf("Coming?"), messages.map { it.text })
    }

    @Test
    fun `the owner is recognized by name when there is no key or uri`() {
        val owner = Person.Builder().setName("Sam").build()
        val messages = parse(build {
            setStyle(
                NotificationCompat.MessagingStyle(owner)
                    .addMessage("Coming?", 1000, atlas)
                    .addMessage("In five", 2000, Person.Builder().setName("Sam").setKey("x").build())
                    // Another Sam, from the contacts.
                    .addMessage(
                        "Hi son", 3000,
                        Person.Builder().setName("Sam").setUri("tel:+15550001111").build()
                    )
            )
        })

        assertEquals(listOf("Coming?", "Hi son"), messages.map { it.text })
    }

    @Test
    fun `a photo is marked`() {
        val message = parse(conversation {
            addMessage(
                NotificationCompat.MessagingStyle.Message("Photo", 1000, atlas)
                    .setData("image/jpeg", android.net.Uri.parse("content://messages/1"))
            )
        }).single()

        assertTrue(message.hasMedia)
    }

    @Test
    fun `a plain message notification works without a messaging style`() {
        val message = parse(build {
            setCategory(NotificationCompat.CATEGORY_MESSAGE)
            setContentTitle("+1 555-123-4567")
            setContentText("Short…")
            setStyle(NotificationCompat.BigTextStyle().bigText("Short but complete"))
            setWhen(1234)
        }).single()

        assertEquals("+1 555-123-4567", message.senderName)
        assertEquals("Short but complete", message.text)
        assertEquals(1234, message.timestamp)
    }

    @Test
    fun `summaries, ongoing and other notifications are ignored`() {
        listOf(
            build {
                setContentTitle("2 new messages")
                setCategory(NotificationCompat.CATEGORY_MESSAGE)
                setGroup("g").setGroupSummary(true)
            },
            build {
                setContentTitle("Messages for web")
                setContentText("Connected")
                setCategory(NotificationCompat.CATEGORY_MESSAGE)
                setOngoing(true)
            },
            build { setContentTitle("Update available").setContentText("Tap to install") },
        ).forEach { assertEquals(ParseResult.NotAMessage, NotificationParser.parse(it, POSTED_AT)) }
    }

    @Test
    fun `text hidden by Android is not forwarded as a message`() {
        val hidden = conversation { addMessage("Sensitive notification content hidden", 1000, atlas) }

        assertEquals(ParseResult.Redacted, NotificationParser.parse(hidden, POSTED_AT))
    }

    companion object {
        private const val POSTED_AT = 5_000L
    }
}
