package com.sphere.shortvideos.notification

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.os.Build
import android.os.SystemClock
import android.widget.RemoteViews
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.sphere.shortvideos.R
import com.sphere.shortvideos.SpWorker
import com.sphere.shortvideos.SphereEventReceiver
import com.sphere.shortvideos.activity.LoadingActivity
import com.sphere.shortvideos.helper.WithdrawAmountHelper
import com.sphere.shortvideos.helper.isKRAndSam
import com.sphere.shortvideos.helper.isLikedOSDevice
import com.sphere.shortvideos.helper.isOnePlusDevice
import com.sphere.shortvideos.helper.isSamsungDevice
import com.sphere.shortvideos.helper.isXiaomiDevice
import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.helper.mmkv.MMKVData
import com.sphere.shortvideos.helper.permission.PermissionHelper
import com.sphere.shortvideos.helper.risk.RiskHelper
import com.sphere.shortvideos.isInteractive
import com.sphere.shortvideos.logError
import com.sphere.shortvideos.mApp
import com.sphere.shortvideos.helper.ad.SearchAdHelper
import com.sphere.shortvideos.service.SphereService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Date：2026/1/21
 * Describe: 通知助手类
 * 功能：注册用户解锁广播，间隔 30 分钟弹出通知
 */
object NotificationHelper {
    private val mainScope by lazy { CoroutineScope(Dispatchers.Main + SupervisorJob()) }
    private val notifPeriod = NotifPeriodImpl()
    private var lastShowNotifTime = 0L
    var isInApp = false
    internal const val NOTI_ID_UNLOCK = 1002
    internal const val NOTI_ID_UNLOCK2 = 1003
    internal const val NOTI_ID_TIMER = 1111
    internal const val NOTI_ID_TIMER2 = 1112
    internal const val NOTI_ID_TIMER3 = 1113
    internal const val NOTI_ID_BACK = 1114
    internal const val NOTI_ID_AD_CLICK = 1115
    internal const val NOTI_ID_BROAD_EVENT = 1116
    const val NOTI_ID_MEDIA = 18900
    const val NOTI_ID_FCM_DATA = 1221
    const val NOTI_ID_FIXED = 10091
    private const val MAX_AD_CLICK_NOTIFICATIONS_PER_DAY = 6

    // Generate one pool per process, excluding media and foreground-service IDs.
    private val notificationSystemIds = buildSet<Int> {
        while (size < 6) {
            val id = Random.nextInt(10000, 20001)
            if (id != NOTI_ID_MEDIA && id != NOTI_ID_FIXED) {
                add(id)
            }
        }
    }.toIntArray()
    private var notificationSystemIdIndex = 0

    const val NOTIFICATION_ID_KEY = "notification_id"
    internal const val ACTION_EVENT_ALPHA = "com.sphere.shortvideos.action.EVENT_ALPHA"
    internal const val ACTION_EVENT_BETA = "com.sphere.shortvideos.action.EVENT_BETA"
    private const val EVENT_REQUEST_CODE_ALPHA = 17301
    private const val EVENT_REQUEST_CODE_BETA = 17302
    private const val WORK_NAME_59 = "local_notification_59"

    const val LOCAL_TYPE_23 = 23
    const val LOCAL_TYPE_59 = 59
    const val LOCAL_TYPE_79 = 79

    private val listUserUnlockTitle = arrayListOf<Int>(R.string.notification_checkin_title,
        R.string.notification_drama_title,
        R.string.notification_reward_title,
        R.string.notification_almost_title)
    private val listUserUnlockContent = arrayListOf<Int>(R.string.notification_checkin_desc,
        R.string.notification_drama_desc,
        R.string.notification_reward_desc,
        R.string.notification_almost_desc)

    private val listScreenUnlockTitle = arrayListOf<Int>(
        R.string.notification_screen_on_title1,
        R.string.notification_screen_on_title2,
        R.string.notification_screen_on_title3,
        R.string.notification_screen_on_title4,
    )
    private val listScreenUnlockContent = arrayListOf<Int>(R.string.notification_screen_on_des1,
        R.string.notification_screen_on_des2,
        R.string.notification_screen_on_des3,
        R.string.notification_screen_on_des4)

    private val listLocal23Title = arrayListOf<Int>(
        R.string.notification_local_23_title1,
        R.string.notification_local_23_title2,
        R.string.notification_local_23_title3,
        R.string.notification_local_23_title4,
    )
    private val listLocal23Content = arrayListOf<Int>(
        R.string.notification_local_23_desc1,
        R.string.notification_local_23_desc2,
        R.string.notification_local_23_desc3,
        R.string.notification_local_23_desc4,
    )

    private val listLocal59Title = arrayListOf<Int>(
        R.string.notification_local_59_title1,
        R.string.notification_local_59_title2,
        R.string.notification_local_59_title3,
        R.string.notification_local_59_title4,
    )
    private val listLocal59Content = arrayListOf<Int>(
        R.string.notification_local_59_desc1,
        R.string.notification_local_59_desc2,
        R.string.notification_local_59_desc3,
        R.string.notification_local_59_desc4,
    )

    private val listLocal79Title = arrayListOf<Int>(
        R.string.notification_local_79_title1,
        R.string.notification_local_79_title2,
        R.string.notification_local_79_title3,
        R.string.notification_local_79_title4,
    )
    private val listLocal79Content = arrayListOf<Int>(
        R.string.notification_local_79_desc1,
        R.string.notification_local_79_desc2,
        R.string.notification_local_79_desc3,
        R.string.notification_local_79_desc4,
    )

    /**
     * 所有通知文案保持 title 和 desc 成对，广播通知单独持久化随机顺序。
     */
    private val allNotificationText by lazy {
        listOf(
            listUserUnlockTitle.zip(listUserUnlockContent),
            listScreenUnlockTitle.zip(listScreenUnlockContent),
            listLocal23Title.zip(listLocal23Content),
            listLocal59Title.zip(listLocal59Content),
            listLocal79Title.zip(listLocal79Content),
        ).flatten()
    }
    private val listAllTitle by lazy {
        ArrayList(allNotificationText.map { it.first })
    }
    private val listAllContent by lazy {
        ArrayList(allNotificationText.map { it.second })
    }

    const val CHANNEL_ID = "ser_notification_channel"
    private const val CHANNEL_NAME = "notification_ser"
    const val CHANNEL_ID_LOCAL_MAX = "local_notification_channel_max"  // 本地定时通知渠道（用于弹窗显示）
    private const val CHANNEL_NAME_LOCAL_MAX = "notification_local_max"
    const val CHANNEL_ID_MEDIA = "m_notification_channel"
    const val CHANNEL_ID_MEDIA_MAX = "m_notification_channel_max"
    private const val CHANNEL_NAME_MEDIA = "notification_m"
    private const val CHANNEL_NAME_MEDIA_MAX = "notification_m_max"
    private val notificationImplUU by lazy {
        NotificationImpl(NOTI_ID_UNLOCK, listUserUnlockTitle, listUserUnlockContent)
    }
    private val notificationImplSU by lazy {
        NotificationImpl(NOTI_ID_UNLOCK2, listScreenUnlockTitle, listScreenUnlockContent)
    }
    private var localIndex23 by MMKVData(0)
    private var localIndex59 by MMKVData(0)
    private var localIndex79 by MMKVData(0)
    private var allNotificationIndex by MMKVData(0)
    private var broadEventNotificationOrder by MMKVData("")
    private var broadEventNotificationIndex by MMKVData(0)
    private var lastNotificationCopy by MMKVData("")
    private var adClickNotificationDate by MMKVData("")
    private var adClickNotificationCount by MMKVData(0)

    private var screenUnlockReceiver: BroadcastReceiver? = null
    private var screenOnReceiver: BroadcastReceiver? = null
    private var isRegistered = false

    /**
     * 初始化通知渠道
     */
    fun initChannel(context: Context) { // 解锁通知渠道（静默）
        val importance =
            if (Build.VERSION.SDK_INT > Build.VERSION_CODES.VANILLA_ICE_CREAM && isLikedOSDevice()) NotificationManagerCompat.IMPORTANCE_MIN else NotificationManagerCompat.IMPORTANCE_DEFAULT
        NotificationManagerCompat.from(context)
            .createNotificationChannel(NotificationChannelCompat.Builder(CHANNEL_ID, importance).setSound(null, null)
                .setLightsEnabled(false).setVibrationEnabled(false).setShowBadge(false).setName(CHANNEL_NAME).build())
    }

    fun openMediaInfo() {
        mainScope.launch {
            delay(1500)
            logError("showMediaNotification")
            while (isSamsungDevice() && isInApp) {
                delay(1500)
                if (hasNotificationPermission(mApp).not()) {
                    break
                }
            }
            showMediaNotification(
                mApp, mApp.getString(listAllTitle.random()),
                mApp.getString(listAllContent.random()),
            )
        }
    }

    fun initNotificationChannel(context: Context): String {
        val channelIdStr = CHANNEL_ID_LOCAL_MAX
        NotificationManagerCompat.from(context).createNotificationChannel(NotificationChannelCompat.Builder(
            CHANNEL_ID_LOCAL_MAX,
            NotificationManagerCompat.IMPORTANCE_MAX).setLightsEnabled(true).setVibrationEnabled(true)
            .setShowBadge(true).setName(CHANNEL_NAME_LOCAL_MAX).build())
        return channelIdStr
    }

    fun initMediaNotificationChannel(context: Context, isShowN: Boolean = true): String {
        var channelIdStr: String
        if (isShowN) {
            channelIdStr = CHANNEL_ID_MEDIA_MAX
            NotificationManagerCompat.from(context).createNotificationChannel(NotificationChannelCompat.Builder(
                CHANNEL_ID_MEDIA_MAX,
                NotificationManagerCompat.IMPORTANCE_MAX).setLightsEnabled(true).setVibrationEnabled(true)
                .setShowBadge(true).setName(CHANNEL_NAME_MEDIA_MAX).build())
        } else {
            channelIdStr = CHANNEL_ID_MEDIA
            NotificationManagerCompat.from(context).createNotificationChannel(NotificationChannelCompat.Builder(
                CHANNEL_ID_MEDIA,
                NotificationManagerCompat.IMPORTANCE_DEFAULT,
            ).setShowBadge(true).setLightsEnabled(false).setVibrationEnabled(false).setName(CHANNEL_NAME_MEDIA).build())
        }
        return channelIdStr
    }

    private var job: Job? = null

    /**
     * 注册解锁广播
     */
    fun registerScreenUnlockReceiver(context: Context) {
        if (isRegistered) return
        screenOnReceiver = object : BroadcastReceiver() {
            private var timeLast = 0L
            override fun onReceive(context: Context?, intent: Intent?) {
                logError("registerScreenUnlockReceiver-->${intent?.action}")
                context?.let {
                    when (intent?.action) {
                        Intent.ACTION_SCREEN_ON -> {
                            if (System.currentTimeMillis() - timeLast < 45_000) return
                            job?.cancel()
                            job = CoroutineScope(Dispatchers.Main).launch {
                                if (hasMediaNotification(mApp).not()) {
                                    timeLast = System.currentTimeMillis()
                                    showMediaNotification(mApp,
                                        title = mApp.getString(listAllTitle.random()),
                                        contextStr = mApp.getString(listAllContent.random()))
                                } else {
                                    delay(10_000)
                                    if (isInteractive()) {
                                        timeLast = System.currentTimeMillis()
                                        notificationImplSU.showNotification(it)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        screenUnlockReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                logError("registerScreenUnlockReceiver-->${intent?.action}")
                context?.let {
                    when (intent?.action) {
                        Intent.ACTION_USER_PRESENT -> {
                            CoroutineScope(Dispatchers.Main).launch {
                                delay(1000)
                                notificationImplUU.showNotification(it)
                            }
                            SpWorker.start(mApp)
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
        }
        val filter2 = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
        }
        context.registerReceiver(screenUnlockReceiver, filter2)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(screenOnReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(screenOnReceiver, filter)
            }
        }

        isRegistered = true
    }

    /** 23/79 分钟使用非精确闹钟，59 分钟使用 WorkManager。 */
    fun scheduleLocalNotifications(context: Context) {
        registerScreenUnlockReceiver(context)
        openMediaInfo()
        scheduleLocalNotificationAlarms(context)
        enqueueLocalWorker(context, WORK_NAME_59, LOCAL_TYPE_59)
    }

    fun scheduleLocalNotificationAlarms(context: Context) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        scheduleInexactRepeatingAlarm(
            context = appContext,
            alarmManager = alarmManager,
            action = ACTION_EVENT_BETA,
            requestCode = EVENT_REQUEST_CODE_BETA,
            intervalMinutes = 79,
        )
        scheduleInexactRepeatingAlarm(
            context = appContext,
            alarmManager = alarmManager,
            action = ACTION_EVENT_ALPHA,
            requestCode = EVENT_REQUEST_CODE_ALPHA,
            intervalMinutes = 23,
        )
    }

    private fun scheduleInexactRepeatingAlarm(
        context: Context,
        alarmManager: AlarmManager,
        action: String,
        requestCode: Int,
        intervalMinutes: Int,
    ) {
        val alarmIntent = Intent(context, SphereEventReceiver::class.java).setAction(action)
        val existingPendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            alarmIntent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (existingPendingIntent != null) return

        val intervalMillis = TimeUnit.MINUTES.toMillis(intervalMinutes.toLong())
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            alarmIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        alarmManager.setInexactRepeating(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + intervalMillis,
            intervalMillis,
            pendingIntent,
        )
    }

    fun showLocalNotification(context: Context, type: Int, notifId: Int? = null): Job? {
        logError("showLocalNotification--->$type")
        val (titles, descs, index, notificationId) = when (type) {
            LOCAL_TYPE_23 -> Quad(listLocal23Title, listLocal23Content, localIndex23, notifId ?: NOTI_ID_TIMER)
            LOCAL_TYPE_59 -> Quad(listLocal59Title, listLocal59Content, localIndex59, notifId ?: NOTI_ID_TIMER2)
            LOCAL_TYPE_79 -> Quad(listLocal79Title, listLocal79Content, localIndex79, notifId ?: NOTI_ID_TIMER3)
            else -> Quad(listAllTitle, listAllContent, allNotificationIndex, notifId ?: NOTI_ID_TIMER)
        }
        if (titles.isEmpty() || descs.isEmpty()) return null
        val safeIndex = index.coerceAtLeast(0) % titles.size
        val title = context.getString(titles[safeIndex])
        val desc = context.getString(descs[safeIndex])
        when (type) {
            LOCAL_TYPE_23 -> localIndex23 = (safeIndex + 1) % titles.size
            LOCAL_TYPE_59 -> localIndex59 = (safeIndex + 1) % titles.size
            LOCAL_TYPE_79 -> localIndex79 = (safeIndex + 1) % titles.size
            else -> allNotificationIndex = (safeIndex + 1) % titles.size
        }
        return showUnifiedNotification(context, notificationId, title, desc)
    }

    private fun enqueueLocalWorker(context: Context, workName: String, type: Int) {
        val request = PeriodicWorkRequestBuilder<NCusWorker>(29,
            TimeUnit.MINUTES).setInputData(workDataOf(NCusWorker.KEY_TYPE to type))
            .setInitialDelay(17, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(workName, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /**
     * 注销广播
     */
    fun unregisterReceiver(context: Context) {
        runCatching {
            screenUnlockReceiver?.let {
                context.unregisterReceiver(it)
                screenUnlockReceiver = null
                isRegistered = false
            }
        }
    }


    /**
     * 检查通知权限
     */
    fun hasNotificationPermission(context: Context): Boolean {
        return PermissionHelper.areNotificationsEnabled(context)
    }

    private data class Quad(val titles: ArrayList<Int>,
                            val descs: ArrayList<Int>,
                            val index: Int,
                            val notificationId: Int)

    fun showNotiEvent(id: Int) {
        localEvent("all_noti_t", hashMapOf("type" to getType(id)))
    }

    fun clickNotiEvent(id: Int): String {
        val type = getType(id)
        localEvent("all_noti_c", hashMapOf("type" to type))
        return type
    }

    fun onAdClick(): Job {
        return mainScope.launch {
            delay(Random.nextLong(8_000L, 13_001L))
            if (isInApp) return@launch
            if (canShowAdClickNotification().not()) return@launch
            showUnifiedNotificationNow(
                mApp,
                NOTI_ID_AD_CLICK,
                mApp.getString(listAllTitle.random()),
                mApp.getString(listAllContent.random()),
                includeMediaNotification = false,
            )
        }
    }

    private fun getType(id: Int): String {
        return when (id) {
            NOTI_ID_TIMER -> "noti_1"
            NOTI_ID_TIMER2 -> "noti_2"
            NOTI_ID_TIMER3 -> "noti_3"
            NOTI_ID_BACK -> "noti_back" // 后台
            NOTI_ID_AD_CLICK -> "ad_click"
            NOTI_ID_BROAD_EVENT -> "broad_event"
            NOTI_ID_UNLOCK -> "unlock"
            NOTI_ID_UNLOCK2 -> "screen_on"
            NOTI_ID_FCM_DATA -> "fcm"
            NOTI_ID_FIXED -> "fixed"
            NOTI_ID_MEDIA -> "media"
            else -> "unKnown"
        }
    }

    fun showOrUpdateNotifFix(context: Context, isLauncherService: Boolean = false) {
        if (isKRAndSam()) return
        if (isLauncherService.not()) {
            updateFixedNotification(context)
            return
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && context is Application) {
                updateFixedNotification(context)
                return
            }
            if (System.currentTimeMillis() - timeFix < 60_000) return
            if (SphereService.isOpenService) {
                val hasCreated =
                    NotificationManagerCompat.from(context).activeNotifications.any { it.id == NOTI_ID_FIXED }
                if (!hasCreated) {
                    updateFixedNotification(context)
                }
            } else {
                try {
                    timeFix = System.currentTimeMillis()
                    ContextCompat.startForegroundService(context, Intent(context, SphereService::class.java))
                } catch (_: Throwable) {
                    timeFix = System.currentTimeMillis() - 30_000
                }
            }
        }
    }

    private var timeFix: Long = 0L

    /** 通知授权成功后重置服务状态并重启前台服务 */
    fun restartFixService(context: Context) { //        if (isDebugMode)return
        if (isKRAndSam()) return
        SphereService.isOpenService = false
        runCatching { context.stopService(Intent(context, SphereService::class.java)) }
        try {
            timeFix = System.currentTimeMillis()
            ContextCompat.startForegroundService(context, Intent(context, SphereService::class.java))
        } catch (_: Throwable) {
            timeFix = 0L
        }
    }

    fun showNotificationServiceInOther(context: Context) {
        logError("showNotificationServiceInOther 1111")
        if (SphereService.isOpenService) {
            val hasCreated = NotificationManagerCompat.from(context).activeNotifications.any { it.id == NOTI_ID_FIXED }
            if (!hasCreated) {
                updateFixedNotification(context)
            }
        } else {
            try {
                timeFix = System.currentTimeMillis()
                logError("showNotificationServiceInOther 2222")
                ContextCompat.startForegroundService(context, Intent(context, SphereService::class.java))
            } catch (_: Throwable) {
                timeFix = 0L
            }
        }
    }

    fun showFcmDataNotification(context: Context, title: String, desc: String) {
        if (isKRAndSam()) return
        if (hasNotificationPermission(context).not()) {
            logError("no post permission")
            return
        }
        showUnifiedNotification(context, NOTI_ID_FCM_DATA, title, desc)
    }

    fun showBroadEventNotification(context: Context) {
        if (isInApp) return
        val appContext = context.applicationContext
        mainScope.launch {
            if (hasNotificationPermission(appContext).not()) return@launch
            val candidate = nextBroadEventNotification(appContext) ?: return@launch
            if (showUnifiedNotificationNow(
                    appContext, NOTI_ID_BROAD_EVENT, candidate.title, candidate.desc,
                    includeMediaNotification = false,
                )) {
                advanceBroadEventNotification(candidate)
            }
        }
    }

    private fun updateFixedNotification(context: Context) {
        if (hasNotificationPermission(context).not()) {
            return
        }
        try {
            NotificationManagerCompat.from(context).notify(NOTI_ID_FIXED, createFixNotification(context))
        } catch (t: Throwable) {
        }
    }

    fun fetchFixNotif(context: Context): Notification {
        val useMedia =
            hasNotificationPermission(context).not() && SearchAdHelper.isMediaFgEnabled() && RiskHelper.isDoLimitWithIp()
                .not()
        if (useMedia) {
            runCatching {
                return createMediaNotification(context,
                    context.getString(listAllTitle.random()),
                    context.getString(listAllContent.random()))
            }.onFailure { logError("fetchFixNotif media error--->$it") }
        }
        return createFixNotification(context)
    }

    fun createFixNotification(context: Context): Notification {
        initChannel(context)
        fun buildFixedNotification() = context.run {
            val title =
                WithdrawAmountHelper.moneyFormatAddUnitWithNoSpace(WithdrawAmountHelper.fetchCurMoneyAndGetMoneyMinValue().first)
            val desc = getString(R.string.wi_notification_tips)
            val pendingIntent = PendingIntent.getActivity(this,
                NotificationHelper.NOTI_ID_FIXED,
                Intent(this, LoadingActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(NOTIFICATION_ID_KEY, NotificationHelper.NOTI_ID_FIXED)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

            val remoteView = RemoteViews(packageName, R.layout.layout_notification_fix).apply {
                setTextViewText(R.id.tv_title, title)
                setTextViewText(R.id.tv_des, desc)
                setOnClickPendingIntent(R.id.layout_root, pendingIntent)
                setOnClickPendingIntent(R.id.tv_withdraw, pendingIntent)
            }

            NotificationCompat.Builder(this, NotificationHelper.CHANNEL_ID).setSmallIcon(R.drawable.ic_notification_app)
                .setGroupSummary(false).setGroup("Drama").setSound(null).setContentTitle(title).setContentText(desc)
                .setStyle(NotificationCompat.DecoratedCustomViewStyle()).setCustomContentView(remoteView)
                .setCustomBigContentView(remoteView).setOngoing(true).setOnlyAlertOnce(true)
                .setContentIntent(pendingIntent).build()
        }
        return buildFixedNotification()
    }

    private var jobBack: Job? = null
    private var lastEventTime = 0L
    fun onBackShowNotif() {
        if (System.currentTimeMillis() - lastEventTime < 39_000) return
        jobBack?.cancel()
        jobBack = mainScope.launch {
            if (isInteractive().not()) return@launch
            if (isInApp) return@launch
            lastEventTime = System.currentTimeMillis()
            showUnifiedNotification(mApp,
                NOTI_ID_BACK,
                mApp.getString(listAllTitle.random()),
                mApp.getString(listAllContent.random()))
        }
    }

    fun showUnifiedNotification(
        context: Context,
        notificationId: Int,
        title: String,
        desc: String,
        includeMediaNotification: Boolean = true,
    ): Job {
        val appContext = context.applicationContext
        return mainScope.launch {
            showUnifiedNotificationNow(appContext, notificationId, title, desc, includeMediaNotification)
        }
    }

    private fun showUnifiedNotificationNow(
        context: Context,
        notificationId: Int,
        title: String,
        desc: String,
        includeMediaNotification: Boolean,
    ): Boolean {
        if (isKRAndSam()) return false
        logError("showUnifiedNotificationNow-->$notificationId --$title")
        return runCatching {
            val hasPermission = hasNotificationPermission(context)
            val now = System.currentTimeMillis()
            if (lastShowNotifTime > 0L && now - lastShowNotifTime < 10_000L) return@runCatching false
            if (!notifPeriod.isShowNotif(notificationId)) {
                logError("show limit --->notificationId $notificationId")
                return@runCatching false
            }
            if (includeMediaNotification || hasPermission.not()) {
                showMediaNotificationNow(context, title, desc)
            }
            if (!hasPermission) {
                logError("no notification permission -> $notificationId")
                return@runCatching false
            }
            val notification = createLocalNotification(context, notificationId, title, desc)
            val posted = postNotification(context, notificationId, notification)
            if (posted) {
                lastShowNotifTime = now
                recordLastNotificationCopy(title, desc)
                if (notificationId == NOTI_ID_AD_CLICK) {
                    recordAdClickNotificationShown()
                }
            }
            posted
        }.onFailure { logError("local notification error--->$it") }.getOrDefault(false)
    }

    private class BroadEventNotification(
        val title: String,
        val desc: String,
        val orderPosition: Int,
        val orderSize: Int,
    )

    private fun nextBroadEventNotification(context: Context): BroadEventNotification? {
        val size = minOf(listAllTitle.size, listAllContent.size)
        if (size == 0) return null

        val order = getBroadEventNotificationOrder(size)
        val startPosition = broadEventNotificationIndex.mod(size)
        repeat(size) { offset ->
            val orderPosition = (startPosition + offset).mod(size)
            val textIndex = order[orderPosition]
            val title = context.getString(listAllTitle[textIndex])
            val desc = context.getString(listAllContent[textIndex])
            if (notificationCopyKey(title, desc) != lastNotificationCopy) {
                return BroadEventNotification(title, desc, orderPosition, size)
            }
        }
        return null
    }

    private fun getBroadEventNotificationOrder(size: Int): List<Int> {
        val savedOrder = broadEventNotificationOrder.split(',').mapNotNull(String::toIntOrNull)
        if (savedOrder.size == size && savedOrder.toSet().size == size && savedOrder.all { it in 0 until size }) {
            return savedOrder
        }

        val newOrder = (0 until size).shuffled()
        broadEventNotificationOrder = newOrder.joinToString(",")
        broadEventNotificationIndex = 0
        return newOrder
    }

    private fun advanceBroadEventNotification(candidate: BroadEventNotification) {
        val nextPosition = candidate.orderPosition + 1
        if (nextPosition < candidate.orderSize) {
            broadEventNotificationIndex = nextPosition
            return
        }
        broadEventNotificationOrder = (0 until candidate.orderSize).shuffled().joinToString(",")
        broadEventNotificationIndex = 0
    }

    private fun recordLastNotificationCopy(title: String, desc: String) {
        lastNotificationCopy = notificationCopyKey(title, desc)
    }

    private fun notificationCopyKey(title: String, desc: String): String {
        return "$title\u0000$desc"
    }

    private fun canShowAdClickNotification(): Boolean {
        resetAdClickNotificationCountIfNeeded()
        return adClickNotificationCount < MAX_AD_CLICK_NOTIFICATIONS_PER_DAY
    }

    private fun recordAdClickNotificationShown() {
        resetAdClickNotificationCountIfNeeded()
        adClickNotificationCount++
    }

    private fun resetAdClickNotificationCountIfNeeded() {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        if (adClickNotificationDate != today) {
            adClickNotificationDate = today
            adClickNotificationCount = 0
        }
    }

    private fun createLocalNotification(
        context: Context,
        notificationId: Int,
        title: String,
        desc: String,
    ): Notification {
        val channelId = initNotificationChannel(context)
        val smallView = RemoteViews(context.packageName, R.layout.layout_notification_small).apply {
            setTextViewText(R.id.tv_title, title)
        }
        val centerView = RemoteViews(context.packageName,
            arrayListOf(R.layout.layout_notif_center, R.layout.layout_notification_center).random()).apply {
            setTextViewText(R.id.tv_title, title)
        }
        val bigView = RemoteViews(context.packageName, R.layout.layout_notification_big).apply {
            setTextViewText(R.id.tv_des, desc)
            setTextViewText(R.id.tv_btn, context.getString(R.string.start))
        }
        val builder = NotificationCompat.Builder(context, channelId).setSmallIcon(R.drawable.ic_notification_app)
            .setContentTitle(title).setContentText(desc).setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setPriority(NotificationCompat.PRIORITY_MAX)
            .setContentIntent(getPendingI(context, notificationId)).setGroupSummary(false).setGroup("Sphere")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (isXiaomiDevice()) {
                builder.setCustomContentView(centerView).setCustomBigContentView(bigView)
            } else {
                if (isSamsungDevice()) {
                    val samLayout = listOf(
                        R.layout.layout_notification_heads_sam,
                        R.layout.layout_notification_heads_sam_text,
                    ).random()
                    val sam = RemoteViews(context.packageName, samLayout).apply {
                        if (samLayout == R.layout.layout_notification_heads_sam_text) {
                            setTextViewText(R.id.tv_title, title)
                            setTextViewText(R.id.tv_des, desc)
                        } else {
                            setTextViewText(R.id.tv_title, title)
                            setTextViewText(R.id.tv_btn, context.getString(R.string.open_now))
                        }
                    }
                    builder.setCustomContentView(smallView).setCustomHeadsUpContentView(if (isInApp) smallView else sam)
                        .setCustomBigContentView(bigView)
                } else {
                    builder.setCustomContentView(smallView)
                        .setCustomHeadsUpContentView(if (isInApp) smallView else centerView)
                        .setCustomBigContentView(bigView)
                }
            }
            builder.setStyle(NotificationCompat.DecoratedCustomViewStyle())
        } else {
            if (isXiaomiDevice() || isSamsungDevice() || isOnePlusDevice()) {
                builder.setCustomContentView(centerView).setCustomHeadsUpContentView(centerView)
                    .setCustomBigContentView(bigView)
            } else {
                builder.setCustomContentView(bigView).setCustomHeadsUpContentView(bigView)
                    .setCustomBigContentView(bigView)
            }
        }
        return builder.build()
    }

    fun showMediaNotification(context: Context, title: String, contextStr: String) {
        val appContext = context.applicationContext
        mainScope.launch {
            showMediaNotificationNow(appContext, title, contextStr)
        }
    }

    private fun showMediaNotificationNow(context: Context, title: String, desc: String): Boolean {
        return runCatching {
            logError("showMediaNotificationNow $title")
            if (!notifPeriod.isShowNotif(NOTI_ID_MEDIA)) return@runCatching false
            val isLimit = RiskHelper.isDoLimit()
            logError("showMediaNotificationNow isLimit=$isLimit")
            postNotification(context, NOTI_ID_MEDIA, createMediaNotification(context, title, desc, isLimit.not()))
        }.onFailure { logError("media notification error--->$it") }.getOrDefault(false)
    }

    private fun createMediaNotification(
        context: Context,
        title: String,
        desc: String,
        isOngoing: Boolean = false,
    ): Notification {
        val channelId = initMediaNotificationChannel(context, isShowN = !isInApp)
        val pendingIntent = getPendingI(context, NOTI_ID_MEDIA)
        val builder = NotificationCompat.Builder(context, channelId).setSmallIcon(R.drawable.ic_notification_app)
            .setContentIntent(pendingIntent).setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setLargeIcon(Icon.createWithResource(context, R.drawable.ic_notification_small_app_icon))
            .setContentTitle(title).setContentText(desc)
        if (isOngoing) {
            builder.setOngoing(true)
        }
        runCatching {
            MediaNotificationReflection.setMediaStyleByReflection(context, builder, "MediaSessionSphere", pendingIntent)
        }
        return builder.build().also {
            if (isOngoing) {
                it.flags = it.flags or Notification.FLAG_ONGOING_EVENT or Notification.FLAG_NO_CLEAR
            }
        }
    }


    @Synchronized
    private fun nextNotificationSystemId(): Int {
        val id = notificationSystemIds[notificationSystemIdIndex]
        notificationSystemIdIndex = (notificationSystemIdIndex + 1) % notificationSystemIds.size
        return id
    }

    @SuppressLint("MissingPermission")
    private fun postNotification(context: Context, notificationId: Int, notification: Notification): Boolean {
        val posted = runCatching {
            val systemId = when {
                notificationId == NOTI_ID_MEDIA || notificationId == NOTI_ID_FIXED -> notificationId
                Build.VERSION.SDK_INT > Build.VERSION_CODES.VANILLA_ICE_CREAM && isLikedOSDevice() -> 23980
                else -> nextNotificationSystemId()
            }
            NotificationManagerCompat.from(context).notify(systemId, notification)
        }.onFailure { logError("post notification error--->$it") }.isSuccess
        if (posted) {
            notifPeriod.showEvent(notificationId)
            showNotiEvent(notificationId)
        }
        return posted
    }

    fun getPendingI(context: Context, id: Int): PendingIntent {
        val pendingIntent =
            PendingIntent.getActivity(context, Random.nextInt(), Intent(context, LoadingActivity::class.java).apply {
                putExtra(NOTIFICATION_ID_KEY, id)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }, PendingIntent.FLAG_IMMUTABLE)
        return pendingIntent
    }

    fun hasMediaNotification(context: Context): Boolean {
        return runCatching {
            NotificationManagerCompat.from(context).activeNotifications.any { notification ->
                notification.id == NOTI_ID_MEDIA
            }
        }.getOrDefault(false)
    }

    fun showFcmService(context: Context) {
        runCatching {
            if (SphereService.isOpenService.not()) {
                try {
                    ContextCompat.startForegroundService(context, Intent(context, SphereService::class.java))
                } catch (_: Throwable) {
                }
            }
        }

    }

}
