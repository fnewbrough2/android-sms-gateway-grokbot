package me.capcom.smsgateway.modules.webhooks.workers

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.notifications.NotificationsService
import me.capcom.smsgateway.modules.services.ForegroundServices
import me.capcom.smsgateway.modules.webhooks.NAME
import me.capcom.smsgateway.modules.webhooks.WebhooksSettings
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookDeliveryService
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.concurrent.TimeUnit

/** Runs [WebhookDeliveryService.processDue] now, and again when the next retry is due. */
class WebhookQueueProcessorWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params), KoinComponent {

    private val notificationsSvc: NotificationsService by inject()
    private val logsSvc: LogsService by inject()
    private val deliveries: WebhookDeliveryService by inject()
    private val settings: WebhooksSettings by inject()

    override suspend fun doWork(): Result = try {
        deliveries.processDue()?.let { nextAttempt ->
            scheduleRetry(
                applicationContext,
                settings.internetRequired,
                (nextAttempt - System.currentTimeMillis()).coerceAtLeast(MIN_RETRY_DELAY_MS)
            )
        }
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logsSvc.insert(
            LogEntry.Priority.ERROR,
            NAME,
            "Webhook queue processing failed",
            mapOf("error" to e.toString(), "stackTrace" to e.stackTraceToString())
        )
        Result.retry()
    }

    /** Only used on Android 11 and older, where expedited work runs as a foreground service. */
    override suspend fun getForegroundInfo(): ForegroundInfo = ForegroundInfo(
        NotificationsService.NOTIFICATION_ID_WEBHOOK_WORKER,
        notificationsSvc.makeNotification(
            applicationContext,
            NotificationsService.NOTIFICATION_ID_WEBHOOK_WORKER,
            applicationContext.getString(R.string.processing_webhook_queue)
        ),
        ForegroundServices.TYPE_SPECIAL_USE,
    )

    companion object {
        private const val WORK_NAME = "webhook_queue_processor"
        private const val RETRY_WORK_NAME = "webhook_queue_retry"
        private const val MIN_RETRY_DELAY_MS = 1000L

        fun start(context: Context, internetRequired: Boolean) {
            val request = OneTimeWorkRequestBuilder<WebhookQueueProcessorWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(constraints(internetRequired))
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS
                )
                .build()

            // Replacing a run in progress is safe: it finishes and records the request it is
            // sending, and the new run waits for it. Keeping the old one could miss an event that
            // was queued just as it finished.
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }

        /** Separate from [WORK_NAME], so that waiting for a retry never delays a new message. */
        private fun scheduleRetry(context: Context, internetRequired: Boolean, delayMs: Long) {
            val request = OneTimeWorkRequestBuilder<WebhookQueueProcessorWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setConstraints(constraints(internetRequired))
                .build()

            // The retry work reschedules itself this way as its last step, so being replaced is fine.
            WorkManager.getInstance(context)
                .enqueueUniqueWork(RETRY_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }

        fun stop(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
            WorkManager.getInstance(context).cancelUniqueWork(RETRY_WORK_NAME)
        }

        private fun constraints(internetRequired: Boolean) = Constraints.Builder()
            .setRequiredNetworkType(
                if (internetRequired) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED
            )
            .build()
    }
}
