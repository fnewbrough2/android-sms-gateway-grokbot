package me.capcom.smsgateway.modules.auto

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.text.format.DateUtils
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import me.capcom.smsgateway.R
import me.capcom.smsgateway.data.AppDatabase
import me.capcom.smsgateway.modules.avatars.BotAvatars
import me.capcom.smsgateway.modules.gateway.CloudMonitor
import me.capcom.smsgateway.modules.gateway.CloudMonitor.Connection
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.incoming.db.IncomingTrace
import me.capcom.smsgateway.modules.incoming.repositories.IncomingMessagesRepository
import me.capcom.smsgateway.modules.orchestrator.OrchestratorService
import me.capcom.smsgateway.modules.rcs.MessagesNotificationListener
import me.capcom.smsgateway.modules.rcs.RcsMonitor
import me.capcom.smsgateway.modules.rcs.RcsSettings
import me.capcom.smsgateway.modules.rcs.SenderResolver
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.db.WebhookQueueRepository
import me.capcom.smsgateway.modules.webhooks.delivery.DeliveryBudget
import me.capcom.smsgateway.ui.adapters.MessageTraceText

/**
 * One line in the car.
 *
 * @property speech one sentence that is read aloud when the line is tapped
 * @property portrait of the bot that the line is about, or its initials
 */
data class AutoEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    val speech: String,
    val portrait: Bitmap? = null,
)

enum class AutoTab(val id: String) {
    Status("status"),
    Bots("bots"),
    Recent("recent"),
}

/**
 * What the car shows and says. Everybody in the car can see and hear it, so it has no message
 * texts, numbers, addresses, logins or keys, and every name goes through [SafeName].
 */
class AutoStatusLibrary(
    private val context: Context,
    private val database: AppDatabase,
    private val orchestrator: OrchestratorService,
    private val gateway: GatewaySettings,
    private val cloud: CloudMonitor,
    private val rcs: RcsSettings,
    private val rcsMonitor: RcsMonitor,
    private val targets: WebhookTargetsService,
    private val queue: WebhookQueueRepository,
    private val incoming: IncomingMessagesRepository,
    private val contacts: SenderResolver,
    private val avatars: BotAvatars,
) {
    /** Emits when an entry may look different. */
    val changes: Flow<Unit>
        get() = merge(
            database.invalidationTracker
                .createFlow("webhook_target", "bot_avatar", "webhook_queue", "incoming_messages", emitInitialState = false)
                .map { },
            cloud.connection.drop(1).map { },
        )

    suspend fun entries(tab: AutoTab, now: Long = System.currentTimeMillis()): List<AutoEntry> = when (tab) {
        AutoTab.Status -> listOf(cloudServer(), rcsListener(), deliveryQueue(), lastForwarded(now))
        AutoTab.Bots -> bots(now)
        AutoTab.Recent -> recent(now)
    }

    /** Null when it is gone, for example a bot that was deleted. */
    suspend fun entry(id: String): AutoEntry? {
        val tab = AutoTab.entries.find { it.id == id.substringBefore('/') } ?: return null
        return entries(tab).find { it.id == id }
    }

    private fun cloudServer(): AutoEntry {
        val (text, speech) = when {
            !gateway.enabled -> R.string.auto_cloud_off to R.string.auto_say_cloud_off
            !orchestrator.isRunning -> R.string.auto_cloud_stopped to R.string.auto_say_cloud_stopped
            gateway.registrationInfo == null -> R.string.auto_cloud_signed_out to R.string.auto_say_cloud_signed_out
            !gateway.usesSse -> R.string.auto_cloud_push to R.string.auto_say_cloud_push
            else -> when (cloud.connection.value) {
                Connection.None -> R.string.auto_cloud_connecting to R.string.auto_say_cloud_connecting
                Connection.Connected -> R.string.auto_cloud_connected to R.string.auto_say_cloud_connected
                Connection.Lost -> R.string.auto_cloud_disconnected to R.string.auto_say_cloud_disconnected
                Connection.LoginRefused -> R.string.auto_cloud_refused to R.string.auto_say_cloud_refused
            }
        }
        return status("cloud", R.string.auto_cloud, string(text), string(speech))
    }

    private fun rcsListener(): AutoEntry {
        val (text, speech) = when {
            !rcs.enabled -> R.string.auto_rcs_off to R.string.auto_say_rcs_off
            !MessagesNotificationListener.hasAccess(context) ->
                // Since Android 13 the access is blocked for apps from outside a store.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    R.string.auto_rcs_no_access_restricted to R.string.auto_say_rcs_no_access_restricted
                } else {
                    R.string.auto_rcs_no_access to R.string.auto_say_rcs_no_access
                }

            !orchestrator.isRunning -> R.string.auto_rcs_stopped to R.string.auto_say_rcs_stopped
            !rcsMonitor.isBound -> R.string.auto_rcs_unbound to R.string.auto_say_rcs_unbound
            else -> R.string.auto_rcs_active to R.string.auto_say_rcs_active
        }
        return status("rcs", R.string.auto_rcs, string(text), string(speech))
    }

    private suspend fun deliveryQueue(): AutoEntry {
        val depth = queue.getDepth(since = queue.now() - DeliveryBudget.WINDOW_MS)
        val failed = depth.retrying + depth.givenUp
        return status(
            "queue",
            R.string.auto_queue,
            string(R.string.auto_queue_depth, depth.waiting, failed),
            if (depth.waiting + failed == 0) string(R.string.auto_say_queue_empty)
            else string(R.string.auto_say_queue_depth, depth.waiting, failed),
        )
    }

    private suspend fun lastForwarded(now: Long): AutoEntry {
        val time = incoming.getLastForwardedAt()?.let { ago(it, now) }
        return status(
            "last",
            R.string.auto_last,
            time ?: string(R.string.auto_last_none),
            if (time == null) string(R.string.auto_say_last_none) else string(R.string.auto_say_last, time),
        )
    }

    private fun status(id: String, @StringRes title: Int, text: String, speech: String) =
        AutoEntry("${AutoTab.Status.id}/$id", string(title), text, speech)

    private suspend fun bots(now: Long): List<AutoEntry> {
        val activity = queue.getBotActivity(since = now - DateUtils.DAY_IN_MILLIS).associateBy { it.targetId }
        val pictures = avatars.getAll()
        return targets.getAll().mapIndexed { index, bot ->
            val name = shownName(bot, index)
            val portrait = pictures[bot.id] ?: avatars.initials(name, bot.id)
            val state = string(if (bot.enabled) R.string.auto_bot_on else R.string.auto_bot_off)
            val last = activity[bot.id]
            val id = "${AutoTab.Bots.id}/${bot.id}"
            if (last == null) return@mapIndexed AutoEntry(
                id,
                name,
                join(state, string(R.string.auto_bot_idle)),
                string(if (bot.enabled) R.string.auto_say_bot_on_idle else R.string.auto_say_bot_off_idle, name),
                portrait,
            )

            val deliveries = plural(R.plurals.auto_bot_deliveries, last.delivered)
            val time = ago(last.lastActiveAt, now)
            AutoEntry(
                id,
                name,
                join(state, deliveries, string(R.string.auto_bot_active, time)),
                string(
                    if (bot.enabled) R.string.auto_say_bot_on else R.string.auto_say_bot_off,
                    name, deliveries, time
                ),
                portrait,
            )
        }.ifEmpty { listOf(empty(AutoTab.Bots, R.string.auto_bots_none, R.string.auto_say_bots_none)) }
    }

    private fun shownName(bot: WebhookTarget, index: Int) =
        SafeName.of(bot.name) ?: string(R.string.auto_bot_unnamed, index + 1)

    private suspend fun recent(now: Long): List<AutoEntry> {
        val portraits = portraitsByName()
        val sameTime = mutableMapOf<Long, Int>()
        return incoming.selectTraces(RECENT_LIMIT).map { trace ->
            // The id in the database is derived from the text of the message.
            val index = sameTime.merge(trace.createdAt, 1, Int::plus)
            recent("${AutoTab.Recent.id}/${trace.createdAt}/$index", trace, now, portraits)
        }.ifEmpty { listOf(empty(AutoTab.Recent, R.string.auto_recent_none, R.string.auto_say_recent_none)) }
    }

    /** A message only remembers what its bots were called. Names that two bots share are left out. */
    private fun portraitsByName(): Map<String, Bitmap> {
        val pictures = avatars.getAll()
        return targets.getAll().withIndex().groupBy { it.value.name }.values.mapNotNull { it.singleOrNull() }
            .associate { (index, bot) ->
                bot.name to (pictures[bot.id] ?: avatars.initials(shownName(bot, index), bot.id))
            }
    }

    private fun recent(id: String, trace: IncomingTrace, now: Long, portraits: Map<String, Bitmap>): AutoEntry {
        val sender = SafeName.of(contacts.nameOf(trace.sender) ?: trace.sender)
            ?: string(R.string.auto_unknown_sender)
        val time = ago(trace.createdAt, now)
        trace.dropReason?.let {
            val reason = string(MessageTraceText.text(it))
            return AutoEntry(
                id,
                sender,
                join(string(R.string.trace_dropped, reason), time),
                string(R.string.auto_say_dropped, sender, time, reason),
            )
        }
        val bots = trace.routes.map { route ->
            if (route.bot == null) string(R.string.trace_webhook)
            else SafeName.of(route.bot) ?: string(R.string.auto_a_bot)
        }.distinct().joinToString()
        return AutoEntry(
            id,
            sender,
            join(string(R.string.auto_forwarded, bots), time),
            string(R.string.auto_say_forwarded, sender, bots, time),
            trace.routes.firstNotNullOfOrNull { it.bot }?.let { bot ->
                portraits[bot] ?: SafeName.of(bot)?.let { avatars.initials(it, seed = bot) }
            },
        )
    }

    private fun empty(tab: AutoTab, @StringRes title: Int, @StringRes speech: Int) =
        AutoEntry("${tab.id}/none", string(title), "", string(speech))

    /** In the language of the other texts, which DateUtils would not be. */
    private fun ago(time: Long, now: Long): String {
        val age = now - time
        return when {
            age < DateUtils.MINUTE_IN_MILLIS -> string(R.string.auto_now)
            age < DateUtils.HOUR_IN_MILLIS -> plural(R.plurals.auto_minutes_ago, age / DateUtils.MINUTE_IN_MILLIS)
            age < DateUtils.DAY_IN_MILLIS -> plural(R.plurals.auto_hours_ago, age / DateUtils.HOUR_IN_MILLIS)
            else -> plural(R.plurals.auto_days_ago, age / DateUtils.DAY_IN_MILLIS)
        }
    }

    private fun join(vararg parts: String) = parts.joinToString(" · ")

    private fun string(@StringRes id: Int, vararg values: Any) = context.getString(id, *values)

    private fun plural(@PluralsRes id: Int, count: Number) =
        context.resources.getQuantityString(id, count.toInt(), count.toInt())

    companion object {
        const val RECENT_LIMIT = 10
    }
}
