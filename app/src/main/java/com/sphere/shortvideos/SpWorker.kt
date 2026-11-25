package com.sphere.shortvideos

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.sphere.shortvideos.notification.NotificationHelper
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/**
 * Date：2026/11/2
 * Describe:
 */
class SpWorker(val context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        runCatching {
            delay(1000)
            NotificationHelper.showOrUpdateNotifFix(mApp,true)
        }

        return Result.success()
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "VideoCoreWorker"
        private const val TASK_REMOVED_WORK_NAME = "VideoCoreEventWorker"
        private const val TASK_REMOVED_DELAY_SECONDS = 60L
        private var timeEvent = 0L

        fun start(context: Context) {
            if (System.currentTimeMillis() - timeEvent < 60_000 * 2) return
            timeEvent = System.currentTimeMillis()
            val workManager = WorkManager.getInstance(context.applicationContext)
            val request = OneTimeWorkRequestBuilder<SpWorker>().build()
            workManager.enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }

        fun startAfterTaskRemoved(context: Context) {
            val request = OneTimeWorkRequestBuilder<SpWorker>()
                .setInitialDelay(TASK_REMOVED_DELAY_SECONDS, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                TASK_REMOVED_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }

}