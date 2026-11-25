package com.sphere.shortvideos

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.sphere.shortvideos.notification.NotificationHelper

class SphereEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val appContext = context?.applicationContext ?: return
        val type = when (intent?.action) {
            NotificationHelper.ACTION_EVENT_ALPHA -> NotificationHelper.LOCAL_TYPE_23
            NotificationHelper.ACTION_EVENT_BETA -> NotificationHelper.LOCAL_TYPE_79
            else -> return
        }
        if (NotificationHelper.isInApp) return

        val pendingResult = goAsync()
        val job = runCatching {
            NotificationHelper.showLocalNotification(appContext, type)
        }.getOrElse {
            pendingResult.finish()
            return
        }
        if (job == null) {
            pendingResult.finish()
        } else {
            job.invokeOnCompletion { pendingResult.finish() }
        }
    }
}
