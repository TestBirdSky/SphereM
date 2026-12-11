package com.sphere.shortvideos

import android.app.Application
import com.bytedance.sdk.shortplay.api.PSSDK
import com.google.android.gms.ads.MobileAds
import com.sphere.shortvideos.data.DramaContentSource
import com.sphere.shortvideos.helper.AppLifecycleManager
import com.sphere.shortvideos.helper.AppHelper
import com.sphere.shortvideos.helper.SoundHelper
import com.sphere.shortvideos.helper.risk.HelperRiskNetCheck
import com.sphere.shortvideos.helper.InstallReferrerManager
import com.sphere.shortvideos.helper.LauageTools
import com.sphere.shortvideos.helper.RemoteConfHelper
import com.sphere.shortvideos.helper.ad.AdSdkHelper
import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.helper.mmkv.MMKVRepository
import com.sphere.shortvideos.helper.risk.RiskHelper
import com.sphere.shortvideos.notification.NotificationHelper
import com.sphere.shortvideos.notification.NotificationHelper.showOrUpdateNotifFix
import com.tencent.mmkv.MMKV
import com.thinkup.core.api.TUSDK
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlin.random.Random

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        mApp = this
        MMKV.initialize(this)
        DramaContentSource.decide()
        MMKVRepository.recordFirstLaunchTime()
        registerActivityLifecycleCallbacks(AppLifecycleManager)
        initAdmob()
        RemoteConfHelper().fetch()
        initPSSDK()
        InstallReferrerManager.fetch()
        initBackgroundActive()
        HelperRiskNetCheck.requestHerUser(this@App)
        AppHelper.registerInfo(this)
        SoundHelper.init(this)
        mFbAndAdjustHelper.initAdjust(this)
        NotificationHelper.scheduleLocalNotifications(this)
        RiskHelper.eventSession(this)
        showOrUpdateNotifFix(mApp,false)
    }

    private fun initBackgroundActive() {
        CoroutineScope(Dispatchers.IO).launch {
            delay(1000)
            while (true) {
                localEvent("active_back_session")
                delay(60_000L * 15)
            }
        }
    }

    private fun initAdmob() {
        CoroutineScope(Dispatchers.IO).launch {
            MobileAds.initialize(this@App) {}
        }
        AdSdkHelper.initMaxAndTopon(this)
        TUSDK.setLocalStrategyAssetPath(mApp, "localStrategy")
    }

    private fun initPSSDK() {
        val builder = PSSDK.Config.Builder()
        builder.appId("8403349").vodAppId("713016").securityKey("edd282c3e2fe35a6f305c508e8ec79d5")
            .licenseAssertPath("l-1237-ch-vod-a-713016.lic").debug(isDebugMode)
        PSSDK.init(this, builder.build()) { success, errorInfo ->
            logError("onInitFinished() called with: success = [$success], errorInfo = [$errorInfo]")
        }
        PSSDK.setEligibleAudience(true)
        if (LauageTools.isCurrentLanguageInWhitelist().not()) {
            val l = listOf("en", "id", "in", "pt", "th", "es")
            PSSDK.setContentLanguages(l)
        } //        else {
        //            val str = LauageTools.getMyLanguage()
        //            logError("getMyLanguage-->$str")
        //            PSSDK.setContentLanguages(listOf(str,"en"))
        //        }
    }

    override fun onTerminate() {
        super.onTerminate()
        NotificationHelper.unregisterReceiver(this)
    }

}
