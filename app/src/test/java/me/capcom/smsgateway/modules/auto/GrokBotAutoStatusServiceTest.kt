@file:Suppress("DEPRECATION")

package me.capcom.smsgateway.modules.auto

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.speech.tts.TextToSpeech
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaBrowserCompat.MediaItem
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.PlaybackStateCompat.STATE_BUFFERING
import android.support.v4.media.session.PlaybackStateCompat.STATE_PLAYING
import android.support.v4.media.session.PlaybackStateCompat.STATE_STOPPED
import androidx.appcompat.app.AppCompatActivity
import androidx.media.MediaBrowserServiceCompat
import androidx.media.MediaBrowserServiceCompat.BrowserRoot
import androidx.media.utils.MediaConstants
import androidx.preference.SwitchPreferenceCompat
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.avatars.BotAvatars
import me.capcom.smsgateway.modules.voice.BotVoiceIntros
import me.capcom.smsgateway.modules.notifications.NotificationsService
import me.capcom.smsgateway.modules.receiver.ReceiverService
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import me.capcom.smsgateway.modules.receiver.dedup.MessageChannel
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.testing.Pictures
import me.capcom.smsgateway.ui.SettingsFragment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowTextToSpeech
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Date

@RunWith(RobolectricTestRunner::class)
class GrokBotAutoStatusServiceTest {
    @get:Rule
    val gateway = GatewayRule()

    private val looper = shadowOf(Looper.getMainLooper())
    private val audio get() = shadowOf(gateway.context.getSystemService(AudioManager::class.java))
    private val component get() = ComponentName(gateway.context, GrokBotAutoStatusService::class.java)
    private val controller by lazy { Robolectric.buildService(GrokBotAutoStatusService::class.java) }
    private val service get() = controller.get()
    private val tts get() = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())

    @Before
    fun create() {
        controller.create()
    }

    @After
    fun destroy() {
        controller.destroy()
    }

    /** Steps through the main thread one task at a time, so that no state is skipped. */
    private fun waitUntil(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!condition()) {
            assertTrue("Timeout: $what", System.nanoTime() < end)
            if (looper.isIdle) Thread.sleep(5) else looper.runOneTask()
        }
    }

    private val state get() = service.session.controller.playbackState

    /** Robolectric's controller has no metadata. */
    private fun metadata() = ReflectionHelpers.getField<MediaMetadataCompat>(
        ReflectionHelpers.getField(service.session, "mImpl"), "mMetadata"
    )

    private fun nowPlaying() = metadata().getString(MediaMetadataCompat.METADATA_KEY_TITLE)

    private fun waitFor(expected: Int) = waitUntil("state $expected") { state.state == expected }

    private fun voiceCards() =
        gateway.context.getSystemService(NotificationManager::class.java).activeNotifications
            .filter { it.id >= 20_000 }

    private fun awaitVoiceCard(botId: String) {
        val id = AutoVoiceNotifications.notificationId(botId)
        waitUntil("voice card") { voiceCards().any { it.id == id } }
    }

    private fun engineStarts(status: Int = TextToSpeech.SUCCESS) {
        waitUntil("engine") { ShadowTextToSpeech.getLastTextToSpeechInstance() != null }
        tts.onInitListener.onInit(status)
    }

    private fun speak(id: String = "status/cloud") {
        service.controls.onPlayFromMediaId(id, null)
        engineStarts()
        waitFor(STATE_PLAYING)
    }

    /** Play publishes the Talk action in the same state as PLAYING, a task later on a busy looper. */
    private fun waitForTalk() = waitUntil("talk action") {
        state.customActions.any { it.action == GrokBotAutoStatusService.ACTION_TALK }
    }

    private fun assertQuiet() {
        assertEquals(STATE_STOPPED, state.state)
        assertFalse(service.session.isActive)
        assertEquals(audio.lastAudioFocusRequest?.audioFocusRequest, audio.lastAbandonedAudioFocusRequest)
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    //region Browsing
    /** A real client that is bound to the service, like the one in the car. */
    private fun browser(block: (MediaBrowserCompat) -> Unit) {
        shadowOf(gateway.context as Application).setComponentNameAndServiceForBindService(
            component, service.onBind(Intent(MediaBrowserServiceCompat.SERVICE_INTERFACE))
        )
        var isConnected = false
        val browser = MediaBrowserCompat(
            gateway.context, component,
            object : MediaBrowserCompat.ConnectionCallback() {
                override fun onConnected() {
                    isConnected = true
                }
            },
            null
        )
        browser.connect()
        waitUntil("connection") { isConnected }
        block(browser)
        browser.disconnect()
    }

    private fun MediaBrowserCompat.children(id: String): List<MediaItem> {
        var items: List<MediaItem>? = null
        val callback = object : MediaBrowserCompat.SubscriptionCallback() {
            override fun onChildrenLoaded(parentId: String, children: MutableList<MediaItem>) {
                items = children
            }
        }
        subscribe(id, callback)
        waitUntil("children of $id") { items != null }
        unsubscribe(id, callback)
        return items!!
    }

    @Test
    fun `the car sees three tabs with playable lists`() = browser { browser ->
        gateway.addTarget("/atlas") { copy(name = "Atlas") }
        assertEquals(GrokBotAutoStatusService.ROOT_ID, browser.root)
        listOf(
            MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
            MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
        ).forEach {
            assertEquals(
                MediaConstants.DESCRIPTION_EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM, browser.extras!!.getInt(it)
            )
        }

        val tabs = browser.children(browser.root)
        assertEquals(listOf("Status", "Bots", "Recent"), tabs.map { it.description.title })
        assertTrue(tabs.all { it.isBrowsable && !it.isPlayable && it.description.iconUri != null })

        val lists = tabs.associate { it.mediaId!! to browser.children(it.mediaId!!) }
        assertTrue(lists.values.flatten().all { it.isPlayable && !it.isBrowsable })
        assertEquals(
            listOf("Cloud Server", "RCS listener", "Delivery queue", "Last forwarded message"),
            lists.getValue("status").map { it.description.title }
        )
        assertEquals(listOf("Atlas"), lists.getValue("bots").map { it.description.title })
        assertEquals(listOf("No messages yet"), lists.getValue("recent").map { it.description.title })
        assertEquals(emptyList<MediaItem>(), browser.children("unknown"))
    }

    @Test
    fun `bots and their messages have a picture or initials in the car`() = browser { browser ->
        val atlas = gateway.addTarget("/atlas") { copy(name = "Atlas") }
        gateway.addTarget("/juno") { copy(name = "Juno", isDefault = false) }
        gateway.get<BotAvatars>().set(atlas.id, Pictures.avatar(Color.RED))
        runBlocking {
            gateway.get<ReceiverService>().process(
                gateway.context, InboxMessage.Text("gate word is swordfish", "+15555550123", Date(), null),
                MessageChannel.SmsBroadcast
            )
        }

        val (withPicture, withInitials) = browser.children("bots").map { it.description }
        val message = browser.children("recent").single().description
        listOf(withPicture, withInitials, message).forEach {
            assertEquals(128 to 128, it.iconBitmap!!.run { width to height })
        }
        assertTrue(Pictures.isLike(Color.RED, withPicture.iconBitmap!!.getPixel(64, 64)))
        assertTrue(Pictures.isLike(Color.RED, message.iconBitmap!!.getPixel(64, 64)))
        assertTrue(withInitials.iconBitmap!!.sameAs(gateway.get<BotAvatars>().initials("Juno", withInitials.mediaId!!.substringAfter('/'))))
        assertTrue(browser.children("status").all { it.description.iconBitmap == null })

        // The icon is the only thing that was added.
        listOf(withPicture, withInitials, message).forEach {
            assertNull(it.iconUri)
            assertNull(it.description)
            assertNull(it.extras?.keySet()?.firstOrNull())
            val text = "${it.mediaId} ${it.title} ${it.subtitle}"
            listOf("swordfish", "5555", "0123", "example", "http", "whk_", "base64").forEach { private ->
                assertFalse("$private in $text", text.contains(private))
            }
        }
    }

    @Test
    fun `nothing is shown or spoken when it is turned off`() {
        browser { browser ->
            gateway.get<AutoStatusSettings>().enabled = false
            listOf(browser.root, "status", "bots", "recent").forEach {
                assertEquals(it, emptyList<MediaItem>(), browser.children(it))
            }
        }
        browser { browser ->
            assertEquals(GrokBotAutoStatusService.EMPTY_ROOT_ID, browser.root)
            assertEquals(emptyList<MediaItem>(), browser.children(browser.root))
        }
        service.controls.onPlayFromMediaId("status/cloud", null)
        looper.idle()
        assertEquals(STATE_STOPPED, state.state)
        assertNull(ShadowTextToSpeech.getLastTextToSpeechInstance())
    }

    @Test
    fun `other apps and requests to resume get no root`() {
        assertNull(service.onGetRoot("com.example.player", 10_234, null))
        assertNotNull(service.onGetRoot(gateway.context.packageName, Process.myUid(), null))
        val resume = Bundle().apply { putBoolean(BrowserRoot.EXTRA_RECENT, true) }
        assertNull(service.onGetRoot(gateway.context.packageName, Process.myUid(), resume))
    }

    @Test
    fun `the switch in the settings hides the app from the car`() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).run {
            get().setTheme(R.style.Theme_SmsGateway)
            setup()
            get()
        }
        val fragment = SettingsFragment()
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()
        val switch = fragment.findPreference<SwitchPreferenceCompat>(AutoStatusSettings.KEY)!!
        fun state() = gateway.context.packageManager.getComponentEnabledSetting(component)

        assertTrue(switch.isChecked)
        assertTrue(gateway.get<AutoStatusSettings>().enabled)

        switch.performClick()
        assertFalse(gateway.get<AutoStatusSettings>().enabled)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state())

        switch.performClick()
        assertTrue(gateway.get<AutoStatusSettings>().enabled)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, state())
    }
    //endregion

    //region Speaking
    @Test
    fun `a tap speaks one sentence, lowers the music and gives the audio back`() {
        service.controls.onPlayFromMediaId("status/cloud", null)
        assertEquals(STATE_BUFFERING, state.state)
        assertTrue(service.session.isActive)
        assertNotNull(shadowOf(service).lastForegroundNotification)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK, service.foregroundServiceType)
        assertNull("no focus before there is something to say", audio.lastAudioFocusRequest)

        engineStarts()
        waitFor(STATE_PLAYING)
        val request = audio.lastAudioFocusRequest.audioFocusRequest
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, request.focusGain)
        assertEquals(AudioAttributes.USAGE_ASSISTANT, request.audioAttributes.usage)
        assertNull(audio.lastAbandonedAudioFocusRequest)
        assertEquals(listOf("The Cloud Server is on, but the gateway is stopped."), tts.spokenTextList)
        assertEquals("Cloud Server", nowPlaying())

        waitFor(STATE_STOPPED)
        assertQuiet()
        assertNull(state.errorMessage)
    }

    @Test
    fun `the bot is on the screen while it is spoken about`() {
        val atlas = gateway.addTarget("/atlas") { copy(name = "Atlas") }
        gateway.get<BotAvatars>().set(atlas.id, Pictures.avatar(Color.RED))
        val art = listOf(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON)

        speak("bots/${atlas.id}")
        assertEquals("Atlas", nowPlaying())
        art.forEach { key ->
            val portrait: Bitmap = metadata().getBitmap(key)!!
            assertEquals(128 to 128, portrait.width to portrait.height)
            assertTrue(Pictures.isLike(Color.RED, portrait.getPixel(64, 64)))
        }
        assertEquals(
            setOf(
                MediaMetadataCompat.METADATA_KEY_MEDIA_ID, MediaMetadataCompat.METADATA_KEY_TITLE,
                MediaMetadataCompat.METADATA_KEY_ARTIST,
            ) + art,
            metadata().keySet()
        )
        waitFor(STATE_STOPPED)

        service.controls.onPlayFromMediaId("status/cloud", null)
        waitFor(STATE_PLAYING)
        assertEquals("Cloud Server", nowPlaying())
        art.forEach { assertNull(metadata().getBitmap(it)) }
    }

    @Test
    fun `talk is on a bot when voice chat is ready and opens the card without replaying`() {
        val atlas = gateway.addTarget("/atlas") { copy(name = "Atlas") }
        gateway.get<BotVoiceIntros>().set(
            atlas.id,
            "OggS".toByteArray(Charsets.ISO_8859_1).copyOf(64),
            "audio/ogg",
        )
        shadowOf(gateway.context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val voice = gateway.get<AutoVoiceSettings>()
        voice.enabled = true
        voice.replyRelayUrl = "https://example.com/reply-relay"

        speak("status/cloud")
        assertTrue(state.customActions.isEmpty())
        val spoken = tts.spokenTextList.toList()
        service.controls.onCustomAction(GrokBotAutoStatusService.ACTION_TALK, null)
        assertEquals(STATE_PLAYING, state.state)
        assertEquals(spoken, tts.spokenTextList)
        assertTrue(voiceCards().isEmpty())
        waitFor(STATE_STOPPED)

        speak("recent/none")
        assertTrue(state.customActions.isEmpty())
        waitFor(STATE_STOPPED)

        speak("bots/${atlas.id}")
        waitForTalk()
        val talk = state.customActions.single()
        assertEquals(GrokBotAutoStatusService.ACTION_TALK, talk.action)
        assertEquals("Talk", talk.name.toString())
        assertEquals(R.drawable.ic_mic, talk.icon)
        val beforeTalk = tts.spokenTextList.toList()

        service.controls.onCustomAction(GrokBotAutoStatusService.ACTION_TALK, null)
        looper.idle()
        assertEquals(beforeTalk, tts.spokenTextList)
        assertTrue(tts.isStopped)
        assertEquals(STATE_STOPPED, state.state)
        awaitVoiceCard(atlas.id)
        val notification = voiceCards().single { it.id == AutoVoiceNotifications.notificationId(atlas.id) }.notification
        assertEquals(0, notification.flags and Notification.FLAG_ONLY_ALERT_ONCE)
        waitForTalk()
        assertEquals(GrokBotAutoStatusService.ACTION_TALK, state.customActions.single().action)

        voice.enabled = false
        speak("bots/${atlas.id}")
        assertTrue(state.customActions.isEmpty())
        waitFor(STATE_STOPPED)

        voice.enabled = true
        voice.replyRelayUrl = null
        speak("bots/${atlas.id}")
        assertTrue(state.customActions.isEmpty())
    }

    @Test
    fun `a bot with an introduction plays the clip, and reads the sentence if that fails`() {
        val atlas = gateway.addTarget("/atlas") { copy(name = "Atlas") }
        val clip = "OggS".toByteArray(Charsets.ISO_8859_1).copyOf(64)
        gateway.get<BotVoiceIntros>().set(atlas.id, clip, "audio/ogg")

        service.controls.onPlayFromMediaId("bots/${atlas.id}", null)
        engineStarts()
        waitFor(STATE_PLAYING)
        assertEquals(listOf("Atlas is on, but was not active lately."), tts.spokenTextList)
        val request = audio.lastAudioFocusRequest.audioFocusRequest
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, request.focusGain)
        assertTrue(request.willPauseWhenDucked())
        waitFor(STATE_STOPPED)
        assertQuiet()
    }

    @Test
    fun `a speech engine that fails to start does not stop a clip`() {
        val problems = mutableListOf<Speaker.Problem?>()
        val speaker = Speaker(gateway.context, object : Speaker.Listener {
            override fun onSpeaking() = Unit
            override fun onFinished(problem: Speaker.Problem?) {
                problems += problem
            }
        })
        // A known clip, so preparing it stays queued instead of failing at once.
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(1_000, 10_000) }
        try {
            looper.pause()
            speaker.speak("The Cloud Server is on, but the gateway is stopped.")
            val engine = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
            engine.onInitListener.onInit(TextToSpeech.ERROR)
            speaker.play("OggS".toByteArray(Charsets.ISO_8859_1).copyOf(64), "audio/ogg", "Atlas is on.")
            // The failed bind was posted before the clip, so it is the next task.
            looper.runOneTask()
            assertFalse(problems.contains(Speaker.Problem.NoVoice))
        } finally {
            speaker.close()
            ShadowMediaPlayer.resetStaticState()
        }
    }

    @Test
    fun `another tap stops the introduction that is already playing`() {
        val atlas = gateway.addTarget("/atlas") { copy(name = "Atlas") }
        val juno = gateway.addTarget("/juno") { copy(name = "Juno", isDefault = false) }
        val clip = "OggS".toByteArray(Charsets.ISO_8859_1).copyOf(64)
        gateway.get<BotVoiceIntros>().set(atlas.id, clip, "audio/ogg")
        gateway.get<BotVoiceIntros>().set(juno.id, clip, "audio/ogg")

        service.controls.onPlayFromMediaId("bots/${atlas.id}", null)
        engineStarts()
        waitFor(STATE_PLAYING)
        service.controls.onPlayFromMediaId("bots/${juno.id}", null)
        waitUntil("second bot") {
            tts.spokenTextList.lastOrNull() == "Juno is on, but was not active lately." && state.state == STATE_PLAYING
        }
        assertEquals(1, tts.spokenTextList.count { it.startsWith("Atlas") })
        waitFor(STATE_STOPPED)
        assertQuiet()
    }

    @Test
    fun `stop, pause and a call end the sentence at once`() {
        listOf(
            { service.controls.onStop() },
            { service.controls.onPause() },
            { audio.lastAudioFocusRequest.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) },
        ).forEach { interrupt ->
            speak()
            interrupt()
            assertTrue(tts.isStopped)
            assertQuiet()
            // The engine reports the end of the old sentence later.
            looper.idle()
            assertQuiet()
        }
    }

    @Test
    fun `another tap replaces the sentence`() {
        speak()
        service.controls.onPlayFromMediaId("status/rcs", null)
        waitUntil("second sentence") { tts.spokenTextList.size == 2 && state.state == STATE_PLAYING }
        assertEquals("Forwarding RCS messages is turned off.", tts.spokenTextList.last())
        waitFor(STATE_STOPPED)
        assertQuiet()
    }

    @Test
    fun `play repeats the last sentence, and says nothing when the car connects`() {
        service.controls.onPlay()
        looper.idle()
        assertEquals(STATE_STOPPED, state.state)
        assertNull(ShadowTextToSpeech.getLastTextToSpeechInstance())

        speak()
        waitFor(STATE_STOPPED)
        service.controls.onPlay()
        waitFor(STATE_PLAYING)
        assertEquals(1, tts.spokenTextList.toSet().size)
    }

    @Test
    fun `it doesn't talk over a call`() {
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        service.controls.onPlayFromMediaId("status/cloud", null)
        engineStarts()
        waitFor(STATE_STOPPED)
        assertEquals("Can't speak right now", state.errorMessage)
        assertEquals(emptyList<String>(), tts.spokenTextList)
        assertFalse(service.session.isActive)
    }

    @Test
    fun `a phone without a voice says so, and the next tap tries again`() {
        service.controls.onPlayFromMediaId("status/cloud", null)
        engineStarts(TextToSpeech.ERROR)
        waitFor(STATE_STOPPED)
        assertEquals("Text-to-speech doesn't work on this phone", state.errorMessage)
        assertTrue(tts.isShutdown)

        val broken = ShadowTextToSpeech.getLastTextToSpeechInstance()
        service.controls.onPlayFromMediaId("status/cloud", null)
        waitUntil("new engine") { ShadowTextToSpeech.getLastTextToSpeechInstance() !== broken }
        engineStarts()
        waitFor(STATE_PLAYING)
        assertNull(state.errorMessage)
    }

    @Test
    fun `an engine that never answers doesn't block anything`() {
        service.controls.onPlayFromMediaId("status/cloud", null)
        waitUntil("engine") { ShadowTextToSpeech.getLastTextToSpeechInstance() != null }
        looper.idleFor(Duration.ofMillis(Speaker.TIMEOUT_MS))
        assertEquals(STATE_STOPPED, state.state)
        assertFalse(service.session.isActive)
        assertTrue(shadowOf(service).isForegroundStopped)
    }

    @Test
    fun `an entry that is gone says so`() {
        service.controls.onPlayFromMediaId("bots/gone", null)
        waitFor(STATE_STOPPED)
        assertEquals("This entry is no longer available", state.errorMessage)
    }

    @Test
    fun `a refused foreground start doesn't crash`() {
        shadowOf(service).setThrowInStartForeground(IllegalStateException("refused"))
        speak()
        waitFor(STATE_STOPPED)
        assertFalse(service.session.isActive)
    }

    @Test
    fun `an app that starts the service gets it stopped again`() {
        controller.startCommand(0, 1)
        assertEquals(
            NotificationsService.NOTIFICATION_ID_AUTO_STATUS, shadowOf(service).lastForegroundNotificationId
        )
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }
    //endregion
}
