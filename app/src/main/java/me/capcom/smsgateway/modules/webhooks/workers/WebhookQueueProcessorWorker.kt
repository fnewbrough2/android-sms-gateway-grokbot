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
import kotlinx.coroutines.delay
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.notifications.NotificationsService
import me.capcom.smsgateway.modules.services.ForegroundServices
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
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
        processUntilNothingIsHeld()?.let { nextAttempt ->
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

    /**
     * Stays awake for messages that are held back for a few seconds. Delayed work would leave them
     * waiting much longer while the phone sleeps.
     */
    private suspend fun processUntilNothingIsHeld(): Long? {
        while (true) {
            val nextAttempt = deliveries.processDue()
            val wait = (deliveries.nextUnsentMessageTime() ?: return nextAttempt) - System.currentTimeMillis()
            if (wait > MAX_HOLD_MS) return nextAttempt
            delay(wait.coerceAtLeast(MIN_HOLD_MS))
        }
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
        internal const val WORK_NAME = "webhook_queue_processor"
        private const val RETRY_WORK_NAME = "webhook_queue_retry"
        private const val MIN_RETRY_DELAY_MS = 1000L
        private const val MIN_HOLD_MS = 250L
        private val MAX_HOLD_MS = WebhookTarget.COALESCE_WINDOW_RANGE.last * 1000L

        /** @param isRunning whether a run is in progress that will pick up what was just queued */
        fun start(context: Context, internetRequired: Boolean, isRunning: Boolean) {
            val request = OneTimeWorkRequestBuilder<WebhookQueueProcessorWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(constraints(internetRequired))
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS
                )
                .build()

            val policy = if (isRunning) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, request)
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
