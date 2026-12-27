package me.capcom.smsgateway.modules.webhooks.delivery

import android.content.Context
import com.aventrix.jnanoid.jnanoid.NanoIdUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.webhooks.NAME
import me.capcom.smsgateway.modules.webhooks.WebhookPayloadStorage
import me.capcom.smsgateway.modules.webhooks.WebhooksSettings
import me.capcom.smsgateway.modules.webhooks.db.WebhookQueueEntity
import me.capcom.smsgateway.modules.webhooks.db.WebhookQueueRepository
import me.capcom.smsgateway.modules.webhooks.workers.SendWebhookWorker
import me.capcom.smsgateway.modules.webhooks.workers.WebhookQueueProcessorWorker
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/** Queues webhook deliveries, sends the due ones and keeps the delivery log. */
class WebhookDeliveryService(
    private val repository: WebhookQueueRepository,
    private val payloads: WebhookPayloadStorage,
    private val credentials: WebhookCredentials,
    private val sender: WebhookSender,
    private val settings: WebhooksSettings,
    private val logs: LogsService,
    private val autoReplies: AutoReplyService,
) {
    private val processing = Mutex()

    private val runLock = Any()
    private var activeRuns = 0
    private var isNewWorkQueued = false

    /** By [WebhookQueueEntity.destinationKey]. Lost with the process, which only costs a request. */
    private val failuresInARow = ConcurrentHashMap<String, Int>()
    private val pausedByServer = ConcurrentHashMap<String, Long>()

    /** Stores a delivery. [start] sends it. */
    suspend fun queue(
        context: Context,
        destination: WebhookDestination,
        event: String,
        json: String,
    ) {
        try {
            repository.enqueueWebhook(destination, event, json)
        } catch (e: Exception) {
            log(
                LogEntry.Priority.WARN,
                "The delivery queue is unavailable, sending directly",
                destination,
                "error" to e.toString()
            )
            SendWebhookWorker.start(context, destination, json, settings.internetRequired)
        }
    }

    fun start(context: Context) = synchronized(runLock) {
        isNewWorkQueued = true
        WebhookQueueProcessorWorker.start(
            context,
            settings.internetRequired,
            // A run that is still going looks again before it ends. Without one, the work may be
            // about to finish, and keeping it would leave the new event behind.
            isRunning = activeRuns > 0,
        )
    }

    /**
     * Sends everything that is due and returns when the next retry is due, or null.
     *
     * Only one call runs at a time in the only process of the app. A row that is still marked as
     * processing at the start therefore belongs to a run that was killed.
     */
    suspend fun processDue(): Long? {
        synchronized(runLock) { activeRuns++ }
        var isFinished = false
        try {
            while (true) {
                synchronized(runLock) { isNewWorkQueued = false }
                val nextAttempt = processing.withLock { drain() }
                synchronized(runLock) {
                    if (!isNewWorkQueued) {
                        activeRuns--
                        isFinished = true
                    }
                }
                if (isFinished) return nextAttempt
            }
        } finally {
            if (!isFinished) synchronized(runLock) { activeRuns-- }
        }
    }

    private suspend fun drain(): Long? {
        repository.recoverInterrupted()

        // Every destination has its own queue, so a dead or slow one can't hold up the others.
        coroutineScope {
            val queues = mutableMapOf<String, Job>()
            while (true) {
                queues.values.removeAll { !it.isActive }
                val due = repository.getDueDestinations()
                due.filter { it !in queues }.forEach { destination ->
                    queues[destination] = launch(Dispatchers.IO) { drain(destination) }
                }
                if (queues.isEmpty()) break

                // Something may arrive for another destination while these wait for an answer.
                withTimeoutOrNull(NEW_DESTINATION_CHECK_MS) { queues.values.joinAll() }
            }
        }

        repository.cleanupOldEntries()
        return repository.getNextAttemptTime()
    }

    private suspend fun drain(destination: String) {
        // New events must respect a pause that the server asked for as well.
        pausedByServer[destination]?.let {
            if (repository.keepPaused(destination, it)) return
            pausedByServer.remove(destination)
        }

        while (true) {
            coroutineContext.ensureActive()
            val item = repository.getNextDue(destination) ?: return

            // Once a request may have left the phone its outcome has to be recorded.
            val isPaused = withContext(NonCancellable) {
                if (!repository.startProcessing(item.id)) return@withContext false

                val (json, result) = deliver(item)
                val nextAttempt = repository.recordResult(item.id, result, settings.retryCount)
                logResult(item, result, nextAttempt)
                if (json != null) autoReplies.onDelivered(json, item.id, result)
                pauseIfDown(destination, result)
            }
            if (isPaused) return
        }
    }

    private suspend fun pauseIfDown(destination: String, result: DeliveryResult): Boolean {
        if (!result.isDestinationDown) {
            failuresInARow.remove(destination)
            return false
        }

        val failures = (failuresInARow[destination] ?: 0) + 1
        failuresInARow[destination] = failures
        val until = repository.pause(destination, failures, result.retryAfterMs)
        if (result.retryAfterMs != null) pausedByServer[destination] = until
        return true
    }

    /** @return the body, or null when it could not be read, and the outcome */
    private fun deliver(item: WebhookQueueEntity): Pair<String?, DeliveryResult> {
        val body = try {
            payloads.read(item.payload)
        } catch (e: Exception) {
            return null to DeliveryResult(null, 0, "The stored payload can't be read: $e")
        } ?: return null to DeliveryResult(null, 0, "The stored payload is gone", retryable = false)

        return body to send(
            WebhookDestination(item.targetId, item.webhookId, item.targetName, item.url),
            body,
            item.id
        )
    }

    /** The body is encoded exactly once. The same array is signed and written to the socket. */
    fun send(destination: WebhookDestination, json: String, deliveryId: String): DeliveryResult =
        when (val resolved = credentials.resolve(destination)) {
            is ResolvedDestination.Unavailable ->
                DeliveryResult(null, 0, resolved.reason, retryable = resolved.retryable)

            is ResolvedDestination.Ready -> sender.send(
                WebhookRequest(
                    url = resolved.url,
                    mode = resolved.mode,
                    secret = resolved.secret,
                    body = json.toByteArray(Charsets.UTF_8),
                    deliveryId = deliveryId,
                    readsResponse = resolved.acceptsReply,
                )
            )
        }

    /** Sends right now, without retries, and adds the outcome to the delivery log. */
    suspend fun sendNow(
        destination: WebhookDestination,
        event: String,
        json: String,
    ): DeliveryResult = withContext(Dispatchers.IO) {
        val id = NanoIdUtils.randomNanoId()
        val result = send(destination, json, id)
        repository.recordImmediate(id, destination, event, result)
        result
    }

    suspend fun retry(context: Context, id: String): Boolean {
        val requeued = repository.requeue(id)
        if (requeued) {
            repository.getById(id)?.let { pausedByServer.remove(it.destinationKey) }
            start(context)
        }
        return requeued
    }

    suspend fun retryAllFailed(context: Context): Int {
        val count = repository.requeueAllFailed()
        if (count > 0) {
            pausedByServer.clear()
            start(context)
        }
        return count
    }

    private fun logResult(item: WebhookQueueEntity, result: DeliveryResult, nextAttempt: Long?) {
        val destination =
            WebhookDestination(item.targetId, item.webhookId, item.targetName, item.url)
        val details = arrayOf(
            "deliveryId" to item.id,
            "event" to item.event,
            "httpCode" to result.httpCode,
            "latencyMs" to result.latencyMs,
            "attempt" to item.retryCount + 1,
        )
        when {
            result.isSuccess ->
                log(LogEntry.Priority.INFO, "Webhook delivered", destination, *details)

            nextAttempt != null -> log(
                LogEntry.Priority.WARN, "Webhook failed, it will be retried", destination,
                *details, "error" to result.error
            )

            else -> log(
                LogEntry.Priority.ERROR, "Webhook failed", destination,
                *details, "error" to result.error
            )
        }
    }

    private fun log(
        priority: LogEntry.Priority,
        message: String,
        destination: WebhookDestination,
        vararg details: Pair<String, Any?>,
    ) = logs.insert(
        priority,
        NAME,
        message,
        mapOf(
            "target" to (destination.name ?: destination.targetId ?: destination.webhookId),
            "url" to WebhookUrls.redact(destination.url),
            *details,
        )
    )

    companion object {
        private const val NEW_DESTINATION_CHECK_MS = 1_000L
    }
}
