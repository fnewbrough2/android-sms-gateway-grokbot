package me.capcom.smsgateway.ui.grokbot

import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.appcompat.view.ContextThemeWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.avatars.BotAvatars
import me.capcom.smsgateway.modules.voice.BotVoiceIntros
import me.capcom.smsgateway.modules.avatars.InitialsDrawable
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.db.LastDelivery
import me.capcom.smsgateway.modules.webhooks.db.WebhookStatus
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.testing.Pictures
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class BotDirectoryViewModelTest {
    @get:Rule
    val gateway = GatewayRule()

    private val targets by lazy { gateway.get<WebhookTargetsService>() }
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val directory by lazy {
        BotDirectoryViewModel(targets, gateway.get(), gateway.get(), gateway.get()).apply { bots.observeForever {} }
    }

    @After
    fun stop() = scope.cancel()

    /** Room and the network answer on their own threads. */
    private fun awaitBots(condition: (Map<String, BotCard>) -> Boolean): Map<String, BotCard> {
        val end = System.nanoTime() + 10_000_000_000
        while (System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            directory.bots.value?.associateBy { it.bot.name }?.takeIf(condition)?.let { return it }
            Thread.sleep(10)
        }
        throw AssertionError("Still ${directory.bots.value}")
    }

    @Test
    fun `a bot needs a secret until it is set`() {
        gateway.addTarget { copy(name = "Atlas") }
        targets.saveImported(listOf(targets.newTarget().copy(name = "Hermes", url = "https://example.com")), emptyMap())

        val before = awaitBots { it.size == 2 }
        assertTrue(before.getValue("Atlas").hasSecret)
        assertTrue(before.getValue("Atlas").canPing)
        assertFalse(before.getValue("Hermes").hasSecret)
        assertFalse(before.getValue("Hermes").canPing)

        targets.setSecret(before.getValue("Hermes").bot.id, "whk_h")
        awaitBots { it.getValue("Hermes").hasSecret }
    }

    @Test
    fun `there is one default bot`() {
        gateway.addTarget { copy(name = "Atlas") }
        gateway.addTarget { copy(name = "Hermes", isDefault = false) }
        val hermes = awaitBots { it.size == 2 }.getValue("Hermes").bot

        directory.setDefault(hermes)

        val after = awaitBots { it.getValue("Hermes").bot.isDefault }
        assertFalse(after.getValue("Atlas").bot.isDefault)
    }

    @Test
    fun `a ping shows up on the card of its bot only`() {
        gateway.addTarget("/atlas") { copy(name = "Atlas") }
        gateway.addTarget("/hermes") { copy(name = "Hermes", isDefault = false) }
        gateway.server.enqueue(MockResponse(code = 202))
        val outcomes = mutableListOf<PingOutcome>()
        val bots = awaitBots { it.size == 2 }
        scope.launch { directory.pingOutcomes.collect(outcomes::add) }

        directory.ping(bots.getValue("Atlas").bot)

        val after = awaitBots { it.getValue("Atlas").run { lastDelivery != null && !isPinging } }
        assertEquals("/atlas", gateway.takeRequest().url.encodedPath)
        val delivery = after.getValue("Atlas").lastDelivery!!
        assertEquals(202, delivery.httpCode)
        assertEquals(WebHookEvent.SystemPing.value, delivery.event)
        assertNull(after.getValue("Hermes").lastDelivery)
        assertEquals(listOf("Atlas" to true), outcomes.map { it.bot.name to it.result.isSuccess })
    }

    @Test
    fun `the last delivery in words`() {
        val now = 1_700_000_000_000
        fun text(delivery: LastDelivery?) = BotTexts.lastDelivery(gateway.context, delivery, now)
        val delivery = LastDelivery(
            targetId = "a", event = "sms:received", status = WebhookStatus.COMPLETED,
            httpCode = 200, latencyMs = 143, error = null, attemptedAt = now - 5_000,
        )

        assertEquals("Nothing sent yet", text(null))
        assertEquals("Last delivery: HTTP 200 in 143 ms · just now", text(delivery))
        assertEquals(
            "Test ping: HTTP 200 in 143 ms · 2 minutes ago",
            text(delivery.copy(event = "system:ping", attemptedAt = now - 125_000))
        )
        assertEquals(
            "Last delivery: Timed out · just now · will retry",
            text(delivery.copy(status = WebhookStatus.FAILED, httpCode = null, error = "Timed out"))
        )
    }

    @Test
    fun `a card warns when a bot gets nothing`() {
        val bot = gateway.addTarget { copy(name = "Atlas", isDefault = false, prefixes = listOf("atlas:")) }
        fun rules(bot: WebhookTarget) = BotTexts.rules(gateway.context, bot)

        assertNull(rules(bot))
        assertEquals(gateway.context.getString(R.string.target_gets_none), rules(bot.copy(prefixes = emptyList())))
        assertNull(rules(bot.copy(prefixes = emptyList(), isDefault = true)))
        assertEquals(
            gateway.context.getString(R.string.bot_default_off),
            rules(bot.copy(isDefault = true, enabled = false))
        )
        assertEquals("From: +1555", rules(bot.copy(senders = listOf("+1555"))))
    }

    @Test
    fun `a card shows the picture of its bot, or initials`() {
        val atlas = gateway.addTarget("/atlas") { copy(name = "Atlas") }
        gateway.addTarget("/hermes") { copy(name = "Hermes Two", isDefault = false) }
        assertTrue(awaitBots { it.size == 2 }.values.all { it.picture == null })

        gateway.get<BotAvatars>().set(atlas.id, Pictures.avatar(Color.RED))
        gateway.get<BotVoiceIntros>().set(atlas.id, "OggS".toByteArray(Charsets.ISO_8859_1), "audio/ogg")
        val cards = awaitBots { it.getValue("Atlas").picture != null && it.getValue("Atlas").hasVoiceIntro }
        assertNull(cards.getValue("Hermes Two").picture)
        assertFalse(cards.getValue("Hermes Two").hasVoiceIntro)

        val listener = object : BotCardAdapter.Listener {
            override fun onOpen(card: BotCard) = Unit
            override fun onEnabled(card: BotCard, enabled: Boolean) = Unit
            override fun onDefault(card: BotCard) = Unit
            override fun onPing(card: BotCard) = Unit
            override fun onSetSecret(card: BotCard) = Unit
            override fun onPreview(card: BotCard) = Unit
        }
        val adapter = BotCardAdapter(listener).apply { submitList(cards.values.toList()) }
        shadowOf(Looper.getMainLooper()).idle()
        val parent = FrameLayout(ContextThemeWrapper(gateway.context, R.style.Theme_SmsGateway))
        // One holder for both, like a list that is scrolled.
        val holder = adapter.createViewHolder(parent, 0)
        fun shown(name: String): Any? {
            adapter.bindViewHolder(holder, adapter.currentList.indexOfFirst { it.bot.name == name })
            return holder.itemView.findViewById<ImageView>(R.id.imageBot).drawable
        }
        assertEquals(cards.getValue("Atlas").picture, (shown("Atlas") as BitmapDrawable).bitmap)
        assertEquals("HT", (shown("Hermes Two") as InitialsDrawable).initials)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, holder.itemView.findViewById<View>(R.id.imageBot).importantForAccessibility)
    }
}
