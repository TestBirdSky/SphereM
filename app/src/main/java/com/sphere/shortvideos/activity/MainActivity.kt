package com.sphere.shortvideos.activity

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.view.get
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.sphere.shortvideos.GlobalConstants
import com.sphere.shortvideos.R
import com.sphere.shortvideos.baseui.GenericBindActivity
import com.sphere.shortvideos.data.DramaContentSource
import com.sphere.shortvideos.databinding.ActivityMainBinding
import com.sphere.shortvideos.database
import com.sphere.shortvideos.dialogs.BackTipsDialogFragment
import com.sphere.shortvideos.dialogs.ContinueWatchDialogFragment
import com.sphere.shortvideos.dialogs.OpenNotificationDialogFragment
import com.sphere.shortvideos.fragment.HomeFragment
import com.sphere.shortvideos.fragment.OwnForYouFragment
import com.sphere.shortvideos.fragment.ProfileFragment
import com.sphere.shortvideos.fragment.TaskFragment
import com.sphere.shortvideos.fragment.VideoStreamFragment
import com.sphere.shortvideos.fragment.WithdrawFragment
import com.sphere.shortvideos.helper.DialogFragmentDisplayHelper
import com.sphere.shortvideos.helper.HelperRewardShow
import com.sphere.shortvideos.helper.ad.AdUtils
import com.sphere.shortvideos.helper.mmkv.MMKVRepository
import com.sphere.shortvideos.helper.permission.NotificationPermissionEventReporter
import com.sphere.shortvideos.helper.permission.PermissionHelper
import com.sphere.shortvideos.helper.permission.PostPermission
import com.sphere.shortvideos.logError
import com.sphere.shortvideos.notification.NotificationHelper
import com.sphere.shortvideos.view.AnimViewHelper
import com.sphere.shortvideos.view.SpineHelper
import com.sphere.shortvideos.vm.MainViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

class MainActivity : GenericBindActivity<ActivityMainBinding>() {
    private var moneyGe = -1.0
    private val startForResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (PermissionHelper.areNotificationsEnabled(this)) {
            NotificationPermissionEventReporter.postPermissionGranted()
            NotificationHelper.showOrUpdateNotifFix(this, true)
            onNotificationGranted()
        }
    }
    private val mPostPermission = PostPermission(this)
    private val h = SpineHelper()
    private val viewModel by viewModels<MainViewModel>()
    private var continueWatchAutoHideJob: kotlinx.coroutines.Job? = null

    override val binding by lazy {
        topMar = 0
        ActivityMainBinding.inflate(layoutInflater)
    }

    override fun initUI() {
        setupBottomNav()
        selectForYouIfFromNotification(intent)
        consumeOpenWalletIntent(intent)
        viewModel.collectHistoryRoom()
        lifecycleScope.launch {
            delay(1000)
            NotificationHelper.showOrUpdateNotifFix(this@MainActivity, true)
        }
        if (MMKVRepository.isNewUser) {
            binding.ivFirstGuide.setOnClickListener { }
            binding.ivFirstGuide.visibility = View.VISIBLE
        }
        supportFragmentManager.registerFragmentLifecycleCallbacks(dialogLifecycleCallbacks, true)
    }

    private fun setupBottomNav() {
        binding.bottomNav.setOnApplyWindowInsetsListener(null)

        // 禁用自动 tint，手动控制颜色
        binding.bottomNav.itemIconTintList = null
        binding.bottomNav.itemTextColor = null
        val source = DramaContentSource.selected
        val fragments = listOf(HomeFragment.newInstance(source),
            if (source == DramaContentSource.OWN) OwnForYouFragment() else VideoStreamFragment(),
            WithdrawFragment(),
            TaskFragment(),
            ProfileFragment())
        binding.viewPager.isUserInputEnabled = false
        binding.viewPager.offscreenPageLimit = fragments.size
        binding.viewPager.adapter = object : FragmentStateAdapter(supportFragmentManager, lifecycle) {
            override fun getItemCount(): Int = fragments.size
            override fun createFragment(position: Int): Fragment = fragments[position]
        }
        binding.viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                binding.bottomNav.menu[position].isChecked = true
            }
        })
        binding.bottomNav.setOnItemSelectedListener { item ->
            AdUtils.preloadReward()
            AdUtils.preloadUnlock()
            setOther()
            when (item.itemId) {
                R.id.tab_home -> {
                    binding.bottomNav.menu.findItem(R.id.tab_home).icon =
                        ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_nav_home_selected)
                    binding.viewPager.setCurrentItem(0, false)
                }

                R.id.tab_video -> {
                    binding.bottomNav.menu.findItem(R.id.tab_video).icon =
                        ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_nav_video_selected)
                    binding.viewPager.setCurrentItem(1, false)
                }

                R.id.tab_wallet -> {
                    binding.viewPager.setCurrentItem(2, false)
                }

                R.id.tab_task -> {
                    binding.bottomNav.menu.findItem(R.id.tab_task).icon =
                        ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_nav_mi_selected)
                    binding.viewPager.setCurrentItem(3, false)
                }

                R.id.tab_user -> {
                    binding.bottomNav.menu.findItem(R.id.tab_user).icon =
                        ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_nav_user_selected)
                    binding.viewPager.setCurrentItem(4, false)
                }
            }
            true
        }
        binding.bottomNav.selectedItemId = R.id.tab_video
        AnimViewHelper.applyPressBounceEffect(binding.centerWalletContainer)
        binding.centerWalletContainer.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.tab_wallet
        }
        h.addViewWallet(binding.centerWallet, this)
        if (MMKVRepository.isNewUser.not()) {
            maybeShowContinueWatchDialog()
            showNotificationOpen()
        }
        registerViewModel()
    }

    private fun setOther() {
        binding.bottomNav.menu.apply {
            findItem(R.id.tab_home).icon = R.drawable.ic_nav_home.fetchIcon()
            findItem(R.id.tab_user).icon = R.drawable.ic_nav_user.fetchIcon()
            findItem(R.id.tab_task).icon = R.drawable.ic_nav_task.fetchIcon()
            findItem(R.id.tab_video).icon = R.drawable.ic_nav_video.fetchIcon()
            h.addViewWallet(binding.centerWallet, this@MainActivity)
        }
    }

    private fun Int.fetchIcon(): Drawable? {
        return ContextCompat.getDrawable(this@MainActivity, this)
    }

    fun hideOrShowGuide(show: Boolean = true) {
        if (show) {
            viewModel.newUserProgress()
            binding.ivFirstGuide.setOnClickListener { }
            binding.ivFirstGuide.visibility = View.VISIBLE
        } else {
            showNotificationOpen()
            binding.ivFirstGuide.visibility = View.GONE
        }
    }

    fun setGuideMaskVisible(visible: Boolean) {
        binding.ivFirstGuide.isClickable = visible
        binding.ivFirstGuide.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun maybeShowContinueWatchDialog() {
        if (!ContinueWatchDialogFragment.shouldShowInSession()) return
        lifecycleScope.launch {
            delay(900L)
            if (isFinishing || isDestroyed) return@launch
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
            if (MMKVRepository.isNewUser) return@launch
            if (DialogFragmentDisplayHelper.hasDialogFragmentShowing(this@MainActivity)) return@launch
            if (!ContinueWatchDialogFragment.shouldShowInSession()) return@launch
            val isPangle = DramaContentSource.selected == DramaContentSource.PANGLE
            val last = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                database.historyDao().getLastHistoryBySource(isPangle)
            } ?: return@launch
            if (!ContinueWatchDialogFragment.isEligibleHistory(last)) return@launch
            if (isFinishing || isDestroyed) return@launch
            if (DialogFragmentDisplayHelper.hasDialogFragmentShowing(this@MainActivity)) return@launch
            ContinueWatchDialogFragment.markShownInSession()
            val barBinding = binding.layoutContinueWatch
            val bound = ContinueWatchDialogFragment.bindBottomBar(this@MainActivity, barBinding, last) {
                hideContinueWatchBanner()
            }
            if (!bound) return@launch
            ContinueWatchDialogFragment.showBarWithSlideUp(barBinding.root)
            continueWatchAutoHideJob?.cancel()
            continueWatchAutoHideJob = lifecycleScope.launch {
                delay(ContinueWatchDialogFragment.AUTO_HIDE_DELAY_MS)
                hideContinueWatchBanner()
            }
        }
    }

    private fun hideContinueWatchBanner() {
        continueWatchAutoHideJob?.cancel()
        continueWatchAutoHideJob = null
        ContinueWatchDialogFragment.hideBarWithSlideDown(binding.layoutContinueWatch.root)
    }

    fun showNotificationOpen(isHome: Boolean = true, delTime: Long = 3000) {
        lifecycleScope.launch {
            delay(Random.nextLong(2500, delTime))
            if (isFinishing || isDestroyed) return@launch
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
            if (supportFragmentManager.isStateSaved) return@launch
            if (DialogFragmentDisplayHelper.hasDialogFragmentShowing(this@MainActivity)) return@launch
            val isShow = if (isHome) PermissionHelper.isShowNotificationDialogHome(this@MainActivity)
            else PermissionHelper.isShowNotificationDialogAfterRv(this@MainActivity)
            if (isShow) {
                val notificationDialogFragment = OpenNotificationDialogFragment()
                notificationDialogFragment.onClaim = {
                    moneyGe = it
                    requestNotificationPermission()
                }
                notificationDialogFragment.show(supportFragmentManager, "")
            }
        }
    }

    /** 系统授权弹窗还能弹时优先弹系统弹窗，否则跳系统设置 */
    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            goNotificationSetting()
            return
        }
        mPostPermission.requestPermission { code ->
            when (code) {
                100 -> if (PermissionHelper.areNotificationsEnabled(this)) onNotificationGranted() else goNotificationSetting()
                30 -> goNotificationSetting()
            }
        }
    }

    private fun goNotificationSetting() {
        NotificationPermissionEventReporter.postPermissionView()
        startForResult.launch(GoSettingAndCheckActivity.fetchIntent(activity, 0))
    }

    private fun onNotificationGranted() {
        if (moneyGe > 0) {
            HelperRewardShow.addMoneyNotExChangeFlyAnim(moneyGe, 500)
        }
    }

    override fun onBackActioned() {
        if (MMKVRepository.isShowBackTips) {
            MMKVRepository.isShowBackTips = false
            BackTipsDialogFragment({ moveTaskToBack(true) }).show(supportFragmentManager, "onBack")
        } else {
            moveTaskToBack(true)
        }
    }

    private fun registerViewModel() {
        HelperRewardShow.registerConDialog(this)
        HelperRewardShow.registerGetMoney(this)
    }

    fun jumpWallet() {
        binding.bottomNav.selectedItemId = R.id.tab_wallet
    }

    fun jumpTask() {
        binding.bottomNav.selectedItemId = R.id.tab_task
    }

    /** 切换到短视频 Tab（内嵌 [PangleVideoContainerFragment] 列表） */
    fun jumpToVideoTab() {
        binding.bottomNav.selectedItemId = R.id.tab_video
    }


    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        selectForYouIfFromNotification(intent)
        consumeOpenWalletIntent(intent)
    }


    private fun selectForYouIfFromNotification(intent: Intent) {
        val notificationId = intent.getIntExtra(NotificationHelper.NOTIFICATION_ID_KEY, -1)
        if (notificationId != -1) {
            binding.bottomNav.selectedItemId = when (notificationId) {
                NotificationHelper.NOTI_ID_FIXED -> R.id.tab_video
                else -> R.id.tab_video
            }
        }
    }

    /** 从播放页等通过 Intent 唤起并打开提现 Tab */
    private fun consumeOpenWalletIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(GlobalConstants.EXTRA_KEY_OPEN_WALLET, false) != true) return
        intent.removeExtra(GlobalConstants.EXTRA_KEY_OPEN_WALLET)
        binding.root.post { jumpWallet() }
    }

    override fun onResume() {
        super.onResume() // The settings checker can be finished while the app is in the background.
        if (PermissionHelper.areNotificationsEnabled(this)) {
            NotificationPermissionEventReporter.postPermissionGranted()
        }
        AdUtils.run {
            preloadUnlock()
            preloadReward()
            preloadLaunch()
        }
        runCatching {
            viewModel.syncPauseDialogState(DialogFragmentDisplayHelper.countShowingPauseDialogFragments(
                supportFragmentManager))
        }
    }

    private val dialogLifecycleCallbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentCreated(fm: FragmentManager, f: Fragment, savedInstanceState: Bundle?) {
            super.onFragmentCreated(fm, f, savedInstanceState)
            if (HelperRewardShow.isPauseFragment(f)) {
                binding.root.post {
                    viewModel.onPauseDialogShown()
                    logError("onFragmentCreated-->${viewModel.fragmentNum.value} --$f")
                }
            }
        }

        override fun onFragmentViewDestroyed(fm: FragmentManager, f: Fragment) {
            if (HelperRewardShow.isPauseFragment(f)) {
                binding.root.post {
                    viewModel.onPauseDialogDismissed()
                    logError("onFragmentViewDestroyed-->${viewModel.fragmentNum.value} --$f")
                }
            }
        }
    }

    override fun onDestroy() {
        continueWatchAutoHideJob?.cancel()
        continueWatchAutoHideJob = null
        super.onDestroy()
        supportFragmentManager.unregisterFragmentLifecycleCallbacks(dialogLifecycleCallbacks)
    }

}
