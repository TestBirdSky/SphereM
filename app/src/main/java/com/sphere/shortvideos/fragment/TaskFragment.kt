package com.sphere.shortvideos.fragment

import android.animation.ObjectAnimator
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.sphere.shortvideos.R
import com.sphere.shortvideos.activity.MainActivity
import com.sphere.shortvideos.baseui.GenericFragment
import com.sphere.shortvideos.databinding.FragmentTaskBinding
import com.sphere.shortvideos.helper.HelperRewardShow
import com.sphere.shortvideos.helper.WithdrawAmountHelper
import com.sphere.shortvideos.helper.ad.AdUtils
import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.helper.task.TaskHelper
import com.sphere.shortvideos.helper.withdraw.WithdrawalActionHelper
import com.sphere.shortvideos.isDebugMode
import com.sphere.shortvideos.view.AnimViewHelper
import com.sphere.shortvideos.view.setTaskInfo
import com.sphere.shortvideos.vm.MainViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Date：2026/1/21
 * Describe:
 */
class TaskFragment : GenericFragment<FragmentTaskBinding>() {
    private var lastClickTime = 0L
    private var curPopMoney = 0.0
    private val viewModel by activityViewModels<MainViewModel>()
    private var popAnimator1: ObjectAnimator? = null
    private var popAnimator2: ObjectAnimator? = null

    override fun bindView(inflater: LayoutInflater, container: ViewGroup?): FragmentTaskBinding {
        return FragmentTaskBinding.inflate(inflater, container, false)
    }

    override fun initUI() {
        binding.tvWithdraw.setOnClickListener {
            (activity as? MainActivity)?.jumpWallet()
        }
        HelperRewardShow.curGetMoneyAnimLiveData.observe(viewLifecycleOwner) { moneyText ->
            binding.tvMoney.text = moneyText
        }
        HelperRewardShow.observeFlyMoney(
            owner = viewLifecycleOwner,
            startViewProvider = { null },
            targetViewProvider = { binding.iv1 },
            capsuleViewProvider = { binding.tvMoney },
            balanceTextViewProvider = { binding.tvMoney },
        )
        binding.layoutPop1.setOnClickListener { //            (activity as? MainActivity)?.let {
            //                WithdrawApplyTransitionDialogFragment().show(it.supportFragmentManager, "")
            //            }
            //            return@setOnClickListener
            showPopAd(binding.layoutPop1)
        }

        binding.layoutPop2.setOnClickListener {
            showPopAd(binding.layoutPop2)
        }
    }

    private fun showPopAd(view: View) {
        if (System.currentTimeMillis() - lastClickTime < 5000) return
        lastClickTime = System.currentTimeMillis()
        localEvent("billetera_bubble")
        if (curPopMoney > 0) {
            (activity as? MainActivity)?.let {
                val actionAfter = {
                    lastClickTime = 0L
                    AdUtils.preloadUnlock()
                    if (isDebugMode) { // todo remove
                        curPopMoney = WithdrawAmountHelper.fetchWithdrawMinMoneyDouble() / 2
                    }
                    val reward = curPopMoney
                    val pendingEvent = HelperRewardShow.prepareMoneyRoll(reward, isLarge = false)
                    viewLifecycleOwner.lifecycleScope.launch {
                        viewLifecycleOwner.lifecycle.withResumed {
                            view.postDelayed({
                                if (!isAdded) {
                                    pendingEvent?.let { HelperRewardShow.commitFlyMoneyRoll(it) }
                                    return@postDelayed
                                }
                                view.visibility = View.INVISIBLE
                                AnimViewHelper.playMoneyRibbonAnim(
                                    startView = view,
                                    targetView = binding.iv1,
                                    capsuleView = binding.tvMoney,
                                    balanceTextView = binding.tvMoney,
                                    isLarge = false,
                                    deltaText = pendingEvent?.formattedDelta,
                                    onFirstHit = {
                                        pendingEvent?.let { HelperRewardShow.commitFlyMoneyRoll(it) }
                                    },
                                    end = {
                                        if (isAdded) {
                                            viewLifecycleOwner.lifecycleScope.launch {
                                                delay(Random.nextLong(6000, 16000))
                                                if (isAdded) AnimViewHelper.playShowScaleAlphaAnim(view)
                                            }
                                        }
                                    },
                                )
                            }, 60L)
                        }
                    }
                }
                AdUtils.showRateAd(it, adPosId = "dlmsf_task_int", isRate = {
                    localEvent("ad_chance", hashMapOf("ad_pos_id" to "dlmsf_task_int"))
                }, dismiss = {
                    actionAfter()
                }, noAd = {
                    actionAfter()
                })
            }
            WithdrawalActionHelper.addTask2BubbleNum()
        }
    }

    override fun onResume() {
        super.onResume()
        localEvent("billetera_page")
        AdUtils.preloadUnlock()
        setupWatchCoins()
        refreshMoney()
        startPopFloatAnim()
    }

    private fun refreshMoney() {
        val bean = TaskHelper.fetchTaskPopReward()
        curPopMoney = bean.first
        val mo = bean.second
        binding.tvPopReward1.text = mo
        binding.tvPopReward2.text = mo
    }

    private fun setupWatchCoins() {
        (activity as? MainActivity)?.let {
            binding.layoutTask.setTaskInfo(it, receiverMoneyEvent = { reward, sourceView ->
                if (reward <= 0) return@setTaskInfo
                val isLarge = sourceView.id == R.id.iv_anim_money
                val pendingEvent = HelperRewardShow.prepareMoneyRoll(reward, isLarge = isLarge)
                viewLifecycleOwner.lifecycleScope.launch {
                    viewLifecycleOwner.lifecycle.withResumed {
                        binding.iv1.postDelayed({
                            if (!isAdded) {
                                pendingEvent?.let { HelperRewardShow.commitFlyMoneyRoll(it) }
                                return@postDelayed
                            }
                            AnimViewHelper.playMoneyRibbonAnim(
                                startView = sourceView,
                                targetView = binding.iv1,
                                capsuleView = binding.tvMoney,
                                balanceTextView = binding.tvMoney,
                                isLarge = isLarge,
                                deltaText = pendingEvent?.formattedDelta,
                                onFirstHit = {
                                    pendingEvent?.let { HelperRewardShow.commitFlyMoneyRoll(it) }
                                },
                            )
                        }, 60L)
                    }
                }
            })
        }
    }

    override fun onDestroyView() {
        stopPopFloatAnim()
        super.onDestroyView()
    }

    override fun onPause() {
        stopPopFloatAnim()
        super.onPause()
    }

    private fun startPopFloatAnim() {
        val offset = dpToPx(30f)
        if (popAnimator1 == null) {
            popAnimator1 = ObjectAnimator.ofFloat(binding.layoutPop1, View.TRANSLATION_Y, 0f, offset, 0f).apply {
                duration = 2500L
                repeatCount = ObjectAnimator.INFINITE
                repeatMode = ObjectAnimator.RESTART
                interpolator = AccelerateDecelerateInterpolator()
            }
        }
        if (popAnimator2 == null) {
            popAnimator2 = ObjectAnimator.ofFloat(binding.layoutPop2, View.TRANSLATION_Y, 0f, -offset, 0f).apply {
                duration = 3000L
                repeatCount = ObjectAnimator.INFINITE
                repeatMode = ObjectAnimator.RESTART
                interpolator = AccelerateDecelerateInterpolator()
            }
        }
        popAnimator1?.start()
        popAnimator2?.start()
    }

    private fun stopPopFloatAnim() {
        popAnimator1?.cancel()
        popAnimator2?.cancel()
        popAnimator1 = null
        popAnimator2 = null
        binding.layoutPop1.translationY = 0f
        binding.layoutPop2.translationY = 0f
    }

    private fun dpToPx(value: Float): Float {
        return value * resources.displayMetrics.density
    }

}
