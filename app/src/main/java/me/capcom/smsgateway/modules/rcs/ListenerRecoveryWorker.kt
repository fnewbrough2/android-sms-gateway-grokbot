package me.capcom.smsgateway.modules.rcs

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Asks Android to bind the notification listener again, for phones nobody opens the app on. */
class ListenerRecoveryWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        MessagesNotificationListener.ensureBound(applicationContext)
        return Result.success()
    }

    companion object {
        private const val NAME = "ListenerRecoveryWorker"

        fun start(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<ListenerRecoveryWorker>(30, TimeUnit.MINUTES).build()
            )
        }

        fun stop(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}
