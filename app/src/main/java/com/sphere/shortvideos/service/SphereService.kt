package com.sphere.shortvideos.service

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.sphere.shortvideos.activity.LoadingActivity
import com.sphere.shortvideos.logError
import com.sphere.shortvideos.mApp
import com.sphere.shortvideos.notification.NotificationHelper

/**
 * Date：2026/1/29
 * Describe:
 */
class SphereService : Service() {

    companion object {
        var isOpenService = false
    }

    override fun onCreate() {
        super.onCreate()
        isOpenService = true // 确保通知渠道在启动前台服务之前已初始化
        NotificationHelper.initChannel(this)
    }


    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        runCatching {
            try {
                logError("onStartCommand-->") // Android 要求：通过 startForegroundService 启动后，必须在 5s 内调用 startForeground
                val notification = NotificationHelper.fetchFixNotif(this)
                startForeground(NotificationHelper.NOTI_ID_FIXED, notification)
                logError("onStartCommand-->22222")
            } catch (t: Throwable) {
            }
        }
        return START_STICKY
    }

    override fun onBind(p0: Intent?): IBinder? {
        return null
    }

    override fun onDestroy() {
        isOpenService = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }


}
