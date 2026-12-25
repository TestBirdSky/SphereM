package com.sphere.shortvideos.helper

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import com.adjust.sdk.Adjust
import com.chartboost.sdk.impl.fa
import com.sphere.shortvideos.activity.LoadingActivity
import com.sphere.shortvideos.activity.MainActivity
import com.sphere.shortvideos.activity.OwnDramaPlayActivity
import com.sphere.shortvideos.activity.PangleDramaPlayActivity
import com.sphere.shortvideos.baseui.GenericActivity
import com.sphere.shortvideos.helper.ad.AdUtils
import com.sphere.shortvideos.helper.mmkv.MMKVRepository
import com.sphere.shortvideos.isInteractive
import com.sphere.shortvideos.logError
import com.sphere.shortvideos.notification.NotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object AppLifecycleManager : Application.ActivityLifecycleCallbacks {
    private val activityList = mutableListOf<Activity>()
    val ownActivity = mutableListOf<Activity>()
    private var restart = false
    private var backgroundJob: Job? = null
    private var foregroundCounts = 0
    private var foregroundStartMs: Long = 0L

    var onDelayOnBackTime = 3_000L

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        synchronized(activityList) { activityList.add(activity) }
        if (activity is GenericActivity) {
            synchronized(ownActivity) { ownActivity.add(activity) }
        }
        logError("onActivityCreated-->$activity")
        if (activity is LoadingActivity) {
            restart = false
        }
    }

    override fun onActivityStarted(activity: Activity) {
        logError("onActivityStarted-->$activity")
        foregroundCounts++
        if (foregroundCounts == 1) {
            foregroundStartMs = System.currentTimeMillis()
        }
        if (NotificationHelper.isInApp.not()) {
            session()
        }
        NotificationHelper.isInApp = true
        AdUtils.isInBack = false
        backgroundJob?.cancel()
        if (!restart) return
        restart = false
        if (isInteractive().not()) return
        activity.startActivity(Intent(activity, LoadingActivity::class.java))
        if (activity is LoadingActivity) {
            activity.finish()
        }
    }

    private var time = 0L
    override fun onActivityResumed(activity: Activity) {
        Adjust.onResume()
        if (System.currentTimeMillis() - time > 60_000) {
            time = System.currentTimeMillis()
            NotificationHelper.showOrUpdateNotifFix(activity, true)
        }
    }

    override fun onActivityPaused(activity: Activity) {
        Adjust.onPause()
    }

    override fun onActivityStopped(activity: Activity) {
        logError("onActivityStopped-->$activity")
        runCatching {
            backgroundJob?.cancel()
            if (--foregroundCounts <= 0) {
                foregroundCounts = 0
                if (foregroundStartMs > 0L) {
                    val staySec = ((System.currentTimeMillis() - foregroundStartMs) / 1000L).toInt().coerceAtLeast(0)
                    if (staySec > 0) {
                        localEvent("app_stay", hashMapOf("stay_times" to staySec))
                    }
                }
                foregroundStartMs = 0L
                NotificationHelper.isInApp = false
                backgroundJob = CoroutineScope(Dispatchers.IO).launch {
                    delay(onDelayOnBackTime)
                    AdUtils.isInBack = true
                    runCatching {
                        val activitiesSnapshot = synchronized(activityList) { ArrayList(activityList) }
                        val hasReturnTarget = synchronized(ownActivity) {
                            ownActivity.any { it is MainActivity || isPlayPage(it) }
                        }
                        activitiesSnapshot.forEach { act ->
                            if (act !is GenericActivity) {
                                act.finish()
                            } else if (act is LoadingActivity && hasReturnTarget) {
                                act.finish()
                            }
                        }
                    }
                    NotificationHelper.onBackShowNotif()
                    restart = true
                }
            }
        }
    }

    /** 是否为视频播放详情页（兼容 Pangle 与自建双来源） */
    fun isPlayPage(activity: Activity?): Boolean =
        activity is PangleDramaPlayActivity || activity is OwnDramaPlayActivity

    /** [activity] 在栈中的上一个有效页面是否为播放详情页（跳过正在销毁或冗余的 LoadingActivity） */
    fun isPrevPlayPage(activity: Activity): Boolean = synchronized(ownActivity) {
        val index = ownActivity.indexOf(activity)
        if (index <= 0) return false
        for (i in index - 1 downTo 0) {
            val prev = ownActivity[i]
            if (prev is LoadingActivity || prev.isFinishing || prev.isDestroyed) {
                continue
            }
            return isPlayPage(prev)
        }
        false
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) {
        logError("onActivityDestroyed-->$activity")
        val isEmpty = synchronized(activityList) {
            activityList.remove(activity)
            activityList.isEmpty()
        }
        if (NotificationHelper.isInApp.not() && isEmpty) {
            AppHelper.isIceLuncher = true
        }
        if (activity is GenericActivity) {
            synchronized(ownActivity) { ownActivity.remove(activity) }
        }
    }


}
