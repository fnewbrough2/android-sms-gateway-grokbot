package me.capcom.smsgateway.modules.webhooks.workers

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.aventrix.jnanoid.jnanoid.NanoIdUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.notifications.NotificationsService
import me.capcom.smsgateway.modules.services.ForegroundServices
import me.capcom.smsgateway.modules.webhooks.NAME
import me.capcom.smsgateway.modules.webhooks.WebhookPayloadStorage
import me.capcom.smsgateway.modules.webhooks.WebhooksSettings
import me.capcom.smsgateway.modules.webhooks.delivery.AutoReplyService
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDeliveryService
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDestination
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.component.inject
import java.util.concurrent.TimeUnit

/**
 * Sends one webhook without the persistent queue. Only used when the queue can't be written, for
 * example because the database is damaged. Normal deliveries go through
 * [WebhookQueueProcessorWorker]. Both sign and send through [WebhookDeliveryService.send].
 */
class SendWebhookWorker(appContext: Context, params: WorkerParameters) :
    CoroutineWorker(appContext, params), KoinComponent {

    private val notificationsSvc: NotificationsService by inject()
    private val logsSvc: LogsService by inject()
    private val settings: WebhooksSettings by inject()
    private val payloads: WebhookPayloadStorage by inject()
    private val deliveries: WebhookDeliveryService by inject()
    private val autoReplies: AutoReplyService by inject()

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val deliveryId = inputData.getString(INPUT_DELIVERY_ID) ?: return@withContext Result.failure()
        val url = inputData.getString(INPUT_URL) ?: return@withContext Result.failure()
        val json = inputData.getString(INPUT_PAYLOAD)?.let(payloads::read)
            ?: return@withContext Result.failure()

        val result = deliveries.send(
            WebhookDestination(
                targetId = inputData.getString(INPUT_TARGET_ID),
                webhookId = inputData.getString(INPUT_WEBHOOK_ID),
                name = null,
                url = url,
            ),
            json,
            deliveryId,
        )
        val willRetry =
            !result.isSuccess && result.retryable && runAttemptCount < settings.retryCount

        logsSvc.insert(
            when {
                result.isSuccess -> LogEntry.Priority.INFO
                willRetry -> LogEntry.Priority.WARN
                else -> LogEntry.Priority.ERROR
            },
            NAME,
            if (result.isSuccess) "Webhook delivered directly" else "Direct webhook delivery failed",
            mapOf(
                "deliveryId" to deliveryId,
                "httpCode" to result.httpCode,
                "error" to result.error,
                "attempt" to runAttemptCount + 1,
            )
        )

        if (willRetry) return@withContext Result.retry()

        payloads.delete(deliveryId)
        autoReplies.onDelivered(json, deliveryId, result)
        if (result.isSuccess) Result.success() else Result.failure()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = ForegroundInfo(
        NotificationsService.NOTIFICATION_ID_WEBHOOK_WORKER,
        notificationsSvc.makeNotification(
            applicationContext,
            NotificationsService.NOTIFICATION_ID_WEBHOOK_WORKER,
            applicationContext.getString(R.string.sending_webhook)
        ),
        ForegroundServices.TYPE_SPECIAL_USE,
    )

    companion object : KoinComponent {
        private const val INPUT_DELIVERY_ID = "deliveryId"
        private const val INPUT_TARGET_ID = "targetId"
        private const val INPUT_WEBHOOK_ID = "webhookId"
        private const val INPUT_URL = "url"
        private const val INPUT_PAYLOAD = "payload"

        fun start(
            context: Context,
            destination: WebhookDestination,
            json: String,
            internetRequired: Boolean,
        ) {
            val deliveryId = NanoIdUtils.randomNanoId()
            val payloadRef = get<WebhookPayloadStorage>().save(deliveryId, json)

            val request = OneTimeWorkRequestBuilder<SendWebhookWorker>()
                .setInputData(
                    workDataOf(
                        INPUT_DELIVERY_ID to deliveryId,
                        INPUT_TARGET_ID to destination.targetId,
                        INPUT_WEBHOOK_ID to destination.webhookId,
                        INPUT_URL to destination.url,
                        INPUT_PAYLOAD to payloadRef,
                    )
                )
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS
                )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(
                            if (internetRequired) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED
                        )
                        .build()
                )
                .build()

            WorkManager.getInstance(context).enqueue(request)
        }
    }
}
