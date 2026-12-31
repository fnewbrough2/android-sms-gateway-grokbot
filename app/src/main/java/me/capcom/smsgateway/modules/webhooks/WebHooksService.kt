package me.capcom.smsgateway.modules.webhooks

import android.content.Context
import com.aventrix.jnanoid.jnanoid.NanoIdUtils
import kotlinx.coroutines.CancellationException
import me.capcom.smsgateway.R
import me.capcom.smsgateway.domain.EntitySource
import me.capcom.smsgateway.modules.filter.FilterSettings
import me.capcom.smsgateway.modules.filter.MessageFacts
import me.capcom.smsgateway.modules.filter.OutboundEchoGuard
import me.capcom.smsgateway.modules.filter.WebhookFilterRulesService
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.incoming.MessageTrace
import me.capcom.smsgateway.modules.incoming.db.MessageRoute
import me.capcom.smsgateway.modules.localserver.LocalServerSettings
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.notifications.NotificationsService
import me.capcom.smsgateway.modules.routing.RoutingRulesService
import me.capcom.smsgateway.modules.secrets.SecretStore
import me.capcom.smsgateway.modules.targets.InboundWebhookGate
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.webhooks.db.WebHook
import me.capcom.smsgateway.modules.webhooks.db.WebHooksDao
import me.capcom.smsgateway.modules.webhooks.delivery.BodyLimiter
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDeliveryService
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDestination
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookJson
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookSecret
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookUrls
import me.capcom.smsgateway.modules.webhooks.domain.WebHookDTO
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEventDTO
import me.capcom.smsgateway.modules.webhooks.payload.RecentMessage
import me.capcom.smsgateway.modules.webhooks.payload.SmsEventPayload
import me.capcom.smsgateway.modules.webhooks.workers.ReviewWebhooksWorker
import me.capcom.smsgateway.modules.webhooks.workers.WebhookQueueProcessorWorker
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

class WebHooksService(
    private val webHooksDao: WebHooksDao,
    private val localServerSettings: LocalServerSettings,
    private val gatewaySettings: GatewaySettings,
    private val webhooksSettings: WebhooksSettings,
    private val notificationsService: NotificationsService,
    private val logsService: LogsService,
    private val secrets: SecretStore,
    private val deliveries: WebhookDeliveryService,
    private val targetsService: WebhookTargetsService,
    private val routingRules: RoutingRulesService,
    private val filterSettings: FilterSettings,
    private val filterRules: WebhookFilterRulesService,
    private val echoGuard: OutboundEchoGuard,
) : KoinComponent {
    private val eventsReceiver by lazy { EventsReceiver() }

    fun start(context: Context) {
        eventsReceiver.start()
        ReviewWebhooksWorker.start(context)
        deliveries.start(context)
    }

    fun stop(context: Context) {
        WebhookQueueProcessorWorker.stop(context)
        ReviewWebhooksWorker.stop(context)
        eventsReceiver.stop()
    }

    fun select(source: EntitySource?): List<WebHookDTO> {
        return when (source) {
            null -> webHooksDao.select()
            else -> webHooksDao.selectBySource(source)
        }.map { it.toDTO() }
    }

    fun sync(source: EntitySource, webHooks: List<WebHookDTO>) {
        val existing = webHooksDao.selectBySource(source).associateBy { it.id }
        if (webHooks.any { it.id !in existing && it.event == WebHookEvent.SmsReceived }) {
            notifyUser()
        }

        val synced = webHooks.mapNotNull {
            if (it.event == WebHookEvent.AutoVoice) {
                logsService.insert(
                    LogEntry.Priority.WARN,
                    NAME,
                    "Ignoring an auto:voice webhook from the server. " +
                        "That event is sent only to the bot tapped in Android Auto",
                    mapOf("id" to it.id, "url" to WebhookUrls.redact(it.url))
                )
                return@mapNotNull null
            }
            val id = requireNotNull(it.id) { "ID is required for sync" }
            WebHook(
                id = id,
                url = validUrl(id, it.url) ?: return@mapNotNull null,
                event = it.event,
                source = source,
                // The server doesn't know the auth mode, it is set on the phone.
                authMode = it.authMode ?: existing[id]?.authMode,
            )
        }
        synced.forEach(::dropSecretUnlessSafe)
        webHooksDao.replaceAll(source, synced)

        val removed = existing.keys - synced.map { it.id }.toSet()
        removed.forEach { secrets.remove(SecretStore.webhook(it)) }
    }

    private fun validUrl(id: String, url: String): String? = try {
        WebhookUrls.requireValid(url)
    } catch (e: IllegalArgumentException) {
        logsService.insert(
            LogEntry.Priority.WARN,
            NAME,
            "A webhook from the server was ignored",
            mapOf("id" to id, "url" to WebhookUrls.redact(url), "error" to e.message)
        )
        null
    }

    /**
     * A webhook that was changed without a new secret must not take the old one to another address,
     * or send a signing secret as it is. It fails until it gets a secret of its own.
     */
    private fun dropSecretUnlessSafe(webhook: WebHook) {
        if (!secrets.has(SecretStore.webhook(webhook.id))) return
        fun isBearer(it: WebHook) =
            (it.authMode ?: webhooksSettings.authMode) == WebhookAuthMode.BEARER

        val old = webHooksDao.get(webhook.id)
        val isSafe = old != null && old.url == webhook.url && (isBearer(old) || !isBearer(webhook))
        if (isSafe) return

        secrets.remove(SecretStore.webhook(webhook.id))
        logsService.insert(
            LogEntry.Priority.WARN,
            NAME,
            "A webhook was changed without a new secret, its old one was removed",
            mapOf("id" to webhook.id, "url" to WebhookUrls.redact(webhook.url))
        )
    }

    fun replace(source: EntitySource, webHook: WebHookDTO): WebHookDTO {
        if (webHook.event !in WebHookEvent.values()) {
            throw IllegalArgumentException(
                "Unsupported event"
            )
        }
        if (webHook.event == WebHookEvent.AutoVoice) {
            throw IllegalArgumentException(
                "auto:voice is sent only to the bot that was tapped in Android Auto " +
                    "and cannot be registered with POST /webhooks"
            )
        }

        val webHookEntity = WebHook(
            id = webHook.id ?: NanoIdUtils.randomNanoId(),
            url = WebhookUrls.requireValid(webHook.url),
            event = webHook.event,
            source = source,
            authMode = webHook.authMode,
        )
        val secret = webHook.secret?.let(WebhookSecret::normalize)

        val exists = webHooksDao.exists(source, webHookEntity.id)
        if (secret == null) {
            dropSecretUnlessSafe(webHookEntity)
        } else {
            secrets.set(SecretStore.webhook(webHookEntity.id), secret)
        }
        webHooksDao.upsert(webHookEntity)

        // Show notification if this is an sms:received webhook
        if (!exists && webHook.event == WebHookEvent.SmsReceived) {
            notifyUser()
        }

        return webHookEntity.toDTO()
    }

    /**
     * @param authMode null uses the default from the settings
     * @param secret null keeps the current one, an empty string goes back to the default secret
     */
    fun setAuth(id: String, authMode: WebhookAuthMode?, secret: String?) {
        val webhook = webHooksDao.get(id) ?: return
        val newSecret = secret?.let { if (it.isBlank()) "" else WebhookSecret.normalize(it) }

        webHooksDao.upsert(webhook.copy(authMode = authMode))
        newSecret?.let { secrets.set(SecretStore.webhook(id), it) }
    }

    fun hasOwnSecret(id: String): Boolean = secrets.has(SecretStore.webhook(id))

    fun delete(source: EntitySource, id: String) {
        if (!webHooksDao.exists(source, id)) return
        webHooksDao.delete(source, id)
        secrets.remove(SecretStore.webhook(id))
    }

    /** Queues an event and starts sending it. */
    suspend fun emit(
        context: Context,
        event: WebHookEvent,
        payload: Any,
        facts: MessageFacts = MessageFacts(sender = null),
    ) {
        if (queue(context, event, payload, facts).isQueued) sendQueued(context)
    }

    /** Starts the worker. Not to be called in a transaction, which it could not see into. */
    fun sendQueued(context: Context) = deliveries.start(context)

    /**
     * Queues an event for every registered webhook and bot target that wants it.
     *
     * @param facts what bot targets route on
     * @param recent reads the earlier messages of the conversation, if a bot wants them
     * @return who gets it. If anybody does, there is something for [sendQueued] to send.
     */
    suspend fun queue(
        context: Context,
        event: WebHookEvent,
        payload: Any,
        facts: MessageFacts = MessageFacts(sender = null),
        recent: () -> List<RecentMessage> = { emptyList() },
    ): MessageTrace {
        val routes = mutableListOf<MessageRoute>()
        val filters = filterRules.getAll()
        val dispatch = InboundWebhookGate.evaluate(
            event = event,
            facts = facts,
            targets = targetsService.getAll(),
            routing = routingRules.getAll(),
            filters = filters,
            policy = filterSettings.unmatchedPolicy,
            echo = filterSettings.ignoreSelfEcho && echoGuard.isEcho(facts),
        )
        if (dispatch.skip) {
            logsService.insert(
                LogEntry.Priority.INFO,
                NAME,
                "Inbound message not sent to webhooks",
                mapOf("reason" to dispatch.reason?.description),
            )
            return MessageTrace.dropped(dispatch.reason)
        }

        webHooksDao.selectByEvent(event).forEach { webhook ->
            // A source that is turned off, or has never been set up, has no device id to report.
            val deviceId = when (webhook.source) {
                EntitySource.Local ->
                    localServerSettings.deviceId.takeIf { localServerSettings.enabled }

                EntitySource.Cloud, EntitySource.Gateway ->
                    gatewaySettings.deviceId.takeIf { gatewaySettings.enabled }
            } ?: return@forEach

            routes += MessageRoute(bot = null, by = null)
            enqueue(
                context,
                WebhookDestination(
                    targetId = null,
                    webhookId = webhook.id,
                    name = null,
                    url = webhook.url
                ),
                event
            ) {
                toJson(webhook.id, deviceId, event, payload)
            }
        }

        val recentMessages by lazy(LazyThreadSafetyMode.NONE, recent)
        dispatch.routes.forEach { (target, routedBy) ->
            routes += MessageRoute(target.name, routedBy)
            val forBot = if (payload is SmsEventPayload.SmsReceived) {
                payload.forBot(routedBy, if (target.includeRecent) recentMessages else emptyList())
            } else payload
            val holdsBack = event == WebHookEvent.SmsReceived && target.coalesceWindowSeconds > 0
            val delayMs = if (holdsBack) target.coalesceWindowSeconds * 1000L else 0
            enqueue(context, target.destination, event, delayMs) {
                BodyLimiter.fit(forBot, target.maxBodyBytes) {
                    toJson(target.id, targetsService.deviceId, event, it)
                }
            }
        }
        return MessageTrace.forwarded(routes.distinct())
    }

    /** One destination that can't be queued must not cost the others the event. */
    private suspend fun enqueue(
        context: Context,
        destination: WebhookDestination,
        event: WebHookEvent,
        delayMs: Long = 0,
        buildJson: () -> String,
    ) {
        try {
            deliveries.queue(context, destination, event.value, buildJson(), delayMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logsService.insert(
                LogEntry.Priority.ERROR,
                NAME,
                "Failed to queue webhook event",
                mapOf(
                    "target" to (destination.name ?: destination.webhookId),
                    "event" to event.value,
                    "error" to e.toString()
                )
            )
        }
    }

    private fun toJson(webhookId: String, deviceId: String, event: WebHookEvent, payload: Any) =
        WebhookJson.gson.toJson(
            WebHookEventDTO(
                id = NanoIdUtils.randomNanoId(),
                webhookId = webhookId,
                event = event,
                deviceId = deviceId,
                payload = payload,
            )
        )

    private fun WebHook.toDTO() = WebHookDTO(
        id = id,
        deviceId = null,
        url = url,
        event = event,
        source = source,
        authMode = authMode,
    )

    private fun notifyUser() {
        val context = get<Context>()
        notificationsService.notify(
            context,
            NotificationsService.NOTIFICATION_ID_SMS_RECEIVED_WEBHOOK,
            context.getString(R.string.new_sms_received_webhooks_registered)
        )
    }
}
