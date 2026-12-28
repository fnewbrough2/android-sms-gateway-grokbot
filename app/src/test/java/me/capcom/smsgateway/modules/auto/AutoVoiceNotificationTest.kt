package me.capcom.smsgateway.modules.auto

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import me.capcom.smsgateway.modules.notifications.NotificationsService
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookJson
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEventDTO
import me.capcom.smsgateway.testing.GatewayRule
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
class AutoVoiceNotificationTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val notifications = AutoVoiceNotifications(context)

    private fun card(announce: Boolean, portrait: Bitmap? = null) = AutoVoiceCard(
        botId = "atlas",
        botName = "Atlas",
        conversationId = "11111111-1111-1111-1111-111111111111",
        portrait = portrait,
        lines = listOf(AutoVoiceLine(true, "Tap Reply to talk with Atlas.", 1_700_000_000_000L)),
        announce = announce,
    )

    @Test
    fun `the voice channel is high importance and separate from the gateway channel`() {
        NotificationsService(context)
        val channel = context.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(NotificationsService.AUTO_VOICE_CHANNEL_ID)
        assertEquals("auto-voice-chat", channel.id)
        assertEquals("Android Auto Voice Chat", channel.name)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
        assertEquals(
            NotificationManager.IMPORTANCE_LOW,
            context.getSystemService(NotificationManager::class.java)
                .getNotificationChannel(NotificationsService.NOTIFICATION_CHANNEL_ID).importance,
        )
    }

    @Test
    fun `the card is a message with reply and mark-as-read`() {
        val portrait = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val notification = notifications.build(card(announce = true, portrait = portrait))
        assertEquals(NotificationsService.AUTO_VOICE_CHANNEL_ID, notification.channelId)
        assertEquals(Notification.CATEGORY_MESSAGE, notification.category)
        assertEquals(0, notification.flags and Notification.FLAG_ONLY_ALERT_ONCE)

        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        assertNotNull(style)
        assertEquals("Atlas", style!!.conversationTitle)
        val message = style.messages.single()
        assertEquals("atlas", message.person!!.key)
        assertEquals("Atlas", message.person!!.name)
        assertNotNull(message.person!!.icon)

        val reply = NotificationCompat.getAction(notification, 0)!!
        val read = NotificationCompat.getAction(notification, 1)!!
        assertEquals(NotificationCompat.Action.SEMANTIC_ACTION_REPLY, reply.semanticAction)
        assertEquals(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ, read.semanticAction)
        assertFalse(reply.showsUserInterface)
        assertFalse(read.showsUserInterface)
        assertEquals(AutoVoiceNotifications.KEY_TEXT_REPLY, reply.remoteInputs!!.single().resultKey)
        assertNull(read.remoteInputs)

        val replyIntent = shadowOf(reply.actionIntent)
        val readIntent = shadowOf(read.actionIntent)
        val component = ComponentName(context, AutoReplyReceiver::class.java)
        assertEquals(component, replyIntent.savedIntent.component)
        assertEquals(component, readIntent.savedIntent.component)
        assertEquals(AutoReplyReceiver.ACTION_REPLY, replyIntent.savedIntent.action)
        assertEquals(AutoReplyReceiver.ACTION_MARK_AS_READ, readIntent.savedIntent.action)
        assertTrue(replyIntent.flags and PendingIntent.FLAG_MUTABLE != 0)
        assertTrue(replyIntent.flags and PendingIntent.FLAG_UPDATE_CURRENT != 0)
        assertEquals(0, replyIntent.flags and PendingIntent.FLAG_IMMUTABLE)
        assertTrue(readIntent.flags and PendingIntent.FLAG_IMMUTABLE != 0)
        assertTrue(readIntent.flags and PendingIntent.FLAG_UPDATE_CURRENT != 0)
        assertEquals(0, readIntent.flags and PendingIntent.FLAG_MUTABLE)

        val quiet = notifications.build(card(announce = false))
        assertTrue(quiet.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertNull(
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(quiet)!!
                .messages.single().person!!.icon,
        )
    }

    @Test
    @Config(sdk = [33])
    fun `posting without notification permission does not throw`() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notifications.post(card(announce = false))
        assertEquals(
            0,
            context.getSystemService(NotificationManager::class.java).activeNotifications.size,
        )
    }

    @Test
    fun `the receiver is not exported`() {
        val info = context.packageManager.getReceiverInfo(ComponentName(context, AutoReplyReceiver::class.java), 0)
        assertFalse(info.exported)
    }
}

@RunWith(RobolectricTestRunner::class)
class AutoVoiceWebhookTest {
    @get:Rule
    val gateway = GatewayRule()

    @Test
    fun `auto voice serializes without the webhook key`() {
        val json = WebhookJson.gson.toJson(WebHookEvent.AutoVoice)
        assertEquals("\"auto:voice\"", json)
        assertEquals(WebHookEvent.AutoVoice, WebhookJson.gson.fromJson(json, WebHookEvent::class.java))

        val payload = AutoVoicePayload(
            conversationId = "11111111-1111-1111-1111-111111111111",
            botId = "atlas",
            botName = "Atlas",
            transcript = "hello there",
            sentAt = "2026-01-02T03:04:05Z",
        )
        val event = WebHookEventDTO("evt-1", "atlas", WebHookEvent.AutoVoice, "device-1", payload)
        val body = WebhookJson.gson.toJson(event)
        assertTrue(body.contains("\"event\":\"auto:voice\""))
        assertTrue(body.contains("\"transcript\":\"hello there\""))
        assertTrue(body.contains("\"source\":\"android_auto_notification\""))
        assertTrue(body.contains("\"sentAt\":\"2026-01-02T03:04:05Z\""))
        assertFalse(body.contains("relay-secret"))
        assertFalse(body.contains("whk_"))
        assertFalse(body.contains("https://"))
    }

    @Test
    fun `the webhook is signed with the bot key`() {
        val bot = gateway.addTarget("/voice") { copy(name = "Atlas") }
        gateway.server.enqueue(MockResponse(code = 200))
        var n = 0
        val webhook = gateway.get<AutoVoiceWebhook>().apply {
            ids = { "id-${++n}" }
            clock = { Instant.parse("2026-01-02T03:04:05Z") }
        }

        val result = webhook.send(bot, "11111111-1111-1111-1111-111111111111", "hello there")

        assertTrue(result.isSuccess)
        val request = gateway.takeRequest()
        val bytes = request.body!!.toByteArray()
        val text = bytes.toString(Charsets.UTF_8)
        assertTrue(text.contains("auto:voice"))
        assertTrue(text.contains("hello there"))
        assertFalse(text.contains(GatewayRule.SECRET))
        val mac = Mac.getInstance("HmacSHA256")
            .apply { init(SecretKeySpec(GatewayRule.SECRET.toByteArray(), "HmacSHA256")) }
            .doFinal(bytes)
            .joinToString("") { "%02x".format(it) }
        assertEquals("sha256=$mac", request.headers["X-Hub-Signature-256"])
        assertFalse(request.headers.toString().contains(GatewayRule.SECRET))
    }
}
