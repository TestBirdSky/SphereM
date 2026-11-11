package com.sphere.shortvideos.activity

import android.view.View
import androidx.activity.viewModels
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.sphere.shortvideos.GlobalConstants

import com.sphere.shortvideos.baseui.GenericBindActivity
import com.sphere.shortvideos.databinding.ActivityLoadingBinding
import com.sphere.shortvideos.helper.AppHelper
import com.sphere.shortvideos.helper.AppLifecycleManager
import com.sphere.shortvideos.helper.ad.AdUtils
import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.helper.mmkv.MMKVData
import com.sphere.shortvideos.helper.mmkv.MMKVRepository
import com.sphere.shortvideos.helper.permission.PostPermission
import com.sphere.shortvideos.logError
import com.sphere.shortvideos.nextView
import com.sphere.shortvideos.notification.NotificationHelper
import com.sphere.shortvideos.notification.NotificationHelper.isInApp
import com.sphere.shortvideos.notification.NotificationHelper.showOrUpdateNotifFix
import com.sphere.shortvideos.view.AnimViewHelper
import com.sphere.shortvideos.vm.LoadingViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class LoadingActivity : GenericBindActivity<ActivityLoadingBinding>() {
    private var isReq = true
    private var isFirstGoLoadingPage by MMKVData(true)
    private val mPostPermission = PostPermission(this)
    private val viewModel by viewModels<LoadingViewModel>()
    private var lastNotificationId = -1

    override val binding by lazy {
        topMar = 0
        ActivityLoadingBinding.inflate(layoutInflater)
    }

    override fun initUI() {
        checkNotification()
        viewModel.umpCompletedLiveData.observe(this) {
            AdUtils.preloadLaunch()
            checkPer({
                viewModel.waitAdLoading(this, isFirstGoLoadingPage)
                lifecycleScope.launch {
                    delay(1500)
                    if (isInApp) {
                        showOrUpdateNotifFix(this@LoadingActivity, isLauncherService = true)
                    }
                }
            })
        }
        viewModel.nextLiveData.observe(this) {
            openMain()
        }
        if (MMKVRepository.isNeedRequestUMP) {
            MMKVRepository.isNeedRequestUMP = false
            viewModel.getUmpIfNeed(this)
        } else {
            viewModel.umpCompletedLiveData.postValue(true)
        }
        logError("isFirstGoLoadingPage--->$isFirstGoLoadingPage")
        if (isFirstGoLoadingPage) {
            binding.progressHorizontal.visibility = View.INVISIBLE
            binding.tvDes2.visibility = View.INVISIBLE
            binding.firstLayout.visibility = View.VISIBLE
            binding.tvPp.visibility = View.VISIBLE
            binding.tvStart.setOnClickListener {
                localEvent("launch_start")
                openMain()
            }
            binding.tvPp.setOnClickListener {
                CustomTabsIntent.Builder().build().launchUrl(this, GlobalConstants.PRIVACY_POLICY.toUri())
            }
        }
        localEvent("launch_page")
        MMKVRepository.checkCueDay()
    }


    private fun openMain() {
        isFirstGoLoadingPage = false
        if (lastNotificationId <= 0 && AppLifecycleManager.isPrevPlayPage(this)) {
            finish()
            return
        }
        nextView<MainActivity> {
            if (lastNotificationId > 0) putExtra(NotificationHelper.NOTIFICATION_ID_KEY, lastNotificationId)
        }
        finish()
    }

    override fun onBackActioned() = Unit

    override fun onDestroy() {
        AnimViewHelper.playClaimablePulseAnim(binding.tvStart, false)
        super.onDestroy()
        AppHelper.isIceLuncher = false
    }

    override fun onResume() {
        super.onResume()

    }

    private fun checkPer(call: () -> Unit) {
        if (isReq) {
            isReq = false
            lifecycleScope.launch {
                withResumed {
                    mPostPermission.requestPermission {
                        call()
                    }
                }
            }
        } else {
            call()
        }
    }

    private fun checkNotification() {
        val notificationId = intent.getIntExtra(NotificationHelper.NOTIFICATION_ID_KEY, -1)
        lastNotificationId = notificationId
        if (notificationId != -1) { //            runCatching {
            //                NotificationManagerCompat.from(this).cancel(notificationId)
            //            }
            viewModel.adContext = NotificationHelper.clickNotiEvent(notificationId)
        }
        viewModel.refreshAdContext(viewModel.adContext)
    }
}
