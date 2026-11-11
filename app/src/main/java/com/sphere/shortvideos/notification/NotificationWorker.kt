package com.sphere.shortvideos.notification

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.sphere.shortvideos.SpWorker
import com.sphere.shortvideos.mApp
import kotlinx.coroutines.delay

class NotificationWorker(
    val context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val type = inputData.getInt(KEY_TYPE, NotificationHelper.LOCAL_TYPE_59)
        NotificationHelper.showLocalNotification(applicationContext, type)?.join()
        delay(4_000)
        SpWorker.start(context)
        return Result.success()
    }

    companion object {
        const val KEY_TYPE = "local_notify_type"
    }
}
