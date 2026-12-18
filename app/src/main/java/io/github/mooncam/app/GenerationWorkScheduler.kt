package io.github.mooncam.app

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object GenerationWorkScheduler {
    private const val UNIQUE_WORK_NAME = MoonUpgradeCompat.WORK_CHAIN
    internal val remoteWake = GenerationParallelQueue.Wake()

    internal const val SAVE_ONLY = "moon_save_only"
    private const val SAVE_WORK = "moon_local_finish"

    fun enqueueLocal(context: Context) {
        val request = OneTimeWorkRequestBuilder<GenerationWorker>()
            .setInputData(androidx.work.workDataOf(SAVE_ONLY to true))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            SAVE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request
        )
    }

    fun enqueue(context: Context) {
        // New work can fill an empty slot in the already running owner.
        remoteWake.signal()
        if (GenerationStore(context.applicationContext).list().any { it.status == GenerationStatus.READY_TO_SAVE }) {
            enqueueLocal(context)
        }
        val request = OneTimeWorkRequestBuilder<GenerationWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(UNIQUE_WORK_NAME)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            UNIQUE_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
    }
}
