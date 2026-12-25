package com.sphere.shortvideos.activity

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import androidx.core.content.ContextCompat
import androidx.core.os.BundleCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.bytedance.sdk.shortplay.api.EpisodeData
import com.bytedance.sdk.shortplay.api.PSSDK
import com.bytedance.sdk.shortplay.api.ShortPlay
import com.bytedance.sdk.shortplay.api.ShortPlayFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.sphere.shortvideos.GlobalConstants
import com.sphere.shortvideos.R
import com.sphere.shortvideos.baseui.GenericBindActivity
import com.sphere.shortvideos.database
import com.sphere.shortvideos.database.DramaCollectEntity
import com.sphere.shortvideos.database.DramaEpisodeEntity
import com.sphere.shortvideos.database.DramaHistoryEntity
import com.sphere.shortvideos.databinding.ActivityDramaPlayPangleBinding
import com.sphere.shortvideos.dialogs.BackRecommendDialogFragment
import com.sphere.shortvideos.dialogs.TaskInfoDialogFragment
import com.sphere.shortvideos.dialogs.showIndexSelectorDialog
import com.sphere.shortvideos.dialogs.showOwnOptionBottomSheet
import com.sphere.shortvideos.dialogs.showPlaybackMoreBottomSheet
import com.sphere.shortvideos.helper.DialogFragmentDisplayHelper
import com.sphere.shortvideos.helper.DramaRecommendPool
import com.sphere.shortvideos.helper.HelperRewardShow
import com.sphere.shortvideos.helper.HelperRewardShow.showBubbleTips
import com.sphere.shortvideos.helper.MoneyCacheHelper
import com.sphere.shortvideos.helper.ad.AdUtils
import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.logError
import com.sphere.shortvideos.nextView
import com.sphere.shortvideos.showToast
import com.sphere.shortvideos.toJson
import com.sphere.shortvideos.unlockIndex
import com.sphere.shortvideos.playback.BackRecommendGate
import com.sphere.shortvideos.playback.DramaIntroOverlayController
import com.sphere.shortvideos.playback.DramaPlayMetricsTracker
import com.sphere.shortvideos.view.AnimViewHelper
import com.sphere.shortvideos.view.SpineHelper
import com.ss.ttvideoengine.Resolution
import com.ss.ttvideoengine.TTVideoEngineInterface
import com.ss.ttvideoengine.model.VideoRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Suppress("DEPRECATION")
class PangleDramaPlayActivity : GenericBindActivity<ActivityDramaPlayPangleBinding>() {

    private val shortPlay by lazy { intent?.getParcelableExtra<ShortPlay>(GlobalConstants.EXTRA_KEY_SHORT_PLAY) }
    private val startIndex by lazy { intent?.getIntExtra(GlobalConstants.EXTRA_KEY_START_INDEX, 1) ?: 1 }
    private val startProgress by lazy { intent?.getIntExtra(GlobalConstants.EXTRA_KEY_START_PROGRESS, 0) ?: 0 }
    private val needShowPlaylist by lazy {
        intent?.getBooleanExtra(GlobalConstants.EXTRA_KEY_COMMON_BOOLEAN, false) ?: false
    }
    private var shortPlayHistory: DramaHistoryEntity? = null
    private var shortPlayCollect: DramaCollectEntity? = null
    private var episodeEntity: DramaEpisodeEntity? = null
    private var currentIndex = 1
    private var currentProgress = 0
    private var detailFragment: ShortPlayFragment? = null
    private var resolutions: Array<Resolution>? = null
    private var currentResolution: Resolution? = null
    private var onProgressChanged: (progress: Int, max: Int) -> Unit = { _, _ -> }
    private var onVideoInfoFetched: (resolutions: Array<Resolution>?, currentResolution: Resolution?) -> Unit =
        { _, _ -> }
    private var controlViewHideJob: Job? = null
    private val speedArr = arrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
    private var currentSpeed = 1.0f
    private var isForceShowAd: Boolean = false
    private var lastIsEven: Boolean = false
    private var hasSelectedFirstEpisode: Boolean = false
    private var dialogNum = 0
    private var pageEnteredAtMs: Long = 0L
    private var pageResumeAtMs: Long = 0L
    private var isCheckingBackRecommend = false
    private val backRecommendWatchTimer = BackRecommendGate.WatchTimer()
    private var hasCompletedInitialLongHide = false
    private var isImmersiveMode = false
    private var autoAdvanceInImmersiveUntilMs = 0L
    private val introController by lazy {
        DramaIntroOverlayController(
            scope = lifecycleScope,
            container = binding.layoutDramaIntro,
            titleView = binding.tvDramaIntroTitle,
            metaView = binding.tvDramaIntroMeta,
            descView = binding.tvDramaIntroDesc,
            toggleView = binding.tvDramaIntroToggle,
            duplicateTitleView = binding.textName,
            onVisibilityChanged = { syncBottomScrimVisibility() },
            onExpandedChanged = { expanded ->
                if (expanded) {
                    controlViewHideJob?.cancel()
                } else {
                    schedulePangleControlHide()
                }
            },
        )
    }

    private val dialogLifecycleCallbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentCreated(fm: FragmentManager, f: Fragment, savedInstanceState: Bundle?) {
            super.onFragmentCreated(fm, f, savedInstanceState)
            if (HelperRewardShow.isPauseFragment(f)) {
                refreshPauseDialogState()
                logError("onFragmentCreated-->$dialogNum --$f")
            }
        }

        override fun onFragmentViewDestroyed(fm: FragmentManager, f: Fragment) {
            if (HelperRewardShow.isPauseFragment(f)) {
                refreshPauseDialogState()
                logError("onFragmentViewDestroyed-->$dialogNum --$f")
            }
        }
    }

    private fun refreshPauseDialogState() {
        binding.root.post {
            if (isFinishing || isDestroyed) return@post
            runCatching {
                dialogNum = DialogFragmentDisplayHelper.countShowingPauseDialogFragments(supportFragmentManager)
                if (dialogNum > 0) {
                    backRecommendWatchTimer.onPlayingChanged(false)
                    detailFragment?.pausePlay()
                } else {
                    reStartPlay()
                }
            }
        }
    }

    override val binding by lazy { ActivityDramaPlayPangleBinding.inflate(layoutInflater) }

    @SuppressLint("SetTextI18n")
    override fun initUI() {
        pageEnteredAtMs = SystemClock.elapsedRealtime()
        hasSelectedFirstEpisode = false
        initSeekbarAnim()
        bindClick()
        supportFragmentManager.registerFragmentLifecycleCallbacks(dialogLifecycleCallbacks, true)
        if (BackRecommendGate.canShowInSession()) {
            DramaRecommendPool.prefetch()
        }
        supportFragmentManager.setFragmentResultListener(BackRecommendDialogFragment.REQUEST_KEY, this) { _, result ->
            val target = BundleCompat.getParcelable(result, BackRecommendDialogFragment.RESULT_SHORT_PLAY, ShortPlay::class.java)
            // singleTop：必须先 finish，否则 startActivity 会复用当前页走 onNewIntent
            finish()
            target?.let { nextView<PangleDramaPlayActivity> { putExtra(GlobalConstants.EXTRA_KEY_SHORT_PLAY, it) } }
        }
        lifecycleScope.launch(Dispatchers.Main) {
            AdUtils.preloadUnlock()
            AdUtils.preloadReward()
            shortPlay?.let { item ->
                withContext(Dispatchers.IO) {
                    shortPlayHistory =
                        intent?.getParcelableExtra(GlobalConstants.EXTRA_KEY_DRAMA_HISTORY) ?: database.historyDao()
                            .getItemById(item.id.toString())
                    if (null != shortPlayHistory) {
                        val historyIndex = shortPlayHistory?.currentIndex ?: 1
                        currentIndex = maxOf(startIndex, historyIndex)
                        currentProgress =
                            if (startIndex > historyIndex) startProgress else shortPlayHistory?.currentProgress ?: 0
                    } else {
                        shortPlayHistory = DramaHistoryEntity(Gson().toJson(item),
                            item.id.toString(),
                            startIndex,
                            startProgress,
                            100,
                            System.currentTimeMillis())
                        val uid = database.historyDao().upsert(shortPlayHistory!!)
                        shortPlayHistory?.uid = uid
                        currentIndex = shortPlayHistory?.currentIndex ?: 1
                        currentProgress = shortPlayHistory?.currentProgress ?: 0
                    }
                    shortPlayCollect = database.collectDao().getItemById(item.id.toString())
                    episodeEntity = database.episodeDao().getItemById(item.id.toString())
                    if (null == episodeEntity) {
                        episodeEntity = DramaEpisodeEntity(dramaId = item.id.toString())
                        val uid = database.episodeDao().upsert(episodeEntity!!)
                        episodeEntity?.uid = uid
                    }
                }
                var isCollected = shortPlayCollect != null
                binding.imageCollect.imageTintList = ColorStateList.valueOf(if (isCollected) ContextCompat.getColor(
                    activity,
                    R.color.color_red) else Color.WHITE)
                binding.seekbar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = Unit
                    override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {
                        detailFragment?.setCurrentPlayTimeSeconds(seekBar?.progress ?: 0)
                        schedulePangleControlHide()
                    }
                })
                onProgressChanged = { progress, max ->
                    lifecycleScope.launch(Dispatchers.Main) {
                        if (progress == 0 && max == 0) {
                            binding.seekbar.max = 0
                            binding.seekbar.isInvisible = true
                        } else if (binding.seekbar.max != max) {
                            binding.seekbar.max = max
                            binding.seekbar.isVisible = true
                        }
                        binding.seekbar.setProgress(progress, false)
                    }
                }
                binding.textName.text = item.title ?: ""
                binding.textPlayEp.text = "Ep.${currentIndex} | Eps.${item.total}"
                val stateText = getString(
                    if (item.progressState == ShortPlay.PROGRESS_STATE_END) R.string.completed else R.string.drama_ongoing
                )
                val categoryText = item.categories?.firstOrNull()?.name?.takeIf { it.isNotBlank() }
                val metaText = listOfNotNull(stateText, categoryText, "Eps.${item.total}").joinToString(" · ")
                introController.bindDrama(
                    id = "pangle_${item.id}",
                    episode = currentIndex,
                    title = item.title.orEmpty(),
                    meta = metaText,
                    description = item.desc.orEmpty(),
                )
                binding.layoutPlayList.setOnClickListener {
                    episodeEntity?.let { data ->
                        detailFragment?.pausePlay()
                        showIndexSelectorDialog(item, currentIndex, data, onChoose = { index ->
                            detailFragment?.startPlayIndex(index)
                        }, onCancel = {
                            detailFragment?.startPlay()
                        })
                    }
                }
                binding.btnImmersive.setOnClickListener {
                    enterPangleImmersiveMode(manual = true)
                }
                binding.btnImmersiveExit.setOnClickListener {
                    exitPangleImmersiveMode(rescheduleHide = true)
                }
                binding.btnCollect.setOnClickListener {
                    isCollected = !isCollected
                    lifecycleScope.launch(Dispatchers.IO) {
                        if (isCollected) {
                            val newItem = DramaCollectEntity(item.toJson(), item.id.toString())
                            val uid = database.collectDao().upsert(newItem)
                            newItem.uid = uid
                            shortPlayCollect = newItem
                        } else {
                            shortPlayCollect?.let { database.collectDao().delete(it) }
                            shortPlayCollect = null
                        }
                        withContext(Dispatchers.Main) {
                            binding.imageCollect.imageTintList =
                                ColorStateList.valueOf(if (isCollected) ContextCompat.getColor(activity,
                                    R.color.color_red) else Color.WHITE)
                        }
                    }
                }
                renderPangleSpeed()
                binding.layoutImmersiveSpeed.setOnClickListener {
                    showPangleSpeedDialog()
                }
                binding.btnOwnMore.setOnClickListener {
                    showPangleMoreDialog()
                }
                onVideoInfoFetched = { _, _ -> }
                showDramaFragment(item)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun initSeekbarAnim() {
        binding.seekbar.setOnTouchListener { view, event ->
            controlViewHideJob?.cancel()
            when (event.action) {
                MotionEvent.ACTION_DOWN -> changeSeekbarSize(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> changeSeekbarSize(false)
            }
            false
        }
    }

    private fun changeSeekbarSize(isLarge: Boolean) {
        binding.seekbar.thumb =
            ContextCompat.getDrawable(activity, if (isLarge) R.drawable.seekbar_thum_large else R.drawable.seekbar_thum)
        binding.seekbar.progressDrawable =
            ContextCompat.getDrawable(activity, if (isLarge) R.drawable.seekbar_bg_large else R.drawable.seekbar_bg)
    }

    private fun showDramaFragment(shortPlay: ShortPlay) {
        val builder = PSSDK.DetailPageConfig.Builder()
        builder.hideLeftTopCloseAndTitle(false, PSSDK.ShortPlayDetailPageCloseListener {
            onBackActioned()
            return@ShortPlayDetailPageCloseListener true
        }).apply {
            displayBottomExtraView(false)
            startPlayIndex(currentIndex)
            startPlayAtTimeSeconds(currentProgress)
            enableAutoPlayNext(true)
            displayProgressBar(false)
            setVideoDisplayMode(TTVideoEngineInterface.IMAGE_LAYOUT_ASPECT_FILL)
            displayTextVisibility(PSSDK.DetailPageConfig.TEXT_POS_BOTTOM_TITLE, false)
            displayTextVisibility(PSSDK.DetailPageConfig.TEXT_POS_BOTTOM_DESC, false)
        }
        detailFragment =
            PSSDK.createDetailFragment(shortPlay, builder.build(), object : PSSDK.ShortPlayDetailPageListener {
                override fun onOverScroll(index: Int) = Unit
                override fun onProgressChange(shortPlay: ShortPlay?, index: Int, currentPlayTime: Int, duration: Int) {
                    onProgressChanged.invoke(currentPlayTime, duration)
                    shortPlay?.let { item ->
                        shortPlayHistory?.run {
                            dataJson = Gson().toJson(item)
                            currentIndex = index
                            currentProgress = currentPlayTime
                            maxProgress = duration
                            lastWatchTime = System.currentTimeMillis()
                        }
                    }
                    DramaPlayMetricsTracker.reportProgress(
                        source = "pangle",
                        dramaId = shortPlay?.id?.toString().orEmpty(),
                        dramaName = shortPlay?.title.orEmpty(),
                        episode = index,
                        progress = currentPlayTime.toLong(),
                        duration = duration.toLong(),
                    )
                }

                override fun onPlayFailed(e: PSSDK.ErrorInfo?): Boolean {
                    return false
                }

                override fun onShortPlayPlayed(p0: ShortPlay?, p1: Int, p2: EpisodeData?) {}

                @SuppressLint("SetTextI18n")
                override fun onItemSelected(position: Int,
                                            type: PSSDK.ShortPlayDetailPageListener.ItemType?,
                                            index: Int) {
                    controlViewHideJob?.cancel()
                    resolutions = null
                    currentResolution = null
                    onProgressChanged.invoke(0, 0)
                    currentIndex = index
                    lifecycleScope.launch(Dispatchers.Main) {
                        binding.textPlayEp.text = "Ep.${currentIndex} | Eps.${shortPlay.total}"
                        introController.onEpisodeSelected(index)
                    }
                    val lastEven = lastIsEven
                    val currentIsEven = index % 2 == 0
                    lastIsEven = currentIsEven
                    AdUtils.preloadUnlock()
                    if (!hasSelectedFirstEpisode) {
                        // 刚进入详情页落地首集，不算切集，不弹切集插屏广告
                        hasSelectedFirstEpisode = true
                        episodeEntity?.let { updateEpisodeData(shortPlay, it, index) }
                        return
                    }
                    val elapsedSinceEnterMs = if (pageEnteredAtMs > 0L) {
                        SystemClock.elapsedRealtime() - pageEnteredAtMs
                    } else {
                        Long.MAX_VALUE
                    }
                    if (elapsedSinceEnterMs < ENTER_PAGE_SWITCH_AD_GRACE_MS) {
                        episodeEntity?.let { updateEpisodeData(shortPlay, it, index) }
                        return
                    }
                    if (isOddGreaterThanRemote(index))
                        localEvent("ad_chance", hashMapOf("ad_pos_id" to "dlmsf_switch_int"))
                    if (AdUtils.isUnlockAdHaveCache()) {
                        if (isOddGreaterThanRemote(index)) {
                            showUnlockAd(index)
                        } else if (isForceShowAd) {
                            isForceShowAd = false
                            showUnlockAd(index)
                        } else {
                            if (lastEven && currentIsEven) isForceShowAd = true
                            episodeEntity?.let { updateEpisodeData(shortPlay, it, index) }
                        }
                    } else {
                        episodeEntity?.let { updateEpisodeData(shortPlay, it, index) }
                        if (index >= unlockIndex) {
                            isForceShowAd = true
                        }
                    }
                }

                fun isOddGreaterThanRemote(n: Int): Boolean {
                    return n >= unlockIndex && n % 2 == 1
                }

                fun showUnlockAd(index: Int) {
                    AdUtils.showUnlockAd(activity, adPosId = "dlmsf_switch_int", onAdDismissed = {
                        AdUtils.preloadUnlock()
                        episodeEntity?.let {
                            updateEpisodeData(shortPlay, it, index)
                        }
                    })
                }

                fun updateEpisodeData(shortPlay: ShortPlay, episodeEntity: DramaEpisodeEntity, chooseIndex: Int) {
                    lifecycleScope.launch(Dispatchers.IO) {
                        val newArr = episodeEntity.numbers.toMutableSet().apply { add(chooseIndex) }.toMutableList()
                        episodeEntity.numbers = newArr
                        database.episodeDao().updateItemById(shortPlay.id.toString(), newArr)
                    }
                }

                override fun onVideoPlayStateChanged(shortPlay: ShortPlay?, index: Int, playbackState: Int) {
                    if (PSSDK.PLAYBACK_STATE_PAUSE == playbackState && shortPlayHistory != null) {
                        shortPlayHistory?.let {
                            lifecycleScope.launch(Dispatchers.IO) {
                                database.historyDao().upsert(it)
                            }
                        }
                    }
                    when (playbackState) {
                        PSSDK.PLAYBACK_STATE_PAUSE -> {
                            backRecommendWatchTimer.onPlayingChanged(false)
                            HelperRewardShow.pauseMoneyProgress()
                            MoneyCacheHelper.stopWatchVideo()
                            controlViewHideJob?.cancel()
                            val keepImmersive = isImmersiveMode &&
                                dialogNum <= 0 &&
                                SystemClock.elapsedRealtime() < autoAdvanceInImmersiveUntilMs
                            if (!keepImmersive) {
                                exitPangleImmersiveMode(rescheduleHide = false)
                                changeSeekbarSize(true)
                            }
                        }

                        PSSDK.PLAYBACK_STATE_PLAY -> {
                            backRecommendWatchTimer.onPlayingChanged(true)
                            HelperRewardShow.playMoneyProgress()
                            MoneyCacheHelper.startWatchVideo()
                            changeSeekbarSize(false)
                            autoAdvanceInImmersiveUntilMs = 0L
                            if (!isImmersiveMode) {
                                schedulePangleControlHide()
                            }
                        }
                    }
                }

                override fun onVideoPlayCompleted(shortPlay: ShortPlay?, index: Int) {
                    backRecommendWatchTimer.onPlayingChanged(false)
                    MoneyCacheHelper.stopWatchVideo()
                    HelperRewardShow.pauseMoneyProgress()
                    val hasNextEpisode = index < (shortPlay?.total ?: 0)
                    if (isImmersiveMode && hasNextEpisode) {
                        // 自动续播下一集期间维持沉浸式，避免播完切换瞬间闪出控制栏
                        autoAdvanceInImmersiveUntilMs = SystemClock.elapsedRealtime() + 2_500L
                    } else if (!hasNextEpisode) {
                        exitPangleImmersiveMode(rescheduleHide = false)
                    }
                }

                override fun onEnterImmersiveMode() = Unit
                override fun onExitImmersiveMode() = Unit

                override fun isNeedBlock(shortPlay: ShortPlay?, index: Int): Boolean = false

                override fun showAdIfNeed(shortPlay: ShortPlay?, p1: Int, p2: PSSDK.ShortPlayBlockResultListener?) =
                    Unit

                override fun onVideoInfoFetched(shortPlay: ShortPlay?,
                                                index: Int,
                                                videoPlayInfo: PSSDK.VideoPlayInfo?) {
                    resolutions = videoPlayInfo?.supportResolutions
                    currentResolution = videoPlayInfo?.currentResolution
                    onVideoInfoFetched.invoke(resolutions, currentResolution)
                }

                override fun onObtainPlayerControlViews(): List<View?>? = null

            })
        if (detailFragment == null) {
            showToast(R.string.play_failed_please_try_again)
            return
        }
        // 可能在 Activity 状态已保存（onSaveInstanceState 之后）时被调用，直接 commit() 会抛 IllegalStateException
        // 先检查 Activity 状态，再使用 commitAllowingStateLoss 防止崩溃
        if (isFinishing || isDestroyed) {
            return
        }
        supportFragmentManager.beginTransaction()
            .add(R.id.fragment_container, detailFragment!!)
            .show(detailFragment!!)
            .commitAllowingStateLoss()
    }

    override fun onPause() {
        backRecommendWatchTimer.onPlayingChanged(false)
        introController.onPause()
        super.onPause()
        if (pageResumeAtMs > 0L) {
            val staySec = ((System.currentTimeMillis() - pageResumeAtMs) / 1000L).toInt().coerceAtLeast(0)
            if (staySec > 0) {
                localEvent("drame_page_stay", hashMapOf("stay_times" to staySec))
            }
        }
        pageResumeAtMs = 0L
        shortPlayHistory?.let {
            lifecycleScope.launch(Dispatchers.IO) {
                database.historyDao().upsert(it)
            }
        }
    }

    private fun schedulePangleControlHide() {
        controlViewHideJob?.cancel()
        if (isImmersiveMode || introController.isExpandedNow) return
        val delayMs = if (!hasCompletedInitialLongHide && introController.isFeaturedPeriod) 12_000L else 5_000L
        controlViewHideJob = lifecycleScope.launch(Dispatchers.Main) {
            delay(delayMs)
            enterPangleImmersiveMode(manual = false)
        }
    }

    private fun enterPangleImmersiveMode(manual: Boolean = false) {
        controlViewHideJob?.cancel()
        hasCompletedInitialLongHide = true
        isImmersiveMode = true
        binding.groupControl.visibility = View.INVISIBLE
        binding.layoutPlayList.visibility = View.VISIBLE
        introController.onControlsVisibilityChanged(visible = false, dropOffsetPx = 0f, forceHide = manual)
        syncBottomScrimVisibility()
        setImmersiveExitVisible(true)
    }

    private fun exitPangleImmersiveMode(rescheduleHide: Boolean = false) {
        controlViewHideJob?.cancel()
        isImmersiveMode = false
        autoAdvanceInImmersiveUntilMs = 0L
        binding.groupControl.visibility = View.VISIBLE
        introController.onControlsVisibilityChanged(visible = true, dropOffsetPx = 0f)
        syncBottomScrimVisibility()
        setImmersiveExitVisible(false)
        if (rescheduleHide) {
            schedulePangleControlHide()
        }
    }

    private fun formatSpeedLabel(value: Float): String = "${value.toString().removeSuffix(".0")}x"

    private fun renderPangleSpeed() {
        binding.tvImmersiveSpeed.text = formatSpeedLabel(currentSpeed)
    }

    private fun optionSheetHeightPx(): Int {
        val totalHeight = binding.root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val minHeight = (164f * resources.displayMetrics.density).toInt()
        return (totalHeight * 0.20f).toInt().coerceAtLeast(minHeight).coerceAtMost((totalHeight * 0.32f).toInt())
    }

    private fun moreSheetHeightPx(hasQuality: Boolean): Int {
        if (!hasQuality) return optionSheetHeightPx()
        val totalHeight = binding.root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val minHeight = (228f * resources.displayMetrics.density).toInt()
        return (totalHeight * 0.28f).toInt().coerceAtLeast(minHeight).coerceAtMost((totalHeight * 0.36f).toInt())
    }

    private fun showPangleSpeedDialog() {
        showOwnOptionBottomSheet(
            titleRes = R.string.speed,
            labels = speedArr.map(::formatSpeedLabel),
            checkedIndex = speedArr.indexOf(currentSpeed).coerceAtLeast(0),
            sheetHeightPx = optionSheetHeightPx(),
            dimBehind = true,
            onSelect = { which ->
                currentSpeed = speedArr.getOrNull(which) ?: 1.0f
                renderPangleSpeed()
                detailFragment?.setVideoSpeed(currentSpeed)
            },
        )
    }

    private fun showPangleMoreDialog() {
        val resList = resolutions?.toList().orEmpty()
        val resLabels = resList.map { it.toString(VideoRef.TYPE_VIDEO) }
        val checkedResIndex = currentResolution?.let { cur -> resList.indexOf(cur) } ?: -1
        showPlaybackMoreBottomSheet(
            speedLabels = speedArr.map(::formatSpeedLabel),
            checkedSpeedIndex = speedArr.indexOf(currentSpeed).coerceAtLeast(0),
            qualityLabels = resLabels,
            checkedQualityIndex = checkedResIndex,
            sheetHeightPx = moreSheetHeightPx(resLabels.isNotEmpty()),
            dimBehind = true,
            onSelectSpeed = { which ->
                currentSpeed = speedArr.getOrNull(which) ?: 1.0f
                renderPangleSpeed()
                detailFragment?.setVideoSpeed(currentSpeed)
            },
            onSelectQuality = { which ->
                val picked = resList.getOrNull(which) ?: return@showPlaybackMoreBottomSheet
                currentResolution = picked
                detailFragment?.setResolution(picked)
            },
        )
    }

    private fun setImmersiveExitVisible(visible: Boolean) {
        val target = binding.btnImmersiveExit
        target.animate().cancel()
        if (visible) {
            if (!target.isVisible) {
                target.alpha = 0f
                target.isVisible = true
                target.animate().alpha(0.72f).setDuration(180L).start()
            } else {
                target.alpha = 0.72f
            }
        } else {
            target.isVisible = false
            target.alpha = 0.72f
        }
    }

    private fun syncBottomScrimVisibility() {
        val controlsVisible = binding.groupControl.visibility == View.VISIBLE
        val introVisible = binding.layoutDramaIntro.isVisible
        binding.ownControlsScrim.isVisible = controlsVisible || introVisible
    }

    private fun bindClick() {
        AnimViewHelper.applyPressBounceEffect(binding.layoutTop)
        binding.layoutTop.setOnClickListener {
            localEvent("earn_banner_c", hashMapOf("from" to "drama"))
            TaskInfoDialogFragment().show(supportFragmentManager, "task_fragment")
        }
        registerLV()
    }

    private val spineHelper = SpineHelper()

    private fun registerLV() {
        showBubbleTips.observe(this, { pair ->
            // pair.second 是“预计消失时间”(未来时间戳)，剩余时间太短就不展示
            if (System.currentTimeMillis() - pair.second > 1500) return@observe
            binding.tipsBubble.setTextAndDismiss(pair)
        })
        HelperRewardShow.numProgress.observe(this, {
            binding.progressPrice.progress = it
        })
        HelperRewardShow.numTime.observe(this, {
            binding.tvTipsNum.text = it
        })
        HelperRewardShow.nextRewordType.observe(this, {
            when (it) {
                1 -> {
                    spineHelper.addViewMoney2(binding.layoutAnim, this)
                }

                else -> {
                    spineHelper.addViewMoney1(binding.layoutAnim, this)
                }
            }
        })
        HelperRewardShow.curGetMoneyAnimLiveData.observe(this, {
            binding.tvCurMoney.text = it
        })
        HelperRewardShow.registerConDialog(activity)
        HelperRewardShow.registerGetMoney(activity)
        HelperRewardShow.observeFlyMoney(
            owner = this,
            startViewProvider = { binding.layoutPriceProgress },
            targetViewProvider = { binding.iv1 },
            capsuleViewProvider = { binding.layoutTop },
            balanceTextViewProvider = { binding.tvCurMoney },
        )
    }

    override fun onResume() {
        super.onResume()
        introController.onResume()
        pageResumeAtMs = System.currentTimeMillis()
        dialogNum = DialogFragmentDisplayHelper.countShowingPauseDialogFragments(supportFragmentManager)
        localEvent("drame_page")
        AdUtils.run {
            preloadUnlock()
            preloadReward()
        }
        reStartPlay()
    }

    private fun reStartPlay() {
        if (getActivityState() && dialogNum <= 0) {
            detailFragment?.startPlay()
        }
    }

    override fun onBackActioned() {
        if (isCheckingBackRecommend) return
        val current = shortPlay ?: return finish()
        if (supportFragmentManager.findFragmentByTag(BackRecommendDialogFragment.TAG) != null) return
        if (!BackRecommendGate.shouldShow(backRecommendWatchTimer)) {
            return finish()
        }
        isCheckingBackRecommend = true
        lifecycleScope.launch(Dispatchers.Main) {
            val list = DramaRecommendPool.pickBackRecommend(current.id)
            isCheckingBackRecommend = false
            if (isFinishing || isDestroyed) return@launch
            if (list.isEmpty() || supportFragmentManager.isStateSaved || !BackRecommendGate.canShowInSession()) {
                finish()
            } else {
                BackRecommendGate.markShown()
                BackRecommendDialogFragment.newInstance(list).show(supportFragmentManager, BackRecommendDialogFragment.TAG)
            }
        }
    }

    /** 停止播放与收益计时，打开主界面提现 Tab 并关闭当前播放页 */
    fun stopPlaybackAndOpenWallet() {
        MoneyCacheHelper.stopWatchVideo()
        HelperRewardShow.pauseMoneyProgress()
        detailFragment?.pausePlay()
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(GlobalConstants.EXTRA_KEY_OPEN_WALLET, true)
            }
        )
        finish()
    }

    override fun onDestroy() {
        introController.release()
        supportFragmentManager.unregisterFragmentLifecycleCallbacks(dialogLifecycleCallbacks)
        super.onDestroy()
    }

    override fun onStop() {
        backRecommendWatchTimer.onPlayingChanged(false)
        super.onStop()
        detailFragment?.pausePlay()
    }

    companion object {
        private const val ENTER_PAGE_SWITCH_AD_GRACE_MS = 15_000L
    }
}
