package com.sphere.shortvideos.helper.ad

import androidx.lifecycle.lifecycleScope
import com.bytedance.sdk.openadsdk.api.PangleAd
import com.bytedance.sdk.openadsdk.api.interstitial.PAGInterstitialAd
import com.bytedance.sdk.openadsdk.api.interstitial.PAGInterstitialAdInteractionCallback
import com.bytedance.sdk.openadsdk.api.interstitial.PAGInterstitialAdLoadCallback
import com.bytedance.sdk.openadsdk.api.interstitial.PAGInterstitialRequest
import com.bytedance.sdk.openadsdk.api.model.PAGErrorModel
import com.bytedance.sdk.openadsdk.api.open.PAGAppOpenAd
import com.bytedance.sdk.openadsdk.api.open.PAGAppOpenAdInteractionCallback
import com.bytedance.sdk.openadsdk.api.open.PAGAppOpenAdLoadCallback
import com.bytedance.sdk.openadsdk.api.open.PAGAppOpenRequest
import com.bytedance.sdk.openadsdk.api.reward.PAGRewardItem
import com.bytedance.sdk.openadsdk.api.reward.PAGRewardedAd
import com.bytedance.sdk.openadsdk.api.reward.PAGRewardedAdInteractionCallback
import com.bytedance.sdk.openadsdk.api.reward.PAGRewardedAdLoadCallback
import com.bytedance.sdk.openadsdk.api.reward.PAGRewardedRequest
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdValue
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.appopen.AppOpenAd
import com.google.android.gms.ads.appopen.AppOpenAd.AppOpenAdLoadCallback
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.rewarded.RewardItem
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.sphere.shortvideos.baseui.GenericActivity
import com.sphere.shortvideos.helper.RevenueHelper
import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.helper.risk.RiskHelper
import com.sphere.shortvideos.helper.withdraw.WithdrawalActionHelper
import com.sphere.shortvideos.isDebugMode
import com.sphere.shortvideos.logError
import com.sphere.shortvideos.mApp
import com.sphere.shortvideos.notification.NotificationHelper
import com.thinkup.core.api.TUAdInfo
import com.thinkup.splashad.api.TUSplashAdEZListener
import com.thinkup.splashad.api.TUSplashAdExtraInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

abstract class BaseController(val position: AdPosition, val adBean: AdItemBean) : IAdController {

    var loadedTimeMills = System.currentTimeMillis()
    private var requestStartedAtMills = 0L
    var cachedBidEcpm: Double = 0.0
        protected set

    open val bidEcpm: Double get() = cachedBidEcpm

    fun isAdExpired() =
        if (0 == adBean.timeout) false else (System.currentTimeMillis() - loadedTimeMills) >= (adBean.timeout * 1000L)

    fun adLogger(text: String?) {
        logError("${position.aliasName}: ${adBean.format.aliasName}, ${adBean.adId}, $text")
    }

    fun onAdDismissed(activity: GenericActivity, dismissed: () -> Unit) {
        activity.lifecycleScope.launch(Dispatchers.Main) {
            while (!activity.getActivityState()) delay(200)
            dismissed()
            delay(1000)
            if (activity.getActivityState()) {
                WithdrawalActionHelper.checkIsAllowInDismissAd(activity)
            }
        }
    }

    fun showAdEvent(ad: Any) {
        AdUtils.adShow()
        WithdrawalActionHelper.addShowAdNum()
        when (adBean.format) {
            AppOpenFormat -> {

            }

            InterstitialFormat -> {

            }

            RewardFormat -> {
                RiskHelper.showRvEvent()
            }
        }
    }

    fun adLoadFiledEvent(reason: String) {
        localEvent("ad_return_fail",
            hashMapOf("ad_code_id" to adBean.adId,
                "ad_format" to adBean.format.aliasName,
                "ad_platform" to adBean.source,
                "reason" to reason,
                "ad_sense" to position.adSense))
    }

    fun adShowFiledEvent(reason: String, detail: String? = null) {
        localEvent("ad_impression_fail",
            hashMapOf(
                "ad_code_id" to adBean.adId,
                "ad_format" to adBean.format.aliasName,
                "ad_platform" to adBean.source,
                "reason" to reason,
                "detail" to detail,
                "ad_sense" to position.adSense,
                "ad_pos_id" to position.aliasName,
            ))
    }

    fun requestDurationMs(): Long {
        return if (requestStartedAtMills > 0L) {
            (System.currentTimeMillis() - requestStartedAtMills).coerceAtLeast(0L)
        } else {
            0L
        }
    }

    var onUserEarnedReward: (() -> Unit)? = null

    protected fun postAdReqEvent() {
        requestStartedAtMills = System.currentTimeMillis()
        localEvent("ad_request",
            hashMapOf("ad_code_id" to adBean.adId,
                "ad_format" to adBean.format.aliasName,
                "ad_platform" to adBean.source,
                "ad_sense" to position.adSense))
    }
}

class AdmobFullAd(position: AdPosition, adBean: AdItemBean) : BaseController(position, adBean) {

    var fullAd: Any? = null

    override fun preload(onLoaded: (Boolean) -> Unit) {
        adLogger("begin loading")
        postAdReqEvent()
        when (adBean.format) {
            AppOpenFormat -> {
                AppOpenAd.load(mApp, adBean.adId, AdRequest.Builder().build(), object : AppOpenAdLoadCallback() {
                    override fun onAdLoaded(ad: AppOpenAd) {
                        adLogger("onAdLoad success")
                        loadedTimeMills = System.currentTimeMillis()
                        fullAd = ad
                        onLoaded(true)
                    }

                    override fun onAdFailedToLoad(adError: LoadAdError) {
                        adLogger("onAdLoadFailed:${adError.message}")
                        adLoadFiledEvent(adError.message)
                        onLoaded(false)
                    }
                })
            }

            InterstitialFormat -> {
                InterstitialAd.load(mApp,
                    adBean.adId,
                    AdRequest.Builder().build(),
                    object : InterstitialAdLoadCallback() {
                        override fun onAdLoaded(ad: InterstitialAd) {
                            adLogger("onAdLoad success")
                            loadedTimeMills = System.currentTimeMillis()
                            fullAd = ad
                            onLoaded(true)
                        }

                        override fun onAdFailedToLoad(adError: LoadAdError) {
                            adLogger("onAdLoadFailed:${adError.message}")
                            adLoadFiledEvent(adError.message)
                            onLoaded(false)
                        }
                    })
            }

            RewardFormat -> {
                RewardedAd.load(mApp, adBean.adId, AdRequest.Builder().build(), object : RewardedAdLoadCallback() {
                    override fun onAdLoaded(ad: RewardedAd) {
                        adLogger("onAdLoad success")
                        loadedTimeMills = System.currentTimeMillis()
                        fullAd = ad
                        onLoaded(true)
                    }

                    override fun onAdFailedToLoad(adError: LoadAdError) {
                        adLogger("onAdLoadFailed:${adError.message}")
                        adLoadFiledEvent(adError.message)
                        onLoaded(false)
                    }
                })
            }
        }
    }

    override fun showFullScreenAd(activity: GenericActivity, onDismissed: () -> Unit, onAdShowed: () -> Unit) {
        val ad = fullAd
        if (null == ad) {
            onAdDismissed(activity, onDismissed)
            adShowFiledEvent("notready")
            return
        }
        when (ad) {
            is AppOpenAd -> {
                val callback = object : FullScreenContentCallback() {
                    override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                        onAdDismissed(activity, onDismissed)
                        adShowFiledEvent("show_failed", adError.message)
                    }

                    override fun onAdShowedFullScreenContent() {
                        onAdShowed()
                        showAdEvent(ad)
                    }

                    override fun onAdDismissedFullScreenContent() = onAdDismissed(activity, onDismissed)

                    override fun onAdClicked() {
                        NotificationHelper.onAdClick()
                    }
                }
                ad.fullScreenContentCallback = callback
                ad.setOnPaidEventListener { value: AdValue ->
                    RevenueHelper.onAdmobRevenueCallback(value, adBean, position, ad.responseInfo)
                }
                ad.setImmersiveMode(true)
                ad.show(activity)
            }

            is InterstitialAd -> {
                val callback = object : FullScreenContentCallback() {
                    override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                        onAdDismissed(activity, onDismissed)
                        adShowFiledEvent("show_failed", adError.message)
                    }

                    override fun onAdShowedFullScreenContent() {
                        onAdShowed()
                        showAdEvent(ad)
                    }

                    override fun onAdDismissedFullScreenContent() = onAdDismissed(activity, onDismissed)

                    override fun onAdClicked() {
                        NotificationHelper.onAdClick()
                    }
                }
                ad.fullScreenContentCallback = callback
                ad.setOnPaidEventListener { value: AdValue ->
                    RevenueHelper.onAdmobRevenueCallback(value, adBean, position, ad.responseInfo)
                }
                ad.setImmersiveMode(true)
                ad.show(activity)
            }

            is RewardedAd -> {
                val callback = object : FullScreenContentCallback() {
                    override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                        onAdDismissed(activity, onDismissed)
                        adShowFiledEvent("show_failed", adError.message)
                    }

                    override fun onAdShowedFullScreenContent() {
                        onAdShowed()
                        showAdEvent(ad)
                    }

                    override fun onAdDismissedFullScreenContent() = onAdDismissed(activity, onDismissed)

                    override fun onAdClicked() {
                        NotificationHelper.onAdClick()
                    }
                }
                ad.fullScreenContentCallback = callback
                ad.setOnPaidEventListener { value: AdValue ->
                    RevenueHelper.onAdmobRevenueCallback(value, adBean, position, ad.responseInfo)
                }
                ad.setImmersiveMode(true)
                ad.show(activity) { _: RewardItem -> // reward callback handled by caller if needed
                    onUserEarnedReward?.invoke()
                }
            }

            else -> {
                onAdDismissed(activity, onDismissed)
                adShowFiledEvent("notready")
            }
        }
    }

    override fun destroyAd() = Unit

}

class ToponFullAd(position: AdPosition, adBean: AdItemBean) : BaseController(position, adBean) {

    private var fullAd: Any? = null
    override val bidEcpm: Double
        get() {
            if (cachedBidEcpm > 0.0) return cachedBidEcpm
            val current = when (val ad = fullAd) {
                is com.thinkup.splashad.api.TUSplashAd -> fetchToponBidEcpm(ad.checkAdStatus()?.tuTopAdInfo)
                is com.thinkup.interstitial.api.TUInterstitial -> fetchToponBidEcpm(ad.checkAdStatus()?.tuTopAdInfo)
                is com.thinkup.rewardvideo.api.TURewardVideoAd -> fetchToponBidEcpm(ad.checkAdStatus()?.tuTopAdInfo)
                else -> 0.0
            }
            if (current > 0.0) cachedBidEcpm = current
            return cachedBidEcpm
        }

    override fun preload(onLoaded: (Boolean) -> Unit) {
        adLogger("begin loading topon")
        postAdReqEvent()

        when (adBean.format) {
            AppOpenFormat -> { // TopOn 开屏广告加载 - TUSplashAd
                fullAd = com.thinkup.splashad.api.TUSplashAd(mApp, adBean.adId, object : TUSplashAdEZListener() {
                    override fun onAdLoaded() {
                        adLogger("topon splash onAdLoad success")
                        loadedTimeMills = System.currentTimeMillis()
                        (fullAd as? com.thinkup.splashad.api.TUSplashAd)?.let {
                            cachedBidEcpm = fetchToponBidEcpm(it.checkAdStatus()?.tuTopAdInfo)
                            logError("Ad cp--> ecpm-->${position.adSense}- Topon AppOpenFormat  $cachedBidEcpm")
                        }
                        onLoaded(true)
                    }

                    override fun onNoAdError(p0: com.thinkup.core.api.AdError?) {
                        adLogger("topon splash onAdLoadFailed: $p0")
                        adLoadFiledEvent("${p0?.code}-${p0?.desc}")
                        onLoaded(false)
                    }

                    override fun onAdShow(p0: TUAdInfo?) {}

                    override fun onAdClick(p0: TUAdInfo?) {}

                    override fun onAdDismiss(p0: TUAdInfo?, p1: TUSplashAdExtraInfo?) {}

                }).apply {
                    loadAd()
                }
            }

            InterstitialFormat -> { // TopOn 插屏广告加载 - TUInterstitial
                val interstitialAd = com.thinkup.interstitial.api.TUInterstitial(mApp, adBean.adId)
                interstitialAd.setAdListener(object : com.thinkup.interstitial.api.TUInterstitialListener {
                    override fun onInterstitialAdLoaded() {
                        adLogger("topon interstitial onAdLoad success")
                        loadedTimeMills = System.currentTimeMillis()
                        fullAd = interstitialAd
                        cachedBidEcpm = fetchToponBidEcpm(interstitialAd.checkAdStatus()?.tuTopAdInfo)
                        logError("Ad cp--> ecpm-->${position.adSense}- TopOn InterstitialFormat $cachedBidEcpm")
                        onLoaded(true)
                    }

                    override fun onInterstitialAdLoadFail(p0: com.thinkup.core.api.AdError?) {
                        adLogger("topon interstitial onAdLoadFailed: $p0")
                        adLoadFiledEvent("${p0?.code}-${p0?.desc}")
                        onLoaded(false)
                    }

                    override fun onInterstitialAdClicked(p0: TUAdInfo?) {}

                    override fun onInterstitialAdShow(p0: TUAdInfo?) {}

                    override fun onInterstitialAdClose(p0: TUAdInfo?) {
                    }

                    override fun onInterstitialAdVideoStart(p0: TUAdInfo?) {
                    }

                    override fun onInterstitialAdVideoEnd(p0: TUAdInfo?) {
                    }

                    override fun onInterstitialAdVideoError(p0: com.thinkup.core.api.AdError?) {
                    }
                })
                interstitialAd.load()
            }

            RewardFormat -> { // TopOn 激励视频广告加载 - TURewardVideoAd
                val rewardVideoAd = com.thinkup.rewardvideo.api.TURewardVideoAd(mApp, adBean.adId)
                rewardVideoAd.setAdListener(object : com.thinkup.rewardvideo.api.TURewardVideoListener {
                    override fun onRewardedVideoAdLoaded() {
                        adLogger("topon reward video onAdLoad success")
                        loadedTimeMills = System.currentTimeMillis()
                        fullAd = rewardVideoAd
                        cachedBidEcpm = fetchToponBidEcpm(rewardVideoAd.checkAdStatus()?.tuTopAdInfo)
                        logError("Ad cp--> ecpm--> ${position.adSense}- TopOn RewardFormat $cachedBidEcpm")
                        onLoaded(true)
                    }

                    override fun onRewardedVideoAdFailed(p0: com.thinkup.core.api.AdError?) {
                        adLogger("topon reward onAdLoadFailed: $p0")
                        adLoadFiledEvent("${p0?.code}-${p0?.desc}")
                        onLoaded(false)
                    }

                    override fun onRewardedVideoAdPlayStart(p0: TUAdInfo?) = Unit

                    override fun onRewardedVideoAdPlayEnd(p0: TUAdInfo?) = Unit

                    override fun onRewardedVideoAdPlayFailed(p0: com.thinkup.core.api.AdError?, p1: TUAdInfo?) = Unit

                    override fun onRewardedVideoAdClosed(p0: TUAdInfo?) = Unit

                    override fun onRewardedVideoAdPlayClicked(p0: TUAdInfo?) = Unit

                    override fun onReward(p0: TUAdInfo?) = Unit
                })
                rewardVideoAd.load()
            }
        }
    }

    override fun showFullScreenAd(activity: GenericActivity, onDismissed: () -> Unit, onAdShowed: () -> Unit) {
        val ad = fullAd
        if (null == ad) {
            onAdDismissed(activity, onDismissed)
            adShowFiledEvent("notready")
            return
        }
        when (ad) {
            is com.thinkup.splashad.api.TUSplashAd -> {
                ad.setAdListener(object : TUSplashAdEZListener() {
                    override fun onAdLoaded() {}
                    override fun onNoAdError(p0: com.thinkup.core.api.AdError?) {
                        onAdDismissed(activity, onDismissed)
                        adShowFiledEvent("show_failed", "${p0?.code}-${p0?.desc}")
                    }

                    override fun onAdShow(p0: TUAdInfo?) {
                        onAdShowed()
                        showAdEvent(ad) // TopOn 广告价值上报
                        p0?.let {
                            RevenueHelper.onToponRevenueCallback(p0, adBean, position)
                        }
                    }

                    override fun onAdClick(p0: TUAdInfo?) {
                        NotificationHelper.onAdClick()
                    }
                    override fun onAdDismiss(p0: TUAdInfo?, p1: TUSplashAdExtraInfo?) {
                        onAdDismissed(activity, onDismissed)
                    }
                })
                val viewGroup = activity.window.decorView as? android.view.ViewGroup
                    ?: activity.findViewById<android.view.ViewGroup>(android.R.id.content)
                ad.show(activity, viewGroup)
            }

            is com.thinkup.interstitial.api.TUInterstitial -> {
                ad.setAdListener(object : com.thinkup.interstitial.api.TUInterstitialListener {
                    override fun onInterstitialAdLoaded() {}
                    override fun onInterstitialAdLoadFail(p0: com.thinkup.core.api.AdError?) {}

                    override fun onInterstitialAdShow(p0: TUAdInfo?) {
                        onAdShowed()
                        showAdEvent(ad) // TopOn 广告价值上报
                        p0?.let {
                            RevenueHelper.onToponRevenueCallback(p0, adBean, position)
                        }
                    }

                    override fun onInterstitialAdClicked(p0: TUAdInfo?) {
                        NotificationHelper.onAdClick()
                    }

                    override fun onInterstitialAdClose(p0: TUAdInfo?) {
                        onAdDismissed(activity, onDismissed)
                    }

                    override fun onInterstitialAdVideoStart(p0: TUAdInfo?) {}
                    override fun onInterstitialAdVideoEnd(p0: TUAdInfo?) {}
                    override fun onInterstitialAdVideoError(p0: com.thinkup.core.api.AdError?) {
                        onAdDismissed(activity, onDismissed)
                        adShowFiledEvent("show_failed", "${p0?.code}-${p0?.desc}")
                    }
                })
                ad.show(activity)
            }

            is com.thinkup.rewardvideo.api.TURewardVideoAd -> {
                ad.setAdListener(object : com.thinkup.rewardvideo.api.TURewardVideoListener {
                    override fun onRewardedVideoAdLoaded() {}
                    override fun onRewardedVideoAdFailed(p0: com.thinkup.core.api.AdError?) {}

                    override fun onRewardedVideoAdPlayStart(p0: TUAdInfo?) {
                        onAdShowed()
                        showAdEvent(ad) // TopOn 广告价值上报
                        p0?.let {
                            RevenueHelper.onToponRevenueCallback(p0, adBean, position)
                        }
                    }

                    override fun onRewardedVideoAdPlayEnd(p0: TUAdInfo?) {}

                    override fun onRewardedVideoAdPlayFailed(p0: com.thinkup.core.api.AdError?, p1: TUAdInfo?) {
                        onAdDismissed(activity, onDismissed)
                        adShowFiledEvent("show_failed", "${p0?.code}-${p0?.desc}")
                    }

                    override fun onRewardedVideoAdClosed(p0: TUAdInfo?) {
                        onAdDismissed(activity, onDismissed)
                    }

                    override fun onRewardedVideoAdPlayClicked(p0: TUAdInfo?) {
                        NotificationHelper.onAdClick()
                    }

                    override fun onReward(p0: TUAdInfo?) {
                        onUserEarnedReward?.invoke()
                    }
                })
                ad.show(activity)
                destroyAd()
            }

            else -> {
                onAdDismissed(activity, onDismissed)
                adShowFiledEvent("notready")
            }
        }
    }

    override fun destroyAd() {
        fullAd = null
    }

    private fun fetchToponBidEcpm(adInfo: TUAdInfo?): Double {
        if (adInfo == null) return 0.0
        return runCatching { adInfo.publisherRevenue }.getOrNull() ?: runCatching { adInfo.ecpm / 1000.0 }.getOrNull()
        ?: 0.0
    }
}

class MaxFullAd(position: AdPosition, adBean: AdItemBean) : BaseController(position, adBean) {
    private val mScopeMain by lazy { CoroutineScope(Dispatchers.Main) }
    private var mJob: Job? = null
    private var fullAd: Any? = null

    override fun preload(onLoaded: (Boolean) -> Unit) {
        adLogger("begin loading max")
        postAdReqEvent()
        when (adBean.format) {
            AppOpenFormat -> { // MAX AppOpen 广告加载
                onLoaded(false) //                val appOpenAd = com.applovin.mediation.ads.MaxAppOpenAd(adBean.adId)
                //                appOpenAd.setListener(object : com.applovin.mediation.MaxAdListener {
                //                    override fun onAdLoaded(maxAd: com.applovin.mediation.MaxAd) {
                //                        adLogger("max appopen onAdLoad success")
                //                        loadedTimeMills = System.currentTimeMillis()
                //                        fullAd = appOpenAd
                //                        onLoaded(true)
                //                    }
                //
                //                    override fun onAdLoadFailed(adUnitId: String, error: com.applovin.mediation.MaxError) {
                //                        adLogger("max appopen onAdLoadFailed: ${error.message}")
                //                        adLoadFiledEvent(error.message)
                //                        onLoaded(false)
                //                    }
                //
                //                    override fun onAdDisplayed(maxAd: com.applovin.mediation.MaxAd) {}
                //                    override fun onAdHidden(maxAd: com.applovin.mediation.MaxAd) {}
                //                    override fun onAdClicked(maxAd: com.applovin.mediation.MaxAd) {}
                //                    override fun onAdDisplayFailed(p0: MaxAd, p1: MaxError) {
                //                    }
                //
                //                })
                //                appOpenAd.loadAd()
            }

            InterstitialFormat -> { // MAX 插屏广告加载
                onLoaded(false) //                mJob?.cancel()
                //                mJob = mScopeMain.launch {
                //                    delay(60000)
                //                    adLoadFiledEvent("max_load_timeout")
                //                    onLoaded(false)
                //                }
                //                val interstitialAd = com.applovin.mediation.ads.MaxInterstitialAd(adBean.adId)
                //                interstitialAd.setListener(object : com.applovin.mediation.MaxAdListener {
                //                    override fun onAdLoaded(maxAd: com.applovin.mediation.MaxAd) {
                //                        adLogger("max interstitial onAdLoad success")
                //                        loadedTimeMills = System.currentTimeMillis()
                //                        fullAd = interstitialAd
                //                        mJob?.cancel()
                //                        onLoaded(true)
                //                    }
                //
                //                    override fun onAdDisplayed(maxAd: com.applovin.mediation.MaxAd) {}
                //                    override fun onAdHidden(maxAd: com.applovin.mediation.MaxAd) {}
                //                    override fun onAdClicked(maxAd: com.applovin.mediation.MaxAd) {}
                //                    override fun onAdLoadFailed(adUnitId: String, error: com.applovin.mediation.MaxError) {
                //                        adLogger("max interstitial onAdLoadFailed: ${error.message}")
                //                        adLoadFiledEvent(error.message)
                //                        mJob?.cancel()
                //                        onLoaded(false)
                //                    }
                //
                //                    override fun onAdDisplayFailed(p0: MaxAd, p1: MaxError) {
                //                    }
                //
                //                })
                //                interstitialAd.loadAd()
            }

            RewardFormat -> { // MAX 激励广告加载
                onLoaded(false) //                mJob?.cancel()
                //                mJob = mScopeMain.launch {
                //                    delay(60000)
                //                    adLoadFiledEvent("max_load_timeout")
                //                    onLoaded(false)
                //                }
                //                val rewardedAd = com.applovin.mediation.ads.MaxRewardedAd.getInstance(adBean.adId)
                //                rewardedAd.setListener(object : com.applovin.mediation.MaxRewardedAdListener {
                //                    override fun onAdLoaded(maxAd: com.applovin.mediation.MaxAd) {
                //                        adLogger("max rewarded onAdLoad success")
                //                        loadedTimeMills = System.currentTimeMillis()
                //                        fullAd = rewardedAd
                //                        mJob?.cancel()
                //                        onLoaded(true)
                //                    }
                //
                //                    override fun onAdDisplayed(maxAd: com.applovin.mediation.MaxAd) {}
                //                    override fun onAdHidden(maxAd: com.applovin.mediation.MaxAd) {}
                //                    override fun onAdClicked(maxAd: com.applovin.mediation.MaxAd) {}
                //                    override fun onAdLoadFailed(adUnitId: String, error: com.applovin.mediation.MaxError) {
                //                        adLogger("max rewarded onAdLoadFailed: ${error.message}")
                //                        adLoadFiledEvent(error.message)
                //                        mJob?.cancel()
                //                        onLoaded(false)
                //                    }
                //
                //                    override fun onAdDisplayFailed(p0: MaxAd, p1: MaxError) {}
                //                    override fun onUserRewarded(maxAd: MaxAd, reward: com.applovin.mediation.MaxReward) {}
                //                })
                //                rewardedAd.loadAd()
            }
        }
    }

    override fun showFullScreenAd(activity: GenericActivity, onDismissed: () -> Unit, onAdShowed: () -> Unit) {
        val ad = fullAd
        if (null == ad) {
            onAdDismissed(activity, onDismissed)
            adShowFiledEvent("notready")
            return
        }
        when (ad) { //            is com.applovin.mediation.ads.MaxAppOpenAd -> {
            //                val listener = object : com.applovin.mediation.MaxAdListener {
            //                    override fun onAdLoaded(maxAd: com.applovin.mediation.MaxAd) {}
            //                    override fun onAdDisplayed(maxAd: com.applovin.mediation.MaxAd) {
            //                        onAdShowed()
            //                        showAdEvent(ad) // MAX 广告价值上报
            //                        RevenueHelper.onMaxRevenueCallback(maxAd, adBean, position)
            //                    }
            //
            //                    override fun onAdHidden(maxAd: com.applovin.mediation.MaxAd) {
            //                        onAdDismissed(activity, onDismissed)
            //                    }
            //
            //                    override fun onAdClicked(maxAd: com.applovin.mediation.MaxAd) {}
            //                    override fun onAdLoadFailed(adUnitId: String, error: com.applovin.mediation.MaxError) {}
            //                    override fun onAdDisplayFailed(p0: MaxAd, p1: MaxError) {
            //                        onAdDismissed(activity, onDismissed)
            //                        adShowFiledEvent(p1.message)
            //                    }
            //                }
            //                ad.setListener(listener)
            //                ad.showAd()
            //            }
            //
            //            is com.applovin.mediation.ads.MaxInterstitialAd -> {
            //                val listener = object : com.applovin.mediation.MaxAdListener {
            //                    override fun onAdLoaded(maxAd: MaxAd) {}
            //                    override fun onAdDisplayed(maxAd: MaxAd) {
            //                        onAdShowed()
            //                        showAdEvent(ad) // MAX 广告价值上报
            //                        RevenueHelper.onMaxRevenueCallback(maxAd, adBean, position)
            //                    }
            //
            //                    override fun onAdHidden(maxAd: com.applovin.mediation.MaxAd) {
            //                        onAdDismissed(activity, onDismissed)
            //                    }
            //
            //                    override fun onAdClicked(maxAd: com.applovin.mediation.MaxAd) {}
            //                    override fun onAdLoadFailed(adUnitId: String, error: com.applovin.mediation.MaxError) {}
            //                    override fun onAdDisplayFailed(p0: MaxAd, error: MaxError) {
            //                        onAdDismissed(activity, onDismissed)
            //                        adShowFiledEvent(error.message)
            //                    }
            //                }
            //                ad.setListener(listener)
            //                ad.showAd(activity)
            //            }
            //
            //            is com.applovin.mediation.ads.MaxRewardedAd -> {
            //                val listener = object : com.applovin.mediation.MaxRewardedAdListener {
            //                    override fun onAdLoaded(maxAd: com.applovin.mediation.MaxAd) {
            //                        logError("max reward 11 onAdLoaded-->")
            //                    }
            //
            //                    override fun onAdDisplayed(maxAd: com.applovin.mediation.MaxAd) {
            //                        onAdShowed()
            //                        showAdEvent(ad) // MAX 广告价值上报
            //                        RevenueHelper.onMaxRevenueCallback(maxAd, adBean, position)
            //                    }
            //
            //                    override fun onAdHidden(maxAd: MaxAd) {
            //                        onAdDismissed(activity, onDismissed)
            //                    }
            //
            //                    override fun onAdClicked(maxAd: MaxAd) {}
            //                    override fun onAdLoadFailed(adUnitId: String, error: MaxError) {
            //                        logError("max reward onAdLoadFailed-->${error.message}")
            //                    }
            //
            //                    override fun onAdDisplayFailed(adUnitId: MaxAd, error: MaxError) {
            //                        onAdDismissed(activity, onDismissed)
            //                        adShowFiledEvent(error.message)
            //                    }
            //
            //                    override fun onUserRewarded(maxAd: com.applovin.mediation.MaxAd,
            //                                                reward: com.applovin.mediation.MaxReward) {
            //                        logError("onUserRewarded-->")
            //                        onUserEarnedReward?.invoke()
            //                    }
            //                }
            //                ad.setListener(listener)
            //                ad.showAd(activity)
            //            }

            else -> onAdDismissed(activity, onDismissed)
        }
    }

    override fun destroyAd() {
        fullAd = null
    }
}

class PangleFullAd(position: AdPosition, adBean: AdItemBean) : BaseController(position, adBean) {
    private var fullAd: Any? = null
    override val bidEcpm: Double
        get() {
            if (cachedBidEcpm > 0.0) return cachedBidEcpm
            val current = fetchPangleBidEcpm(fullAd)
            if (current > 0.0) cachedBidEcpm = current
            return cachedBidEcpm
        }

    override fun preload(onLoaded: (Boolean) -> Unit) {
        adLogger("begin loading pangle")
        postAdReqEvent()
        when (adBean.format) {
            AppOpenFormat -> {
                val request = PAGAppOpenRequest(mApp)
                PAGAppOpenAd.loadAd(adBean.adId, request, object : PAGAppOpenAdLoadCallback {
                    override fun onError(pagErrorModel: PAGErrorModel) {
                        handleLoadFailed(pagErrorModel, onLoaded)
                    }

                    override fun onAdLoaded(ad: PAGAppOpenAd) {
                        val ecpm = fetchPangleBidEcpm(ad)
                        logError("Ad cp--> ecpm--> pangle ${position.adSense}- AppOpenFormat-->$ecpm ")
                        cachedBidEcpm = ecpm
                        handleLoaded(ad, onLoaded)
                    }
                })
            }

            InterstitialFormat -> {
                PAGInterstitialAd.loadAd(adBean.adId,
                    PAGInterstitialRequest(mApp),
                    object : PAGInterstitialAdLoadCallback {
                        override fun onError(pagErrorModel: PAGErrorModel) {
                            handleLoadFailed(pagErrorModel, onLoaded)
                        }

                        override fun onAdLoaded(ad: PAGInterstitialAd) {
                            val ecpm = fetchPangleBidEcpm(ad)
                            logError("Ad cp--> ecpm-->pangle ${position.adSense}-InterstitialFormat-->$ecpm --adid==>${adBean.adId} ")
                            cachedBidEcpm = ecpm
                            handleLoaded(ad, onLoaded)
                        }
                    })
            }

            RewardFormat -> {
                PAGRewardedAd.loadAd(adBean.adId, PAGRewardedRequest(mApp), object : PAGRewardedAdLoadCallback {
                    override fun onError(pagErrorModel: PAGErrorModel) {
                        handleLoadFailed(pagErrorModel, onLoaded)
                    }

                    override fun onAdLoaded(ad: PAGRewardedAd) {
                        val ecpm = fetchPangleBidEcpm(ad)
                        logError("Ad cp--> ecpm--> pangle ${position.adSense}- PAGRewardedAd-->$ecpm")
                        cachedBidEcpm = ecpm
                        handleLoaded(ad, onLoaded)
                    }
                })
            }
        }
    }

    override fun showFullScreenAd(activity: GenericActivity, onDismissed: () -> Unit, onAdShowed: () -> Unit) {
        val ad = fullAd
        if (ad == null) {
            onAdDismissed(activity, onDismissed)
            adShowFiledEvent("notready")
            return
        }
        when (ad) {
            is PAGAppOpenAd -> {
                if (!ad.isReady) {
                    onAdDismissed(activity, onDismissed)
                    adShowFiledEvent("notready")
                    return
                }
                ad.setAdInteractionCallback(object : PAGAppOpenAdInteractionCallback() {
                    override fun onAdClicked() {
                        NotificationHelper.onAdClick()
                    }

                    override fun onAdShowed() {
                        onAdShowed()
                        showAdEvent(ad)
                    }

                    override fun onAdDismissed() {
                        onAdDismissed(activity, onDismissed)
                    }

                    override fun onAdShowFailed(pagErrorModel: PAGErrorModel) {
                        onAdDismissed(activity, onDismissed)
                        adShowFiledEvent("show_failed",
                            "${pagErrorModel.errorCode}-${pagErrorModel.errorMessage}")
                    }

                    override fun onAdReturnRevenue(ecpmInfo: com.bytedance.sdk.openadsdk.api.model.PAGAdEcpmInfo) {
                        RevenueHelper.onPangleRevenueCallback(ecpmInfo, adBean, position)
                    }
                })
                ad.show(activity)
            }

            is PAGInterstitialAd -> {
                if (!ad.isReady) {
                    onAdDismissed(activity, onDismissed)
                    adShowFiledEvent("notready")
                    return
                }
                ad.setAdInteractionCallback(object : PAGInterstitialAdInteractionCallback() {
                    override fun onAdClicked() {
                        NotificationHelper.onAdClick()
                    }

                    override fun onAdShowed() {
                        onAdShowed()
                        showAdEvent(ad)
                    }

                    override fun onAdDismissed() {
                        onAdDismissed(activity, onDismissed)
                    }

                    override fun onAdShowFailed(pagErrorModel: PAGErrorModel) {
                        onAdDismissed(activity, onDismissed)
                        adShowFiledEvent("show_failed",
                            "${pagErrorModel.errorCode}-${pagErrorModel.errorMessage}")
                    }

                    override fun onAdReturnRevenue(ecpmInfo: com.bytedance.sdk.openadsdk.api.model.PAGAdEcpmInfo) {
                        RevenueHelper.onPangleRevenueCallback(ecpmInfo, adBean, position)
                    }
                })
                ad.show(activity)
            }

            is PAGRewardedAd -> {
                if (!ad.isReady) {
                    onAdDismissed(activity, onDismissed)
                    adShowFiledEvent("notready")
                    return
                }
                ad.setAdInteractionCallback(object : PAGRewardedAdInteractionCallback() {
                    override fun onAdClicked() {
                        NotificationHelper.onAdClick()
                    }

                    override fun onAdShowed() {
                        onAdShowed()
                        showAdEvent(ad)
                    }

                    override fun onAdDismissed() {
                        onAdDismissed(activity, onDismissed)
                    }

                    override fun onUserEarnedReward(rewardItem: PAGRewardItem) {
                        onUserEarnedReward?.invoke()
                    }

                    override fun onUserEarnedRewardFail(pagErrorModel: PAGErrorModel) {
                        adLogger("pangle reward failed: ${pagErrorModel.errorCode}-${pagErrorModel.errorMessage}")
                    }

                    override fun onAdShowFailed(pagErrorModel: PAGErrorModel) {
                        onAdDismissed(activity, onDismissed)
                        adShowFiledEvent("show_failed",
                            "${pagErrorModel.errorCode}-${pagErrorModel.errorMessage}")
                    }

                    override fun onAdReturnRevenue(ecpmInfo: com.bytedance.sdk.openadsdk.api.model.PAGAdEcpmInfo) {
                        RevenueHelper.onPangleRevenueCallback(ecpmInfo, adBean, position)
                    }
                })
                ad.show(activity)
            }

            else -> {
                onAdDismissed(activity, onDismissed)
                adShowFiledEvent("notready")
            }
        }
    }

    override fun destroyAd() {
        fullAd = null
    }

    private fun handleLoaded(ad: Any, onLoaded: (Boolean) -> Unit) {
        adLogger("pangle onAdLoad success")
        loadedTimeMills = System.currentTimeMillis()
        fullAd = ad
        onLoaded(true)
    }

    private fun handleLoadFailed(error: PAGErrorModel, onLoaded: (Boolean) -> Unit) {
        val reason = "${error.errorCode}-${error.errorMessage}"
        adLogger("pangle onAdLoadFailed: $reason")
        adLoadFiledEvent(reason)
        onLoaded(false)
    }

    private fun fetchPangleBidEcpm(ad: Any?): Double {
        return when (ad) {
            is PAGAppOpenAd -> {
                logError("winEcpm==>${ad.pagRevenueInfo?.winEcpm?.revenue} --=>${ad.pagRevenueInfo?.winEcpm?.cpm} --${ad.pagRevenueInfo?.winEcpm?.adnName}")
                ad.pagRevenueInfo?.winEcpm?.revenue?.toDoubleOrNull()
                    ?: ad.pagRevenueInfo?.winEcpm?.cpm?.toDoubleOrNull()?.div(1000.0)
                    ?: 0.0
            }

            is PAGInterstitialAd -> {
                logError("winEcpm==>${ad.pagRevenueInfo?.winEcpm?.revenue} --=>${ad.pagRevenueInfo?.winEcpm?.cpm} --${ad.pagRevenueInfo?.winEcpm?.adnName}")
                ad.pagRevenueInfo?.winEcpm?.revenue?.toDoubleOrNull()
                    ?: ad.pagRevenueInfo?.winEcpm?.cpm?.toDoubleOrNull()?.div(1000.0)
                    ?: 0.0
            }

            is PAGRewardedAd -> {
                logError("winEcpm==>${ad.pagRevenueInfo?.winEcpm?.revenue} --=>${ad.pagRevenueInfo?.winEcpm?.cpm}")
                ad.pagRevenueInfo?.winEcpm?.revenue?.toDoubleOrNull()
                    ?: ad.pagRevenueInfo?.winEcpm?.cpm?.toDoubleOrNull()?.div(1000.0)
                    ?: 0.0
            }
            else -> 0.0
        }
    }
}
