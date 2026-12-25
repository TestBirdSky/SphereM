package com.sphere.shortvideos.helper

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.SystemClock
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import android.view.View
import com.sphere.shortvideos.view.AnimViewHelper
import com.sphere.shortvideos.activity.MainActivity
import com.sphere.shortvideos.baseui.GenericActivity
import com.sphere.shortvideos.dialogs.ContinueWatchDialogFragment
import com.sphere.shortvideos.dialogs.LuckChallengeDialogFragment
import com.sphere.shortvideos.dialogs.NormalCongratulateDialogFragment
import com.sphere.shortvideos.dialogs.withdraw.WithdrawReadyDialogFragment
import com.sphere.shortvideos.helper.ad.AdUtils
import com.sphere.shortvideos.helper.mmkv.MMKVRepository
import com.sphere.shortvideos.helper.reward.RewardHelper
import com.sphere.shortvideos.helper.risk.RiskHelper
import com.sphere.shortvideos.helper.withdraw.WithdrawalActionHelper
import com.sphere.shortvideos.isDebugMode
import com.sphere.shortvideos.logError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

object HelperRewardShow {
    class FlyMoneyEvent(
        val id: Long,
        val reward: Double,
        val formattedDelta: String,
        val isLarge: Boolean,
        val startValue: Double,
        val endValue: Double,
    ) {
        private var consumed: Boolean = false
        private var rolled: Boolean = false

        fun consume(): Boolean {
            if (consumed) return false
            consumed = true
            return true
        }

        fun markRolled(): Boolean {
            if (rolled) return false
            rolled = true
            return true
        }
    }

    private val eventIdGen = AtomicLong(1L)
    private val _flyMoneyEvent = MutableStateFlow<FlyMoneyEvent?>(null)
    val flyMoneyEvent: StateFlow<FlyMoneyEvent?> = _flyMoneyEvent.asStateFlow()

    /** 最近一次奖励弹窗广告（插屏/激励）关闭的时间戳，用于切集广告 25 秒防连撞冷却 */
    @Volatile
    var lastRewardPopupAdDismissMs: Long = 0L

    private var num = 1
    private var maxNum = 3
    val numTime = MutableLiveData("1/3")
    val numProgress = MutableLiveData<Int>(1)
    val nextRewordType = MutableLiveData(-1) //0 普通奖励看插屏 1 倍率玩法看激励广告
    val curGetMoneyStr = MutableLiveData(Pair("", "")) //当前获取到的奖励和还差多少可领取奖励
    val showDialogType = MutableLiveData<Int>() //0 普通奖励看插屏 1 倍率玩法看激励广告

    private var lastShowTipsMoneyTime = System.currentTimeMillis()
    private var showTipsPeriod = /*if (isDebugMode) 60000 else*/ 60000 * 3

    val showBubbleTips = MutableLiveData<Triple<Int, Long, String>>() // 显示的词条 显示时间
    private val showDialogFetchMoney = MutableLiveData<Long>() // 显示的词条 显示时间

    var isShowCanCash = true

    private var maxReachedCount = 0
    private var progressJob: Job? = null
    private val progressMax = 100
    private val roundDurationMs = if (isDebugMode) 10000L else 15000L //15_000L //

    private var numIntervalIndex = 0 // 目标
    private var tagGam = -1
    @Volatile
    private var lastPostedRewardType = -1
    private val scopMain = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private fun updateNextRewardType() {
        val targetType = if (num >= maxNum && maxReachedCount >= tagGam) 1 else 0
        if (lastPostedRewardType != targetType) {
            lastPostedRewardType = targetType
            nextRewordType.postValue(targetType)
        }
    }

    fun init() {
        if (curGetMoneyStr.value == Pair("", "")) {
            val pair = WithdrawAmountHelper.fetchCurMoneyAndWithdrawNeedMoney()
            curGetMoneyStr.value = pair
            curGetMoneyAnimLiveData.value = pair.first
            curMoneyNeedAnimLiveData.value = pair.second
        }
    }

    fun playMoneyProgress() {
        if (tagGam == -1) {
            setGameTargetNum()
        }
        if (progressJob?.isActive == true) return
        val stepDelayMs = roundDurationMs / progressMax
        updateNextRewardType()
        progressJob = CoroutineScope(Dispatchers.IO).launch {
            while (true) {
                delay(stepDelayMs)
                var nextProgress = (numProgress.value ?: 0) + 1
                if (nextProgress >= progressMax) {
                    nextProgress = 0
                    if (num <= 2) {
                        addMoneyInTwoWatchVideo(this)
                    }
                    num += 1
                    if (num > maxNum) {
                        num = 1
                        if (maxReachedCount >= tagGam) {
                            maxReachedCount = 0
                            postOnceDialogType(1)
                            setGameTargetNum()
                        } else {
                            maxReachedCount++
                            postOnceDialogType(0)
                        }
                    } else {
                        checkNextTips()
                    }
                    updateNextRewardType()
                    AdUtils.perLoadRvAd()
                    numTime.postValue("$num/$maxNum")
                }
                numProgress.postValue(nextProgress)
            }
        }
    }

    fun pauseMoneyProgress() {
        progressJob?.cancel()
        progressJob = null
    }

    fun newUserProgress() {
        numProgress.postValue(100)
    }

    fun addMoneyNotExChange(d: Double) {
        if (d <= 0.0) return
        val startValue = MoneyCacheHelper.fetchCurMoney().coerceAtLeast(0.0)
        MoneyCacheHelper.addNotExchangeMoney(d)
        val endValue = MoneyCacheHelper.fetchCurMoney().coerceAtLeast(0.0)
        playMoneyIncreaseAnimRange(startValue, endValue, d) {
            curGetMoneyStr.postValue(WithdrawAmountHelper.fetchCurMoneyAndWithdrawNeedMoney())
            isArriveMinMoney()
        }
    }

    fun reduceMoney(d: Double) {
        if (d <= 0.0) return
        MoneyCacheHelper.reduceNotExchangeMoney(d)
        val pair = WithdrawAmountHelper.fetchCurMoneyAndWithdrawNeedMoney()
        curGetMoneyStr.postValue(pair)
        curGetMoneyAnimLiveData.postValue(pair.first)
        curMoneyNeedAnimLiveData.postValue(pair.second)
    }

    /**
     * 先安全落盘金额，但延迟到动画真正命中钱包时再滚动 UI 余额；
     * 若 3 秒内未被前台 RESUMED 页面消费，则自动兜底刷新 UI。
     */
    fun prepareMoneyRoll(d: Double, isLarge: Boolean = true): FlyMoneyEvent? {
        if (d <= 0.0) return null
        val startValue = MoneyCacheHelper.fetchCurMoney().coerceAtLeast(0.0)
        MoneyCacheHelper.addNotExchangeMoney(d)
        val endValue = MoneyCacheHelper.fetchCurMoney().coerceAtLeast(0.0)
        val deltaText = "+${WithdrawAmountHelper.moneyFormatAddUnitWithNoSpace(d)}"
        val event = FlyMoneyEvent(
            id = eventIdGen.getAndIncrement(),
            reward = d,
            formattedDelta = deltaText,
            isLarge = isLarge,
            startValue = startValue,
            endValue = endValue,
        )
        scopMain.launch {
            delay(3000L)
            if (event.markRolled()) {
                val pair = WithdrawAmountHelper.fetchCurMoneyAndWithdrawNeedMoney()
                curGetMoneyStr.postValue(pair)
                curGetMoneyAnimLiveData.postValue(pair.first)
                curMoneyNeedAnimLiveData.postValue(pair.second)
                isArriveMinMoney()
                if (_flyMoneyEvent.value?.id == event.id) {
                    _flyMoneyEvent.value = null
                }
            }
        }
        return event
    }

    /**
     * 首批飞钱命中钱包时调用：触发余额数字平滑滚动与满额提现检查。
     */
    fun commitFlyMoneyRoll(event: FlyMoneyEvent) {
        if (!event.markRolled()) return
        scopMain.launch {
            playMoneyIncreaseAnimRange(event.startValue, event.endValue, event.reward) {
                curGetMoneyStr.postValue(WithdrawAmountHelper.fetchCurMoneyAndWithdrawNeedMoney())
                isArriveMinMoney()
            }
        }
    }

    fun clearConsumedFlyEvent(event: FlyMoneyEvent) {
        if (_flyMoneyEvent.value?.id == event.id) {
            _flyMoneyEvent.value = null
        }
    }

    /**
     * 在页面处于 RESUMED 前台状态时消费飞钱事件（确保广告页完全关闭回到前台后才执行动画），
     * 首批钞票命中钱包时再同步滚动金额数字。
     */
    fun observeFlyMoney(
        owner: LifecycleOwner,
        startViewProvider: () -> View?,
        targetViewProvider: () -> View?,
        capsuleViewProvider: () -> View? = { null },
        balanceTextViewProvider: () -> View? = { null },
    ) {
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                flyMoneyEvent.collect { event ->
                    if (event == null || !event.consume()) return@collect
                    clearConsumedFlyEvent(event)
                    val target = targetViewProvider() ?: run {
                        commitFlyMoneyRoll(event)
                        return@collect
                    }
                    val start = startViewProvider()
                    val capsule = capsuleViewProvider()
                    val balanceText = balanceTextViewProvider()
                    target.postDelayed({
                        if (!target.isAttachedToWindow) {
                            commitFlyMoneyRoll(event)
                            return@postDelayed
                        }
                        AnimViewHelper.playMoneyRibbonAnim(
                            startView = start,
                            targetView = target,
                            capsuleView = capsule,
                            balanceTextView = balanceText,
                            isLarge = event.isLarge,
                            deltaText = event.formattedDelta,
                            onFirstHit = { commitFlyMoneyRoll(event) },
                        )
                    }, 60L)
                }
            }
        }
    }

    fun addMoneyNotExChangeFlyAnim(d: Double, animTime: Long = 800, isLarge: Boolean = true) {
        if (d <= 0.0) return
        scopMain.launch {
            val event = prepareMoneyRoll(d, isLarge) ?: return@launch
            _flyMoneyEvent.value = event
        }
    }

    val curGetMoneyAnimLiveData = MutableLiveData<String>()
    val curMoneyNeedAnimLiveData = MutableLiveData<String>() // 还差多少的钱体现的动画

    val animAddMoneyDurationInMill = MutableLiveData<Long>(0)

    private var moneyAnimator: ValueAnimator? = null
    private var moneyNeedAnimator: ValueAnimator? = null


    private fun addMoneyInTwoWatchVideo(scope: CoroutineScope) {
        val addReward = MoneyCacheHelper.fetchWatchVideoReward()
        addMoneyNotExChangeFlyAnim(addReward, isLarge = false)
    }

    private fun playMoneyIncreaseAnimRange(
        startValue: Double,
        endValue: Double,
        reward: Double,
        end: () -> Unit,
    ) {
        moneyAnimator?.cancel()
        moneyNeedAnimator?.cancel()
        if (reward <= 0) return
        val durationMs = run {
            val minReward = 0.02
            val maxReward = 4.0
            val steps = 4 // 420..820 step 100 => 5 levels
            val ratio = ((reward - minReward) / (maxReward - minReward)).coerceIn(0.0, 1.0)
            val stepIndex = kotlin.math.floor(ratio * steps).toInt().coerceIn(0, steps)
            420L + stepIndex * 100L
        }
        val total = WithdrawAmountHelper.fetchCurMoneyAndGetMoneyMinValue().second
        val startNeed = (total - startValue).coerceAtLeast(0.0)
        val endNeed = (total - endValue).coerceAtLeast(0.0)
        moneyAnimator = ValueAnimator.ofFloat(startValue.toFloat(), endValue.toFloat()).apply {
            duration = durationMs
            interpolator = AccelerateDecelerateInterpolator()
            var lastUpdateTime = 0L
            addUpdateListener { animator ->
                val now = SystemClock.uptimeMillis()
                if (now - lastUpdateTime < 20L) return@addUpdateListener
                lastUpdateTime = now
                val value = (animator.animatedValue as Float).toDouble()
                curGetMoneyAnimLiveData.postValue(WithdrawAmountHelper.moneyFormatAddUnit(value))
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    curGetMoneyAnimLiveData.postValue(WithdrawAmountHelper.moneyFormatAddUnit(endValue))
                    end.invoke()
                }
            })
            start()
        }
        moneyNeedAnimator = ValueAnimator.ofFloat(startNeed.toFloat(), endNeed.toFloat()).apply {
            duration = durationMs
            interpolator = AccelerateDecelerateInterpolator()
            var lastUpdateTime = 0L
            addUpdateListener { animator ->
                val now = SystemClock.uptimeMillis()
                if (now - lastUpdateTime < 45L) return@addUpdateListener
                lastUpdateTime = now
                val value = (animator.animatedValue as Float).toDouble()
                curMoneyNeedAnimLiveData.postValue(WithdrawAmountHelper.moneyFormatAddUnitWithNoSpace(value))
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    curMoneyNeedAnimLiveData.postValue(WithdrawAmountHelper.moneyFormatAddUnitWithNoSpace(endNeed))
                }
            })
            start()
        }
    }


    private fun setGameTargetNum() {
        val list = RewardHelper.getConfigByLanguage().adInterval
        if (numIntervalIndex >= list.size) {
            numIntervalIndex = 0
        }
        tagGam = list[numIntervalIndex]
        numIntervalIndex++
    }

    private fun postOnceDialogType(int: Int) {
        showDialogType.postValue(int)
    }

    fun registerGetMoney(activity: GenericActivity) {
        showDialogFetchMoney.observe(activity) {
            if (DialogFragmentDisplayHelper.hasDialogFragmentShowing(activity).not()) {
                WithdrawReadyDialogFragment.showIfEligible(activity.supportFragmentManager)
            }
        }
    }

    fun registerConDialog(activity: GenericActivity) {
        showDialogType.observe(activity) {
            logError("registerConDialog-->$it")
            if (it == -1) return@observe
            DialogFragmentDisplayHelper.hideCurShowFragment(activity)
            when (it) {
                0 -> {
                    val use164PopAdLogic = WithdrawalActionHelper.getConfig().popAdLogic == 1
                    NormalCongratulateDialogFragment().apply {
                        use164Logic = use164PopAdLogic
                        onClaim = { reward ->
                            localEvent("ad_chance", hashMapOf("ad_pos_id" to "dlmsf_video_rv"))
                            showRvAd(activity, reward, adPositionName = "dlmsf_video_rv")
                        }
                        onClose = { reward ->
                            var adShowed = false
                            AdUtils.showRateAd(
                                activity,
                                dismiss = {
                                    if (adShowed) {
                                        lastRewardPopupAdDismissMs = System.currentTimeMillis()
                                        addMoneyNotExChangeFlyAnim(reward, isLarge = false)
                                    }
                                },
                                onAdShowed = {
                                    adShowed = true
                                },
                                isRate = {
                                    localEvent("ad_chance", hashMapOf("ad_pos_id" to "dlmsf_video_close_int"))
                                },
                                adPosId = "dlmsf_video_close_int",
                            )
                        }
                        onNormalClick = { reward ->
                            AdUtils.showRateAd(activity, adPosId = "dlmsf_video_int", dismiss = {
                                lastRewardPopupAdDismissMs = System.currentTimeMillis()
                                addMoneyNotExChangeFlyAnim(reward, isLarge = false)
                            }, isRate = {
                                localEvent("ad_chance", hashMapOf("ad_pos_id" to "dlmsf_video_int"))
                            })
                        }
                    }.show(activity.supportFragmentManager, "congratulation")
                }

                1 -> {
                    val use164PopAdLogic = WithdrawalActionHelper.getConfig().popAdLogic == 1
                    LuckChallengeDialogFragment().apply {
                        showNormalClaim = use164PopAdLogic
                        onResult = { reward ->
                            if (RiskHelper.isAdLimit().not()) {
                                localEvent("ad_chance", hashMapOf("ad_pos_id" to "dlmsf_wheel_rv"))
                            }
                            showRvAd(activity, reward, adPositionName = "dlmsf_wheel_rv")
                        }
                        onNormalClick = if (use164PopAdLogic) {
                            { reward ->
                                AdUtils.showRateAd(
                                    activity,
                                    adPosId = "dlmsf_wheel_int",
                                    dismiss = {
                                        lastRewardPopupAdDismissMs = System.currentTimeMillis()
                                        addMoneyNotExChangeFlyAnim(reward, isLarge = false)
                                    },
                                    isRate = {
                                        localEvent("ad_chance", hashMapOf("ad_pos_id" to "dlmsf_wheel_int"))
                                    })
                            }
                        } else {
                            null
                        }
                    }.show(activity.supportFragmentManager, "luck")
                }
            }
            showDialogType.value = -1
        }
    }

    private fun showRvAd(activity: GenericActivity, reward: Double, adPositionName: String) {
        AdUtils.showRvAd(activity, adPosId = adPositionName, dismiss = { isFetchReward ->
            lastRewardPopupAdDismissMs = System.currentTimeMillis()
            if (isFetchReward) {
                addMoneyNotExChangeFlyAnim(reward, isLarge = true)

                if (activity is MainActivity) {
                    activity.showNotificationOpen(false)
                }
            }
        })
    }

    fun isPauseFragment(fragment: Fragment): Boolean {
        return fragment is DialogFragment && fragment !is ContinueWatchDialogFragment
    }

    fun showFirstTips(dub: Double) {
        if (WithdrawalActionHelper.getConfig().isOpenWithdraw().not()) return
        lastShowTipsMoneyTime = System.currentTimeMillis()
        showBubbleTips.postValue(Triple(0,
            System.currentTimeMillis(),
            WithdrawAmountHelper.moneyFormatAddUnitWithNoSpace(dub)))
    }

    fun isArriveMinMoney() {
        if (WithdrawalActionHelper.getConfig().isOpenWithdraw().not()) return
        showArriveMoney()
        if (isShowCanCash.not()) return
        if (WithdrawAmountHelper.isCanWithdraw()) {
            lastShowTipsMoneyTime = System.currentTimeMillis()
            showBubbleTips.postValue(Triple(2, System.currentTimeMillis(), ""))
        }
    }

    fun showArriveMoney() {
        if (MMKVRepository.hasShownWithdrawReadyDialogEver) return
        if (WithdrawAmountHelper.isCanWithdraw()) {
            showDialogFetchMoney.postValue(System.currentTimeMillis())
        }
    }

    fun checkNextTips() {
        logError("checkNextTips-->${WithdrawalActionHelper.getConfig()}")
        if (WithdrawalActionHelper.getConfig().isOpenWithdraw().not()) return
        if (WithdrawAmountHelper.isCanWithdraw()) return
        if (System.currentTimeMillis() - lastShowTipsMoneyTime > showTipsPeriod) {
            lastShowTipsMoneyTime = System.currentTimeMillis()
            showBubbleTips.postValue(Triple(1, System.currentTimeMillis(), curMoneyNeedAnimLiveData.value ?: ""))
        }
    }
}
