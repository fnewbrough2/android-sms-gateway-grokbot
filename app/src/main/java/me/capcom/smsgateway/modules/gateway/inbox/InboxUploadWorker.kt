package me.capcom.smsgateway.modules.gateway.inbox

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
import androidx.work.WorkerParameters
import com.google.gson.GsonBuilder
import com.google.gson.JsonParseException
import io.ktor.client.plugins.ClientRequestException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.capcom.smsgateway.R
import me.capcom.smsgateway.extensions.configure
import me.capcom.smsgateway.modules.gateway.GatewayApi
import me.capcom.smsgateway.modules.gateway.GatewayService
import me.capcom.smsgateway.modules.gateway.MODULE_NAME
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.notifications.NotificationsService
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.Date
import java.util.concurrent.TimeUnit

class InboxUploadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params), KoinComponent {

    private val notificationsSvc: NotificationsService by inject()
    private val logsSvc: LogsService by inject()
    private val repository: InboxUploadRepository by inject()
    private val gatewayService: GatewayService by inject()
    private val gson = GsonBuilder().configure().create()

    companion object {
        private const val BATCH_SIZE = 100
        private const val MIN_BACKOFF_DELAY_MS = 5000L
        private const val WORK_NAME = "inbox_upload_processor"

        /** These say nothing about the messages: log in again, wait, or slow down. */
        private val TEMPORARY_CODES = setOf(401, 403, 408, 425, 429)

        /** Whether the server will never take these messages. */
        internal fun isPermanent(e: Exception): Boolean =
            e is ClientRequestException && e.response.status.value !in TEMPORARY_CODES

        fun start(context: Context) {
            val request = OneTimeWorkRequestBuilder<InboxUploadWorker>()
                .setBackoffCriteria(
                    BackoffPolicy.LINEAR,
                    MIN_BACKOFF_DELAY_MS,
                    TimeUnit.MILLISECONDS
                )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                request,
            )
        }

        fun stop(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        // Registering starts this worker again.
        if (!gatewayService.isRegistered) return@withContext Result.success()

        return@withContext try {
            processPending()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logsSvc.insert(
                LogEntry.Priority.ERROR,
                MODULE_NAME,
                "Inbox upload failed: ${e.message}",
                mapOf("error" to e.toString(), "stackTrace" to e.stackTraceToString()),
            )
            Result.retry()
        }
    }

    private suspend fun processPending() {
        while (true) {
            val pending = repository.getPending(BATCH_SIZE)
            if (pending.isEmpty()) return
            uploadRecursive(pending)
        }
    }

    /**
     * Splits a rejected batch until the messages the server refuses are alone. Only those are
     * dropped. Any other error ends the run and leaves everything that is not uploaded yet.
     */
    private suspend fun uploadRecursive(entities: List<InboxUploadEntity>) {
        if (entities.isEmpty()) return

        try {
            gatewayService.uploadInbox(entities.map { entity -> buildMessage(entity) })
            repository.complete(entities.map { it.id })
        } catch (e: Exception) {
            if (!isPermanent(e) && e !is JsonParseException) throw e

            if (entities.size == 1) {
                logsSvc.insert(
                    LogEntry.Priority.ERROR,
                    MODULE_NAME,
                    "Inbox message was refused and dropped: ${e.message}",
                    mapOf("messageId" to entities[0].messageId, "error" to e.toString()),
                )
                repository.complete(listOf(entities[0].id))
            } else {
                val mid = entities.size / 2
                uploadRecursive(entities.subList(0, mid))
                uploadRecursive(entities.subList(mid, entities.size))
            }
        }
    }

    private fun buildMessage(entity: InboxUploadEntity): GatewayApi.InboxMessage {
        val attachments = entity.attachmentsEncrypted?.let { serializedAttachments ->
            gson.fromJson(serializedAttachments, Array<EncryptedAttachment>::class.java).map {
                GatewayApi.InboxMessageAttachment(
                    it.partId,
                    it.contentType,
                    it.name,
                    it.size,
                    it.data
                )
            }
        }

        return GatewayApi.InboxMessage(
            id = entity.messageId,
            type = entity.type,
            sender = entity.senderEncrypted,
            recipient = entity.recipientEncrypted,
            simNumber = entity.simNumber,
            content = entity.contentEncrypted,
            isEncrypted = true,
            createdAt = Date(entity.messageCreatedAt),
            attachments = attachments,
        )
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = notificationsSvc.makeNotification(
            applicationContext,
            NotificationsService.NOTIFICATION_ID_INBOX_WORKER,
            applicationContext.getString(R.string.processing_inbox_queue),
        )
        return ForegroundInfo(NotificationsService.NOTIFICATION_ID_INBOX_WORKER, notification)
    }
}
