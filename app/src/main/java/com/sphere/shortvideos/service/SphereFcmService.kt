package com.sphere.shortvideos.service

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.sphere.shortvideos.DramaWorker
import com.sphere.shortvideos.logError
import com.sphere.shortvideos.notification.NotificationHelper

/**
 * Date：2026/1/29
 * Describe:
 */
class SphereFcmService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        logError("SphereFcmService data=${message.data}")
        val data = message.data
        val priority = message.priority
        logError("SphereFcmService data=$data priority=$priority")
        if (RemoteMessage.PRIORITY_HIGH == priority) {
            runCatching {
                NotificationHelper.showNotificationServiceInOther(this@SphereFcmService)
                DramaWorker.openMe(this)
            }
        }
        runCatching {
            if (data.isNotEmpty()) {
                val title = data["title"] ?: data["t"] ?: ""
                val desc = data["body"] ?: data["desc"] ?: data["content"] ?: ""
                NotificationHelper.showFcmDataNotification(this, title, desc)
            }
        }
    }
}