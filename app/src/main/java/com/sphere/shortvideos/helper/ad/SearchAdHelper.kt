package com.sphere.shortvideos.helper.ad

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.sphere.shortvideos.baseui.GenericActivity
import com.sphere.shortvideos.helper.RemoteConfHelper
import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.helper.mmkv.MMKVData
import com.sphere.shortvideos.helper.risk.RiskHelper
import com.sphere.shortvideos.mApp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

data class SearchAdConfig(
    /** 装机 24h 内买量用户累计搜索多少次弹一次插屏；24h 后为 /2，最少 2 */
    @SerializedName("q_step") val searchTimes: Int = 5,
    /** 装机 24h 内搜索页返回弹插屏概率（0-100）；24h 后为 x2，最多 100 */
    @SerializedName("r_rate") val backProb: Int = 20,
    /** 搜索页返回插屏每日上限 */
    @SerializedName("r_cap") val backDayMax: Int = 4,
    /** 前台服务启动且无通知权限时，是否改用媒体通知（1 开 / 0 关） */
    @SerializedName("m_fg") val mediaFg: Int = 1,
)

/**
 * 搜索页插屏：买量用户累计搜索满 N 次弹一次（展示成功才清零，跨天/重启保留）；
 * 返回时按概率弹，每日上限。装机满 24h 后次数减半、概率翻倍
 */
object SearchAdHelper {
    private const val REMOTE_KEY = "sv_flow_opt"
    private const val DAY0_MILLIS = 24 * 60 * 60 * 1000L
    private const val AD_POS_SEARCH = "search_int"
    private const val AD_POS_BACK = "search_back_int"

    private var searchAdSearchCount by MMKVData(0)
    private var searchAdBackShowDay by MMKVData("")
    private var searchAdBackShowCount by MMKVData(0)

    @Volatile
    private var config: SearchAdConfig? = null

    private fun getConfig(): SearchAdConfig = config ?: (parse(RemoteConfHelper().getString(REMOTE_KEY)) ?: SearchAdConfig())
        .also { config = it }

    fun updateConfigure() {
        parse(RemoteConfHelper().getString(REMOTE_KEY))?.let { config = it }
    }

    private fun parse(json: String?): SearchAdConfig? {
        if (json.isNullOrBlank()) return null
        return runCatching { Gson().fromJson(json, SearchAdConfig::class.java) }.getOrNull()
    }

    fun isMediaFgEnabled() = getConfig().mediaFg == 1

    private val installTime: Long by lazy {
        runCatching { mApp.packageManager.getPackageInfo(mApp.packageName, 0).firstInstallTime }
            .getOrDefault(System.currentTimeMillis())
    }

    private fun isDay0() = System.currentTimeMillis() - installTime < DAY0_MILLIS

    private fun searchThreshold(): Int {
        val times = getConfig().searchTimes
        return if (isDay0()) times else (times / 2).coerceAtLeast(2)
    }

    private fun backProbability(): Int {
        val prob = getConfig().backProb
        return if (isDay0()) prob else (prob * 2).coerceAtMost(100)
    }

    fun onSearchSubmitted(activity: GenericActivity) {
        searchAdSearchCount++
        if (searchAdSearchCount < searchThreshold() || RiskHelper.isDoLimitWithIp()) return
        localEvent("ad_chance", hashMapOf("ad_pos_id" to AD_POS_SEARCH))
        if (!AdUtils.isUnlockAdHaveCache()) {
            AdUtils.reportAdImpressionFail(AD_POS_SEARCH, "nocache")
            AdUtils.preloadUnlock()
            return
        }
        AdUtils.showUnlockAd(activity, adPosId = AD_POS_SEARCH, onAdShowed = { searchAdSearchCount = 0 })
    }

    /** @return true 表示已接管返回（广告关闭后回调 [onFinish]） */
    fun tryShowBackAd(activity: GenericActivity, onFinish: () -> Unit): Boolean {
        if (RiskHelper.isDoLimitWithIp()) return false
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        if (searchAdBackShowDay != today) {
            searchAdBackShowDay = today
            searchAdBackShowCount = 0
        }
        if (searchAdBackShowCount >= getConfig().backDayMax) return false
        if (Random.nextInt(100) >= backProbability()) return false
        localEvent("ad_chance", hashMapOf("ad_pos_id" to AD_POS_BACK))
        if (!AdUtils.isUnlockAdHaveCache()) {
            AdUtils.reportAdImpressionFail(AD_POS_BACK, "nocache")
            AdUtils.preloadUnlock()
            return false
        }
        AdUtils.showUnlockAd(activity,
            adPosId = AD_POS_BACK,
            onAdShowed = { searchAdBackShowCount++ },
            onAdDismissed = onFinish)
        return true
    }
}
