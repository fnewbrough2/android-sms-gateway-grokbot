// androidx.media is deprecated in favor of Media3, which brings a whole player for one sentence.
@file:Suppress("DEPRECATION")

package me.capcom.smsgateway.modules.auto

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.support.v4.media.MediaBrowserCompat.MediaItem
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.media.MediaBrowserServiceCompat
import androidx.media.utils.MediaConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.notifications.NotificationsService
import me.capcom.smsgateway.modules.voice.BotVoiceIntros
import me.capcom.smsgateway.modules.voice.db.BotVoiceIntro
import me.capcom.smsgateway.modules.services.ForegroundServices
import org.koin.android.ext.android.inject

/**
 * Shows the status of the gateway in Android Auto, as a media app whose "tracks" are read aloud.
 *
 * It only exists while a car is connected, because nothing else binds it. While it speaks it is also
 * a foreground service: Android 15 and newer refuse the audio focus to an app in the background.
 */
class GrokBotAutoStatusService : MediaBrowserServiceCompat() {
    private val settings: AutoStatusSettings by inject()
    private val library: AutoStatusLibrary by inject()
    private val notifications: NotificationsService by inject()
    private val voiceIntros: BotVoiceIntros by inject()
    private val voiceChat: AutoVoiceChat by inject()

    private val scope = MainScope()
    private val callers by lazy { CallerValidator(this) }
    private val speaker by lazy { Speaker(this, speech) }
    @VisibleForTesting
    internal lateinit var session: MediaSessionCompat
        private set

    private var loading: Job? = null

    /** Media id of the item on the Now Playing card, including after it has stopped. */
    private var activeMediaId: String? = null

    /** From the tap to the end of the sentence. */
    private var isBusy = false

    override fun onCreate() {
        super.onCreate()
        voiceChat.onMediaServiceStarted()
        session = MediaSessionCompat(this, TAG).apply { setCallback(controls) }
        publish(PlaybackStateCompat.STATE_STOPPED)
        sessionToken = session.sessionToken

        scope.launch {
            library.changes.conflate().collect {
                AutoTab.entries.forEach { notifyChildrenChanged(it.id) }
                delay(REFRESH_PAUSE_MS)
            }
        }
    }

    override fun onDestroy() {
        voiceChat.onMediaServiceStopped()
        scope.cancel()
        speaker.close()
        session.release()
        super.onDestroy()
    }

    /** Any app can start an exported service, and Android expects each start to be answered. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isBusy) {
            showNotification()
            leaveForeground()
        }
        return START_NOT_STICKY
    }

    //region Browsing
    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot? {
        if (!callers.isAllowed(clientPackageName, clientUid)) {
            Log.w(TAG, "$clientPackageName is not allowed to browse")
            return null
        }
        // The System UI asks for something to resume after a restart. A status is no such thing.
        if (rootHints?.getBoolean(BrowserRoot.EXTRA_RECENT) == true) return null

        return BrowserRoot(if (settings.enabled) ROOT_ID else EMPTY_ROOT_ID, STYLE)
    }

    override fun onLoadChildren(parentId: String, result: Result<List<MediaItem>>) {
        if (!settings.enabled) return result.sendResult(emptyList())
        if (parentId == ROOT_ID) return result.sendResult(tabs())
        val tab = AutoTab.entries.find { it.id == parentId } ?: return result.sendResult(emptyList())

        result.detach()
        scope.launch {
            result.sendResult(load { library.entries(tab) }.orEmpty().map { it.toMediaItem() })
        }
    }

    private fun tabs() = listOf(
        tab(AutoTab.Status, R.string.auto_tab_status, R.drawable.ic_auto_status),
        tab(AutoTab.Bots, R.string.auto_tab_bots, R.drawable.ic_auto_bots),
        tab(AutoTab.Recent, R.string.auto_tab_recent, R.drawable.ic_auto_recent),
    )

    private fun tab(tab: AutoTab, @StringRes title: Int, @DrawableRes icon: Int) = MediaItem(
        MediaDescriptionCompat.Builder()
            .setMediaId(tab.id)
            .setTitle(getString(title))
            .setIconUri(
                Uri.Builder().scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
                    .authority(resources.getResourcePackageName(icon))
                    .appendPath(resources.getResourceTypeName(icon))
                    .appendPath(resources.getResourceEntryName(icon))
                    .build()
            )
            .setExtras(STYLE)
            .build(),
        MediaItem.FLAG_BROWSABLE
    )

    private fun AutoEntry.toMediaItem() = MediaItem(
        MediaDescriptionCompat.Builder()
            .setMediaId(id)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setIconBitmap(portrait)
            .build(),
        MediaItem.FLAG_PLAYABLE
    )

    private suspend fun <T> load(block: suspend () -> T): T? = try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Can't read the status", e)
        null
    }
    //endregion

    //region Speaking
    /** There is nothing to search for, and "play some music" should not end up here. */
    @SuppressLint("MissingOnPlayFromSearch")
    @VisibleForTesting
    internal val controls: MediaSessionCompat.Callback = object : MediaSessionCompat.Callback() {
        override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) = play(mediaId)

        /** Android Auto also sends this by itself when it connects. Only a tap makes it speak. */
        override fun onPlay() = play(activeMediaId)
        override fun onPause() = halt()
        override fun onStop() = halt()

        override fun onCustomAction(action: String?, extras: Bundle?) {
            if (action != ACTION_TALK) return
            val currentBotId = activeMediaId ?: return
            if (!isBotMedia(currentBotId) || !voiceChat.isReady()) return
            if (isBusy) {
                loading?.cancel()
                speaker.stop()
                if (isBusy) finish(null)
            }
            voiceChat.open(currentBotId)
        }
    }

    private val speech = object : Speaker.Listener {
        override fun onSpeaking() = publish(PlaybackStateCompat.STATE_PLAYING)
        override fun onFinished(problem: Speaker.Problem?) = finish(
            when (problem) {
                Speaker.Problem.NoVoice -> R.string.auto_no_voice
                Speaker.Problem.NoFocus -> R.string.auto_no_focus
                null -> null
            }
        )
    }

    private fun play(id: String?) {
        if (id == null || !settings.enabled) return halt()

        loading?.cancel()
        // Otherwise the end of the old sentence would also end the new one.
        speaker.stop()
        activeMediaId = id
        isBusy = true
        // Android allows this only for a moment after the tap.
        enterForeground()
        session.isActive = true
        publish(PlaybackStateCompat.STATE_BUFFERING)
        loading = scope.launch {
            val entry = load { library.entry(id) } ?: return@launch halt(R.string.auto_gone)
            voiceChat.open(id)
            val clip = load { voiceOf(id) }
            session.setMetadata(entry.toMetadata())
            if (clip != null) speaker.play(clip.audio, clip.mimeType, entry.speech)
            else speaker.speak(entry.speech)
        }
    }

    /** Only a bot row has an introduction. Status and recent rows are always read aloud. */
    private fun voiceOf(id: String): BotVoiceIntro? {
        val botId = id.removePrefix("${AutoTab.Bots.id}/")
        if (botId == id || botId == "none") return null
        return voiceIntros.get(botId)
    }

    private fun halt(@StringRes message: Int? = null) {
        loading?.cancel()
        speaker.stop()
        finish(message)
    }

    private fun finish(@StringRes message: Int?) {
        isBusy = false
        publish(PlaybackStateCompat.STATE_STOPPED, message)
        session.isActive = false
        leaveForeground()
    }

    private fun AutoEntry.toMetadata() = MediaMetadataCompat.Builder()
        .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, id)
        .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
        .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, subtitle)
        .apply {
            if (portrait != null) {
                putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, portrait)
                putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, portrait)
            }
        }
        .build()

    private fun publish(state: Int, @StringRes message: Int? = null) {
        val isStopped = state == PlaybackStateCompat.STATE_STOPPED
        val actions = if (isStopped) PlaybackStateCompat.ACTION_PLAY
        else PlaybackStateCompat.ACTION_STOP or PlaybackStateCompat.ACTION_PAUSE
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(actions or PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID)
                .setState(state, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, if (isStopped) 0f else 1f)
                .apply {
                    if (message != null) {
                        setErrorMessage(PlaybackStateCompat.ERROR_CODE_APP_ERROR, getString(message))
                    }
                    talkAction()?.let { addCustomAction(it) }
                }
                .build()
        )
    }

    /** Talk sits with Play and Pause only for a bot, and only while voice chat can post a card. */
    private fun talkAction(): PlaybackStateCompat.CustomAction? {
        val mediaId = activeMediaId ?: return null
        if (!isBotMedia(mediaId) || !voiceChat.isReady()) return null
        return PlaybackStateCompat.CustomAction.Builder(
            ACTION_TALK,
            getString(R.string.auto_voice_talk),
            R.drawable.ic_mic,
        ).build()
    }

    private fun isBotMedia(mediaId: String): Boolean {
        val botId = mediaId.removePrefix("${AutoTab.Bots.id}/")
        return botId != mediaId && botId.isNotEmpty() && botId != "none"
    }

    private fun enterForeground() {
        try {
            ContextCompat.startForegroundService(this, Intent(this, javaClass))
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Android refused the start in the foreground", e)
            return
        }
        showNotification()
    }

    /** Without it there may be no audio focus, which the user then sees as "Can't speak right now". */
    private fun showNotification() {
        val id = NotificationsService.NOTIFICATION_ID_AUTO_STATUS
        val notification = notifications.makeNotification(this, id, getString(R.string.auto_notification))
        try {
            ServiceCompat.startForeground(this, id, notification, ForegroundServices.TYPE_MEDIA_PLAYBACK)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Android refused to run in the foreground", e)
        } catch (e: SecurityException) {
            Log.w(TAG, "Android refused to run in the foreground", e)
        }
    }

    private fun leaveForeground() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    //endregion

    companion object {
        private const val TAG = "AutoStatus"
        private const val REFRESH_PAUSE_MS = 2_000L

        const val ROOT_ID = "root"
        const val EMPTY_ROOT_ID = "empty"
        const val ACTION_TALK = "me.capcom.smsgateway.auto.ACTION_TALK"

        private val STYLE: Bundle
            get() = bundleOf(
                MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_BROWSABLE to
                        MediaConstants.DESCRIPTION_EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
                MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_PLAYABLE to
                        MediaConstants.DESCRIPTION_EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            )

        /** Android Auto doesn't list the app while its service is disabled. */
        fun setAvailable(context: Context, available: Boolean) =
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, GrokBotAutoStatusService::class.java),
                if (available) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
    }
}
