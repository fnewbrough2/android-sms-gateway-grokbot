package me.capcom.smsgateway.modules.auto

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Intent
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import me.capcom.smsgateway.testing.GatewayRule
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class AutoVoiceChatTest {
    @get:Rule
    val gateway = GatewayRule()

    private val chats = mutableListOf<AutoVoiceChat>()

    @Before
    fun allowNotifications() {
        shadowOf(gateway.context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun stopChats() {
        chats.forEach { it.onCarDisconnected() }
    }

    @Test
    fun `each spoken turn uses a new conversation id and keeps the card`() {
        val bot = gateway.addTarget("/voice") { copy(name = "Atlas") }
        gateway.server.enqueue(MockResponse(code = 200))
        gateway.server.enqueue(MockResponse(code = 200))
        val settings = gateway.get<AutoVoiceSettings>().apply {
            enabled = true
            replyRelayUrl = "https://example.com/reply-relay"
            setReplyRelaySecret("relay-secret")
        }
        val chat = chat(settings, AutoReplyRelayClient(
            transport = { _, _ ->
                RelayHttpResponse(200, """{"text":"ok","conversationId":"ignored","botId":"a","botName":"A"}""")
            },
        ))
        chat.open("${AutoTab.Bots.id}/${bot.id}")
        awaitCard(bot.id)

        chat.submitReply(bot.id, "first turn")
        val first = conversationId(gateway.takeRequest().body!!.toByteArray().toString(Charsets.UTF_8))
        chat.submitReply(bot.id, "second turn")
        val second = conversationId(gateway.takeRequest().body!!.toByteArray().toString(Charsets.UTF_8))

        assertNotEquals(first, second)
        assertTrue(AutoReplyRelayClient.isConversationId(first))
        assertTrue(AutoReplyRelayClient.isConversationId(second))
        val texts = cardMessages(bot.id)
        assertTrue(texts.contains("first turn"))
        assertTrue(texts.contains("second turn"))
        assertTrue(texts.contains("Tap Reply to talk with Atlas."))
    }

    @Test
    fun `the receiver returns while the poll is still running and a disconnect cancels it`() {
        val bot = gateway.addTarget("/voice") { copy(name = "Atlas") }
        gateway.server.enqueue(MockResponse(code = 200))
        val settings = gateway.get<AutoVoiceSettings>().apply {
            enabled = true
            replyRelayUrl = "https://example.com/reply-relay"
            setReplyRelaySecret("relay-secret")
        }
        val polls = AtomicInteger()
        val asleep = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val chat = chat(settings, AutoReplyRelayClient(
            transport = { _, _ ->
                polls.incrementAndGet()
                RelayHttpResponse(404, null)
            },
            sleep = {
                // Counted down before the wait, so disconnect always lands on this suspension.
                asleep.countDown()
                try {
                    delay(60_000)
                } catch (e: CancellationException) {
                    cancelled.countDown()
                    throw e
                }
            },
        ))
        gateway.koin.declare(chat, allowOverride = true)
        chat.open("${AutoTab.Bots.id}/${bot.id}")
        awaitCard(bot.id)

        val receiver = AutoReplyReceiver()
        val intent = Intent(AutoReplyReceiver.ACTION_REPLY).apply {
            putExtra(AutoReplyReceiver.EXTRA_BOT_ID, bot.id)
            val results = Bundle()
            results.putCharSequence(AutoVoiceNotifications.KEY_TEXT_REPLY, "hello there")
            RemoteInput.addResultsToIntent(
                arrayOf(RemoteInput.Builder(AutoVoiceNotifications.KEY_TEXT_REPLY).build()),
                this,
                results,
            )
        }
        receiver.onReceive(gateway.context, intent)

        assertTrue("the poll did not reach its wait", asleep.await(30, TimeUnit.SECONDS))
        assertNull(pendingResult(receiver))
        assertEquals(1, polls.get())
        assertEquals(1, cancelled.count)
        assertTrue(cardMessages(bot.id).contains("hello there"))

        chat.onCarDisconnected()
        assertTrue("disconnect did not cancel the poll", cancelled.await(30, TimeUnit.SECONDS))
        assertEquals(1, polls.get())
    }

    private fun chat(settings: AutoVoiceSettings, relay: AutoReplyRelayClient) = AutoVoiceChat(
        gateway.context,
        settings,
        gateway.get(),
        gateway.get(),
        gateway.get(),
        gateway.get(),
        relay,
    ).also { chats += it }

    private fun awaitCard(botId: String) {
        val manager = gateway.context.getSystemService(NotificationManager::class.java)
        val id = AutoVoiceNotifications.notificationId(botId)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (manager.activeNotifications.none { it.id == id }) {
            check(System.nanoTime() < deadline) { "The voice card was not posted" }
            Thread.sleep(20)
        }
    }

    private fun cardMessages(botId: String): List<String> {
        val manager = gateway.context.getSystemService(NotificationManager::class.java)
        val notification = manager.activeNotifications
            .single { it.id == AutoVoiceNotifications.notificationId(botId) }
            .notification
        return NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)!!
            .messages.map { it.text.toString() }
    }

    private fun conversationId(json: String): String =
        JsonParser.parseString(json).asJsonObject.getAsJsonObject("payload").get("conversationId").asString

    private fun pendingResult(receiver: BroadcastReceiver): Any? {
        val field = BroadcastReceiver::class.java.getDeclaredField("mPendingResult")
        field.isAccessible = true
        return field.get(receiver)
    }
}
