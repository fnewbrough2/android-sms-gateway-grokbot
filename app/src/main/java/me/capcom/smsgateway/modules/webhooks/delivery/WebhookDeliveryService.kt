package me.capcom.smsgateway.modules.webhooks.delivery

import android.content.Context
import com.aventrix.jnanoid.jnanoid.NanoIdUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.webhooks.NAME
import me.capcom.smsgateway.modules.webhooks.WebhookPayloadStorage
import me.capcom.smsgateway.modules.webhooks.WebhooksSettings
import me.capcom.smsgateway.modules.webhooks.db.WebhookQueueEntity
import me.capcom.smsgateway.modules.webhooks.db.WebhookQueueRepository
import me.capcom.smsgateway.modules.webhooks.workers.SendWebhookWorker
import me.capcom.smsgateway.modules.webhooks.workers.WebhookQueueProcessorWorker
import kotlin.coroutines.coroutineContext

/** Queues webhook deliveries, sends the due ones and keeps the delivery log. */
class WebhookDeliveryService(
    private val repository: WebhookQueueRepository,
    private val payloads: WebhookPayloadStorage,
    private val credentials: WebhookCredentials,
    private val sender: WebhookSender,
    private val settings: WebhooksSettings,
    private val logs: LogsService,
) {
    private val processing = Mutex()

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

    fun start(context: Context) =
        WebhookQueueProcessorWorker.start(context, settings.internetRequired)

    /**
     * Sends everything that is due and returns when the next retry is due, or null.
     *
     * Only one call runs at a time in the only process of the app. A row that is still marked as
     * processing at the start therefore belongs to a run that was killed.
     */
    suspend fun processDue(): Long? = processing.withLock {
        repository.recoverInterrupted()

        while (true) {
            coroutineContext.ensureActive()

            val batch = repository.getPendingWebhooks(BATCH_SIZE)
            if (batch.isEmpty()) break

            // A dead destination must not hold up the others.
            coroutineScope {
                batch.groupBy { it.targetId ?: it.webhookId ?: it.url }
                    .values
                    .map { group -> async(Dispatchers.IO) { processGroup(group) } }
                    .awaitAll()
            }
        }

        repository.cleanupOldEntries()
        repository.getNextAttemptTime()
    }

    private suspend fun processGroup(group: List<WebhookQueueEntity>) {
        group.forEachIndexed { index, item ->
            coroutineContext.ensureActive()

            // Once a request may have left the phone its outcome has to be recorded.
            val postponedUntil = withContext(NonCancellable) {
                if (!repository.startProcessing(item.id)) return@withContext null

                val result = deliver(item)
                val nextAttempt = repository.recordResult(item.id, result, settings.retryCount)
                logResult(item, result, nextAttempt)

                nextAttempt.takeIf { result.httpCode == null }
            }

            if (postponedUntil != null) {
                repository.postpone(group.drop(index + 1).map { it.id }, postponedUntil)
                return
            }
        }
    }

    private fun deliver(item: WebhookQueueEntity): DeliveryResult {
        val body = try {
            payloads.read(item.payload)
        } catch (e: Exception) {
            return DeliveryResult(null, 0, "The stored payload can't be read: $e")
        } ?: return DeliveryResult(null, 0, "The stored payload is gone", retryable = false)

        return send(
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
        if (requeued) WebhookQueueProcessorWorker.start(context, settings.internetRequired)
        return requeued
    }

    suspend fun retryAllFailed(context: Context): Int {
        val count = repository.requeueAllFailed()
        if (count > 0) WebhookQueueProcessorWorker.start(context, settings.internetRequired)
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
        private const val BATCH_SIZE = 20
    }
}
