package me.capcom.smsgateway.modules.auto

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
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
import org.junit.Assert.assertFalse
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
import java.util.concurrent.atomic.AtomicLong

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
    fun `voice chat is ready only when it is on and a relay is set`() {
        val settings = gateway.get<AutoVoiceSettings>()
        val chat = chat(settings, AutoReplyRelayClient())
        assertFalse(chat.isReady())
        settings.enabled = true
        assertFalse(chat.isReady())
        settings.replyRelayUrl = "https://example.com/reply-relay"
        assertTrue(chat.isReady())
        settings.replyRelayUrl = " "
        assertFalse(chat.isReady())
    }

    @Test
    fun `opening again cancels the card, refreshes the prompt time, and alerts`() {
        val bot = gateway.addTarget("/voice") { copy(name = "Atlas") }
        val settings = readySettings()
        val notifications = RecordingNotifications(gateway.context)
        val first = 1_700_000_000_000L
        val second = 1_700_000_222_222L
        val times = AtomicLong(first)
        val chat = chat(settings, immediateRelay(), notifications).apply { clock = { times.get() } }

        chat.open("${AutoTab.Bots.id}/${bot.id}")
        awaitCard(bot.id)
        assertEquals(first, promptTime(bot.id))
        assertAlerts(bot.id)
        assertEquals(
            listOf("cancel:${bot.id}", "post:true:$first"),
            notifications.events,
        )

        times.set(second)
        chat.open("${AutoTab.Bots.id}/${bot.id}")
        awaitPromptTime(bot.id, second)
        assertAlerts(bot.id)
        assertEquals(
            listOf(
                "cancel:${bot.id}",
                "post:true:$first",
                "cancel:${bot.id}",
                "post:true:$second",
            ),
            notifications.events,
        )
        assertEquals(listOf("Tap Reply to talk with Atlas."), cardMessages(bot.id))
    }

    @Test
    fun `opening after a reply cancels the card again and the reply itself alerts`() {
        val bot = gateway.addTarget("/voice") { copy(name = "Atlas") }
        gateway.server.enqueue(MockResponse(code = 200))
        val settings = readySettings()
        val notifications = RecordingNotifications(gateway.context)
        val first = 1_700_000_000_000L
        val second = 1_700_000_333_333L
        val times = AtomicLong(first)
        val chat = chat(settings, immediateRelay(), notifications).apply { clock = { times.get() } }

        chat.open("${AutoTab.Bots.id}/${bot.id}")
        awaitCard(bot.id)
        chat.submitReply(bot.id, "hello there")
        awaitMessage(bot.id, "ok")
        assertAlerts(bot.id)
        assertEquals(
            listOf(
                "cancel:${bot.id}",
                "post:true:$first",
                "post:false:$first",
                "post:true:$first",
            ),
            notifications.events,
        )

        times.set(second)
        chat.open("${AutoTab.Bots.id}/${bot.id}")
        awaitPromptTime(bot.id, second)
        assertAlerts(bot.id)
        assertEquals("cancel:${bot.id}", notifications.events[4])
        assertEquals("post:true:$second", notifications.events[5])
        val texts = cardMessages(bot.id)
        assertEquals("Tap Reply to talk with Atlas.", texts.first())
        assertTrue(texts.contains("hello there"))
        assertTrue(texts.contains("ok"))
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

    private fun readySettings() = gateway.get<AutoVoiceSettings>().apply {
        enabled = true
        replyRelayUrl = "https://example.com/reply-relay"
        setReplyRelaySecret("relay-secret")
    }

    private fun immediateRelay() = AutoReplyRelayClient(
        transport = { _, _ ->
            RelayHttpResponse(200, """{"text":"ok","conversationId":"ignored","botId":"a","botName":"A"}""")
        },
    )

    private fun chat(
        settings: AutoVoiceSettings,
        relay: AutoReplyRelayClient,
        notifications: AutoVoiceNotifications = gateway.get(),
    ) = AutoVoiceChat(
        gateway.context,
        settings,
        gateway.get(),
        gateway.get(),
        notifications,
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

    private fun notification(botId: String) = gateway.context.getSystemService(NotificationManager::class.java)
        .activeNotifications
        .single { it.id == AutoVoiceNotifications.notificationId(botId) }
        .notification

    private fun cardMessages(botId: String): List<String> =
        NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification(botId))!!
            .messages.map { it.text.toString() }

    private fun promptTime(botId: String): Long =
        NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification(botId))!!
            .messages.first { it.text.toString().startsWith("Tap Reply") }.timestamp

    private fun assertAlerts(botId: String) {
        assertEquals(0, notification(botId).flags and Notification.FLAG_ONLY_ALERT_ONCE)
    }

    private fun awaitPromptTime(botId: String, at: Long) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (runCatching { promptTime(botId) }.getOrNull() != at) {
            check(System.nanoTime() < deadline) { "The prompt time was not refreshed" }
            Thread.sleep(20)
        }
    }

    private fun awaitMessage(botId: String, text: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (runCatching { cardMessages(botId) }.getOrNull()?.contains(text) != true) {
            check(System.nanoTime() < deadline) { "The card never showed $text" }
            Thread.sleep(20)
        }
    }

    private fun conversationId(json: String): String =
        JsonParser.parseString(json).asJsonObject.getAsJsonObject("payload").get("conversationId").asString

    private fun pendingResult(receiver: BroadcastReceiver): Any? {
        val field = BroadcastReceiver::class.java.getDeclaredField("mPendingResult")
        field.isAccessible = true
        return field.get(receiver)
    }
}

private class RecordingNotifications(context: Context) : AutoVoiceNotifications(context) {
    private val recorded = mutableListOf<String>()
    val events: List<String> get() = synchronized(recorded) { recorded.toList() }

    override fun cancel(botId: String) {
        synchronized(recorded) { recorded += "cancel:$botId" }
        super.cancel(botId)
    }

    override fun post(card: AutoVoiceCard) {
        val prompt = card.lines.first { it.text.startsWith("Tap Reply") }.at
        synchronized(recorded) { recorded += "post:${card.announce}:$prompt" }
        super.post(card)
    }
}
