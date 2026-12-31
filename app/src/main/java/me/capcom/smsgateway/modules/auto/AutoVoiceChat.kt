package me.capcom.smsgateway.modules.auto

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.capcom.smsgateway.R
import kotlin.coroutines.coroutineContext
import me.capcom.smsgateway.modules.avatars.BotAvatars
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * One voice card per bot. A newer reply cancels the poll that is still waiting,
 * and a car disconnect removes every card.
 */
class AutoVoiceChat(
    private val context: Context,
    private val settings: AutoVoiceSettings,
    private val targets: WebhookTargetsService,
    private val avatars: BotAvatars,
    private val notifications: AutoVoiceNotifications,
    private val webhook: AutoVoiceWebhook,
    private val relay: AutoReplyRelayClient,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessions = ConcurrentHashMap<String, Session>()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val watcher = CarConnectionWatcher(context.applicationContext, ::onCarDisconnected)

    @Volatile
    private var accepting = true

    /** Called when Android Auto binds. A disconnect that was only suspected is dropped. */
    fun onMediaServiceStarted() = Unit

    /**
     * Called when Android Auto unbinds. If the host still says the car is connected, the card
     * stays so the driver can reply. Otherwise it is removed.
     */
    fun onMediaServiceStopped() {
        if (sessions.isEmpty()) return
        if (CarConnectionProbe.isConnected(context) == true) return
        onCarDisconnected()
    }

    /** Drops cards left on the phone after the car is gone. */
    fun dismissIfCarGone() {
        if (CarConnectionProbe.isConnected(context) == false) onCarDisconnected()
    }

    /** Voice chat can post a card. The relay key can still be missing. */
    fun isReady(): Boolean = settings.enabled && !settings.replyRelayUrl.isNullOrBlank()

    /** Overridden in tests so a second open has a different prompt time. */
    internal var clock: () -> Long = System::currentTimeMillis

    fun open(mediaOrBotId: String) {
        val botId = mediaOrBotId.removePrefix("${AutoTab.Bots.id}/")
        if (botId == mediaOrBotId || botId == "none") return
        if (!isReady()) return
        accepting = true
        scope.launch {
            val bot = targets.get(botId) ?: return@launch
            val display = SafeName.of(bot.name) ?: context.getString(R.string.auto_voice_bot_fallback)
            val portrait = runCatching {
                avatars.getAll()[bot.id] ?: avatars.initials(display, bot.id)
            }.getOrNull()
            val prompt = context.getString(R.string.auto_voice_prompt, display)
            val now = clock()
            val session = synchronized(sessions) {
                val existing = sessions[bot.id]
                if (existing == null) {
                    Session(
                        conversationId = UUID.randomUUID().toString(),
                        botId = bot.id,
                        displayName = display,
                        portrait = portrait,
                        lines = mutableListOf(AutoVoiceLine(fromBot = true, text = prompt, at = now)),
                    ).also { sessions[bot.id] = it }
                } else {
                    synchronized(existing) {
                        val first = existing.lines.firstOrNull()
                        if (first != null && first.fromBot && first.text == prompt) {
                            existing.lines[0] = first.copy(at = now)
                        } else {
                            existing.lines.add(0, AutoVoiceLine(fromBot = true, text = prompt, at = now))
                        }
                    }
                    existing
                }
            }
            // A silent update never pops again. Cancel, then post a card that alerts.
            notifications.cancel(bot.id)
            post(session, announce = true)
            settings.rememberBot(bot.id)
            watcher.start()
        }
    }

    /**
     * Shows the driver's words on the card at once, then sends the webhook and polls the relay
     * on this chat's own scope. Each spoken turn gets a new conversation id. The card keeps the
     * earlier lines. Returns before that work finishes, so a broadcast receiver must not wait for it.
     */
    fun submitReply(botId: String, transcript: String) {
        val text = transcript.trim()
        if (text.isEmpty() || !accepting) return
        val session = sessions[botId] ?: return
        val conversationId = newConversationId()
        val generation = synchronized(session) {
            session.conversationId = conversationId
            session.lines += AutoVoiceLine(false, text, clock())
            session.generation += 1
            session.generation
        }
        jobs.remove(botId)?.cancel()
        post(session, announce = false)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val mine = coroutineContext[Job] ?: return@launch
            try {
                deliver(botId, conversationId, text, generation)
            } finally {
                jobs.remove(botId, mine)
            }
        }
        jobs[botId] = job
        job.start()
    }

    private suspend fun deliver(botId: String, conversationId: String, transcript: String, generation: Long) {
        if (!current(botId, conversationId, generation)) return
        try {
            val bot = targets.get(botId) ?: return status(botId, conversationId, generation, RelayFailure.Failed)
            val sent = withContext(Dispatchers.IO) { webhook.send(bot, conversationId, transcript) }
            if (!current(botId, conversationId, generation)) return
            if (!sent.isSuccess) return status(botId, conversationId, generation, RelayFailure.Failed)
            val url = settings.replyRelayUrl
            val secret = settings.replyRelaySecret()
            if (url.isNullOrBlank() || secret.isNullOrBlank()) {
                return status(botId, conversationId, generation, RelayFailure.Failed)
            }
            when (val result = relay.poll(url, conversationId, secret) { current(botId, conversationId, generation) }) {
                is RelayPollResult.Ready -> showReply(botId, conversationId, generation, result.reply)
                is RelayPollResult.Failed -> status(botId, conversationId, generation, result.failure)
                RelayPollResult.Cancelled -> Unit
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            status(botId, conversationId, generation, RelayFailure.Failed)
        }
    }

    fun markRead(botId: String) {
        jobs.remove(botId)?.cancel()
        sessions.remove(botId)
        notifications.cancel(botId)
        settings.forgetBot(botId)
        if (sessions.isEmpty()) watcher.stop()
    }

    fun onCarDisconnected() {
        accepting = false
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        scope.coroutineContext.cancelChildren()
        val ids = synchronized(sessions) { sessions.keys.toList().also { sessions.clear() } }
        val stored = settings.activeBotIds()
        settings.clearBots()
        (ids + stored).forEach(notifications::cancel)
        watcher.stop()
    }

    private suspend fun showReply(botId: String, conversationId: String, generation: Long, reply: RelayReply) {
        if (!current(botId, conversationId, generation)) return
        val clip = AutoVoiceClip.decode(reply.audioBase64, reply.audioMime)
        if (reply.text.isNotBlank()) {
            appendBot(botId, reply.text, announce = true)
            return
        }
        // A clip is played only when there is no sentence for Android Auto to read.
        if (clip != null) {
            AutoVoiceClipPlayer.play(context, clip)
            return
        }
        status(botId, conversationId, generation, RelayFailure.Unreadable)
    }

    private fun appendBot(botId: String, text: String, announce: Boolean) {
        val session = sessions[botId] ?: return
        synchronized(session) {
            session.lines += AutoVoiceLine(true, text, clock())
        }
        post(session, announce)
    }

    private fun status(botId: String, conversationId: String, generation: Long, failure: RelayFailure) {
        if (!current(botId, conversationId, generation)) return
        val message = when (failure) {
            RelayFailure.TimedOut -> context.getString(R.string.auto_voice_timeout)
            RelayFailure.Refused -> context.getString(R.string.auto_voice_refused)
            RelayFailure.Failed -> context.getString(R.string.auto_voice_failed)
            RelayFailure.Unreadable -> context.getString(R.string.auto_voice_unreadable)
        }
        appendBot(botId, message, announce = true)
    }

    private fun current(botId: String, conversationId: String, generation: Long): Boolean {
        if (!accepting) return false
        val session = sessions[botId] ?: return false
        return session.conversationId == conversationId && session.generation == generation
    }

    private fun post(session: Session, announce: Boolean) {
        // Copy and publish together. A slower reply must not post an older copy of the
        // lines after a newer turn has already updated the card.
        synchronized(session) {
            notifications.post(
                AutoVoiceCard(
                    botId = session.botId,
                    botName = session.displayName,
                    conversationId = session.conversationId,
                    portrait = session.portrait,
                    lines = session.lines.toList(),
                    announce = announce,
                )
            )
        }
    }

    private fun newConversationId(): String {
        repeat(4) {
            val id = UUID.randomUUID().toString()
            if (AutoReplyRelayClient.isConversationId(id)) return id
        }
        return UUID.randomUUID().toString().replace("-", "").take(32)
    }

    private class Session(
        var conversationId: String,
        val botId: String,
        val displayName: String,
        val portrait: Bitmap?,
        val lines: MutableList<AutoVoiceLine>,
        var generation: Long = 0,
    )
}
