package com.sphere.shortvideos.activity

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.core.os.BundleCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.sphere.shortvideos.GlobalConstants
import com.sphere.shortvideos.R
import com.sphere.shortvideos.baseui.GenericBindActivity
import com.sphere.shortvideos.database
import com.sphere.shortvideos.database.DramaEpisodeEntity
import com.sphere.shortvideos.data.own.DramaEpisode
import com.sphere.shortvideos.data.own.EditionLookup
import com.sphere.shortvideos.data.own.OwnCatalog
import com.sphere.shortvideos.data.own.OwnCollectCountHelper
import com.sphere.shortvideos.data.own.OwnDramaCard
import com.sphere.shortvideos.data.own.OwnLibrary
import com.sphere.shortvideos.data.own.OwnPreloadCache
import com.sphere.shortvideos.databinding.ActivityDramaPlayPangleBinding
import com.sphere.shortvideos.databinding.LayoutOwnPlaybackPagerBinding
import com.sphere.shortvideos.dialogs.OwnBackRecommendDialogFragment
import com.sphere.shortvideos.dialogs.OwnBackRecommendation
import com.sphere.shortvideos.dialogs.TaskInfoDialogFragment
import com.sphere.shortvideos.dialogs.showOwnIndexSelectorDialog
import com.sphere.shortvideos.dialogs.showOwnOptionBottomSheet
import com.sphere.shortvideos.dialogs.showPlaybackMoreBottomSheet
import com.sphere.shortvideos.helper.DialogFragmentDisplayHelper
import com.sphere.shortvideos.helper.HelperRewardShow
import com.sphere.shortvideos.helper.ad.AdUtils
import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.logError
import com.sphere.shortvideos.unlockIndex
import com.sphere.shortvideos.playback.BackRecommendGate
import com.sphere.shortvideos.playback.DramaIntroOverlayController
import com.sphere.shortvideos.playback.DramaPlayMetricsTracker
import com.sphere.shortvideos.playback.ForYouWatchHelper
import com.sphere.shortvideos.playback.OwnPlaybackPager
import com.sphere.shortvideos.playback.OwnWatchRewards
import com.sphere.shortvideos.playback.SharedOwnPlayer
import com.sphere.shortvideos.playback.bindPlaybackSeek
import com.sphere.shortvideos.playback.defaultAutoQualityKey
import com.sphere.shortvideos.playback.isTrackingPlaybackSeek
import com.sphere.shortvideos.playback.playbackChoices
import com.sphere.shortvideos.playback.qualityKey
import com.sphere.shortvideos.playback.renderPlaybackSeek
import com.sphere.shortvideos.view.AnimViewHelper
import com.sphere.shortvideos.view.SpineHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class OwnDramaPlayActivity : GenericBindActivity<ActivityDramaPlayPangleBinding>() {
    override val binding by lazy { ActivityDramaPlayPangleBinding.inflate(layoutInflater) }

    private var playback: OwnPlaybackPager? = null
    private val rewards = OwnWatchRewards()
    private val spine = SpineHelper()
    private var card: OwnDramaCard? = null
    private var episodes = emptyList<DramaEpisode>()
    private var request: Job? = null
    private var collection: Job? = null
    private var controlHideJob: Job? = null
    private var speed = 1f
    private var quality: String? = null
    private var resumeEpisode = 0
    private var resumePosition = 0L
    private var collected = false
    private var episodeEntity: DramaEpisodeEntity? = null
    private var isForceShowAd = false
    private var lastIsEven = false
    private var hasSelectedFirstEpisode = false
    private var lastEpisodeSwitchAtMs = 0L
    private var pageEnteredAtMs = 0L
    private var pageResumeAtMs = 0L
    private var isCheckingBackRecommend = false
    private var backRecommendRequest: Deferred<List<OwnDramaCard>>? = null
    private val backRecommendWatchTimer = BackRecommendGate.WatchTimer()
    private var initialFrameRendered = false
    private var initialCover: String? = null
    private var adoptedImmediatelyKey: String? = null
    private var awaitingEnterWindowFocus = false
    private var returningToForYou = false
    private var switchingToOtherDrama = false
    private var preUnlockedBySelectorEpisode = -1
    private var pauseDialogCount = 0
    private var nonPausingSheetOpen = false
    private var isImmersiveMode = false
    private var manualImmersive = false
    private var pendingAutoAdvanceIndex = -1
    private var hasCompletedInitialLongHide = false
    private var activeNonPausingSheet: BottomSheetDialog? = null
    private var splitMarginAnimator: ValueAnimator? = null
    private val dialogLifecycleCallbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentCreated(fm: FragmentManager, f: Fragment, savedInstanceState: Bundle?) {
            super.onFragmentCreated(fm, f, savedInstanceState)
            if (HelperRewardShow.isPauseFragment(f)) {
                refreshPauseDialogState()
            }
        }

        override fun onFragmentViewDestroyed(fm: FragmentManager, f: Fragment) {
            if (HelperRewardShow.isPauseFragment(f)) {
                refreshPauseDialogState()
            }
        }
    }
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
                    controlHideJob?.cancel()
                } else {
                    scheduleControlHide()
                }
            },
        )
    }
    private val lookup by lazy {
        val id = intent.getStringExtra(ID)?.takeIf(String::isNotBlank) ?: return@lazy null
        if (intent.getBooleanExtra(BY_EDITION, false)) EditionLookup.ById(id)
        else EditionLookup.ByDrama(id, OwnCatalog.LANGUAGE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        resumeEpisode = savedInstanceState?.getInt(EPISODE) ?: intent.getIntExtra(EPISODE, 0)
        resumePosition = savedInstanceState?.getLong(POSITION) ?: intent.getLongExtra(POSITION, 0)
        speed = savedInstanceState?.getFloat(SPEED) ?: 1f
        quality = savedInstanceState?.getString(QUALITY)
        super.onCreate(savedInstanceState)
    }

    override fun initUI() {
        pageEnteredAtMs = SystemClock.elapsedRealtime()
        initialCover = intent.getStringExtra(COVER)
        val rawId = intent.getStringExtra(ID)?.takeIf(String::isNotBlank)
        val expectedEpisode = resumeEpisode.takeIf { it > 0 } ?: 1
        val expectedMediaKey = rawId?.let { "${it}_${expectedEpisode}" }
        val canSeamlessAdoptNow = expectedMediaKey != null &&
            SharedOwnPlayer.canAdoptCurrentStream(expectedMediaKey)

        if (canSeamlessAdoptNow) {
            adoptedImmediatelyKey = expectedMediaKey
            awaitingEnterWindowFocus = true
            val snap = SharedOwnPlayer.peekHandoffSnapshot(expectedMediaKey)
            if (snap != null) {
                binding.ownInitialPoster.setImageBitmap(snap)
                binding.ownInitialPoster.isVisible = true
                binding.ownInitialLoading.isVisible = false
            } else {
                showInitialPoster(loading = false)
            }
        } else {
            showInitialPoster(loading = true)
        }
        binding.fragmentContainer.updateLayoutParams<ConstraintLayout.LayoutParams> {
            bottomToTop = ConstraintSet.UNSET
            bottomToBottom = ConstraintSet.PARENT_ID
        }
        val pager = LayoutOwnPlaybackPagerBinding.inflate(layoutInflater, binding.fragmentContainer, true)
        playback = OwnPlaybackPager(
            ui = pager,
            onPage = ::showEpisode,
            onTap = { playback?.togglePause() },
            onPlaying = ::onPlaybackChanged,
            onEnded = ::advance,
            onRetry = ::retry,
            onFirstFrame = ::hideInitialPosterAfterFirstFrame,
            onPlaybackFailed = ::hideInitialPosterForError,
            onLeave = ::saveProgress,
            fillViewport = true,
        ).apply {
            setSpeed(speed)
            setQuality(quality)
            if (canSeamlessAdoptNow) {
                val adoptKey = checkNotNull(expectedMediaKey)
                // 0ms 零等待热接管：不等详情接口，先以单页占位直接把正在播的流热切到本页 TextureView
                setAllowed(true)
                replace(
                    listOf(OwnPlaybackPager.Page(initialCover, emptyList(), adoptKey)),
                    0,
                    resumePosition,
                )
            }
        }
        binding.ownBack.isVisible = true
        binding.ownBack.setOnClickListener { onBackActioned() }
        // 严禁把 groupControl 设为 GONE（否则 layout_options 折叠为 0x0 导致锚定其上的奖励浮标偏出右边界）
        binding.groupControl.visibility = if (canSeamlessAdoptNow) View.VISIBLE else View.INVISIBLE
        binding.layoutPlayList.visibility = if (canSeamlessAdoptNow) View.VISIBLE else View.INVISIBLE
        binding.layoutPriceProgress.isVisible = canSeamlessAdoptNow
        binding.tvTipsNum.isVisible = canSeamlessAdoptNow
        if (canSeamlessAdoptNow) {
            val totalFromIntent = intent.getIntExtra(TOTAL, 0)
            binding.textPlayEp.text = if (totalFromIntent > 0) {
                getString(R.string.own_episode_progress, expectedEpisode, totalFromIntent)
            } else {
                getString(R.string.own_episode_number, expectedEpisode)
            }
            binding.tvOwnImmersiveEp.text = "Ep.$expectedEpisode"
            intent.getStringExtra(TITLE)?.takeIf(String::isNotBlank)?.let {
                binding.textName.text = it
            }
            playback?.let { binding.seekbar.renderPlaybackSeek(it.position, it.duration) }
            syncBottomScrimVisibility()
        }
        binding.seekbar.bindPlaybackSeek(onTrackingChanged = { tracking ->
            if (tracking) showPlaybackControls() else scheduleControlHide()
        }) { playback?.seekTo(it) }
        binding.layoutPlayList.setOnClickListener { chooseEpisode() }
        binding.btnImmersive.setOnClickListener { enterImmersiveMode(manual = true) }
        binding.btnImmersiveExit.setOnClickListener {
            showPlaybackControls()
            scheduleControlHide()
        }
        binding.layoutImmersiveSpeed.setOnClickListener { chooseSpeed() }
        binding.btnOwnMore.setOnClickListener { openMoreSettingsSheet() }
        binding.btnCollect.setOnClickListener { toggleCollection() }
        binding.layoutPriceProgress.setOnClickListener {
            if (!supportFragmentManager.isStateSaved) {
                TaskInfoDialogFragment().show(supportFragmentManager, "own_task_info")
            }
        }
        AnimViewHelper.applyPressBounceEffect(binding.layoutTop)
        binding.layoutTop.setOnClickListener {
            localEvent("earn_banner_c", hashMapOf("from" to "drama"))
            if (!supportFragmentManager.isStateSaved) {
                TaskInfoDialogFragment().show(supportFragmentManager, "own_task_info")
            }
        }
        renderSpeed()
        supportFragmentManager.registerFragmentLifecycleCallbacks(dialogLifecycleCallbacks, true)
        observeRewards()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    playback?.let {
                        binding.seekbar.renderPlaybackSeek(it.position, it.duration)
                        reportEpisodeProgress(it.position, it.duration)
                    }
                    delay(250)
                }
            }
        }
        supportFragmentManager.setFragmentResultListener(
            OwnBackRecommendDialogFragment.REQUEST_KEY,
            this,
        ) { _, result ->
            val target = BundleCompat.getParcelable(
                result,
                OwnBackRecommendDialogFragment.RESULT_RECOMMENDATION,
                OwnBackRecommendation::class.java,
            )
            if (target == null) {
                prepareSeamlessReturnToForYou()
                finish()
            } else {
                switchingToOtherDrama = true
                finish()
                OwnDramaPlayActivity.open(
                    this,
                    target.lookup,
                    total = target.episodeCount,
                    cover = target.cover,
                )
            }
        }
        if (BackRecommendGate.canShowInSession()) {
            backRecommendRequest = lifecycleScope.async(Dispatchers.IO) {
                OwnCatalog.forYou(1)?.cards.orEmpty()
            }
        }
        AdUtils.preloadUnlock()
        AdUtils.preloadReward()
        loadDetail()
    }

    override fun onBackActioned() {
        if (isCheckingBackRecommend) return
        if (supportFragmentManager.findFragmentByTag(OwnBackRecommendDialogFragment.TAG) != null) return
        val current = card ?: run {
            prepareSeamlessReturnToForYou()
            return finish()
        }
        if (!BackRecommendGate.shouldShow(backRecommendWatchTimer)) {
            prepareSeamlessReturnToForYou()
            return finish()
        }
        isCheckingBackRecommend = true
        lifecycleScope.launch {
            val recommendations = runCatching {
                val candidates = backRecommendRequest?.await()
                    ?: withContext(Dispatchers.IO) { OwnCatalog.forYou(1)?.cards.orEmpty() }
                val filtered = candidates.filter { it.lookup != current.lookup }
                val prioritized = withContext(Dispatchers.IO) { ForYouWatchHelper.prioritizeOwn(filtered) }
                prioritized
                    .take(BACK_RECOMMEND_COUNT)
                    .map { it.toBackRecommendation() }
            }.getOrDefault(emptyList())
            isCheckingBackRecommend = false
            if (isFinishing || isDestroyed) return@launch
            if (recommendations.isEmpty() || supportFragmentManager.isStateSaved || !BackRecommendGate.canShowInSession()) {
                prepareSeamlessReturnToForYou()
                finish()
            } else {
                BackRecommendGate.markShown()
                playback?.suspendPlayback(true)
                OwnBackRecommendDialogFragment.newInstance(recommendations)
                    .show(supportFragmentManager, OwnBackRecommendDialogFragment.TAG)
            }
        }
    }

    /**
     * 准备无暂停返回 ForYou：
     * 1. 同步写入内存最新进度（供 ForYou onResume 0ms 读到新集数）；
     * 2. 开启跨 Activity 热交接窗口并抓取当前帧，详情页 onPause 不暂停播放器。
     */
    private fun prepareSeamlessReturnToForYou() {
        returningToForYou = true
        val active = playback ?: return
        val item = card
        val curIndex = active.pageIndex
        val ep = episodes.getOrNull(curIndex)?.number
        if (item != null && ep != null) {
            saveProgress(curIndex, active.position, active.duration)
            active.prepareHandoff("${item.id}_${ep}")
        } else {
            active.prepareHandoff(adoptedImmediatelyKey)
        }
    }

    private fun loadDetail() {
        val target = lookup ?: run { finish(); return }
        if (request?.isActive == true) return
        if (adoptedImmediatelyKey == null) {
            showInitialPoster(loading = true)
            playback?.showRequestState(true)
        }
        request = lifecycleScope.launch {
            var detail = OwnPreloadCache.getOrFetchDetail(target)
            if (detail == null && adoptedImmediatelyKey != null) {
                delay(1200L)
                detail = OwnPreloadCache.getOrFetchDetail(target)
            }
            if (detail == null) {
                hideInitialPosterForError()
                if (adoptedImmediatelyKey == null) {
                    playback?.showRequestState(false, OwnPlaybackPager.Notice.LOAD_FAILED)
                }
                return@launch
            }
            val edition = detail.edition
            val entries = detail.episodes.filter { (it.number ?: 0) > 0 }
                .distinctBy { it.number }.sortedBy { it.number }.map { episode ->
                    if (episode.number == 1 && episode.streams.isEmpty() && edition != null) {
                        episode.copy(streams = edition.firstEpisodeStreams)
                    } else episode
                }.toMutableList()
            if (entries.none { it.number == 1 } && !edition?.firstEpisodeStreams.isNullOrEmpty()) {
                entries.add(0, DramaEpisode(number = 1, streams = edition!!.firstEpisodeStreams))
            }
            if (entries.isEmpty()) {
                hideInitialPosterForError()
                playback?.showRequestState(false, OwnPlaybackPager.Notice.EMPTY_EPISODES)
                return@launch
            }
            val dramaCode = edition?.dramaCode?.takeIf(String::isNotBlank)
                ?: (target as? EditionLookup.ByDrama)?.dramaCode
            val editionId = edition?.editionId?.takeIf(String::isNotBlank)
                ?: (target as? EditionLookup.ById)?.editionId
            val identity = requireNotNull(dramaCode ?: editionId)
            val categoryText = edition?.tags?.firstOrNull()?.dimensions?.firstOrNull()?.tags?.firstOrNull()?.name
                ?.takeIf(String::isNotBlank)
            val item = OwnDramaCard(
                identity, dramaCode == null, edition?.title.orEmpty(), edition?.coverUrl ?: initialCover,
                edition?.episodeCount?.takeIf { it > 0 }
                    ?: intent.getIntExtra(TOTAL, 0).takeIf { it > 0 }
                    ?: entries.size,
                category = categoryText,
                description = edition?.synopsis,
            )
            episodeEntity = withContext(Dispatchers.IO) {
                database.episodeDao().getItemById(item.id) ?: DramaEpisodeEntity(item.id).also {
                    it.uid = database.episodeDao().upsert(it)
                }
            }
            val history = if (resumeEpisode == 0) OwnLibrary.history(item) else null
            val episode = resumeEpisode.takeIf { it > 0 } ?: history?.currentIndex ?: 1
            val exact = entries.indexOfFirst { it.number == episode }
            val finished = history != null && history.currentProgress >= history.maxProgress
            val start = when {
                exact < 0 -> 0
                finished && exact < entries.lastIndex -> exact + 1
                else -> exact
            }
            val position = when {
                exact < 0 || finished -> 0L
                resumeEpisode > 0 -> resumePosition
                else -> history?.currentProgress?.times(1000L) ?: 0L
            }
            card = item
            episodes = entries
            collected = OwnLibrary.isCollected(item)
            renderCollection()
            binding.textName.text = item.title
            val startEpisode = entries.getOrNull(start)?.number ?: episode
            val metaText = listOfNotNull(
                item.category?.takeIf(String::isNotBlank),
                (item.episodeCount ?: entries.size).takeIf { it > 0 }?.let { "Eps.$it" },
            ).joinToString(" · ")
            introController.bindDrama(
                id = "own_${item.id}",
                episode = startEpisode,
                title = item.title,
                meta = metaText,
                description = item.description.orEmpty(),
            )
            showPlaybackControls()
            binding.layoutPriceProgress.isVisible = true
            binding.tvTipsNum.isVisible = true
            initialCover = item.cover ?: initialCover
            if (!initialFrameRendered && adoptedImmediatelyKey == null) {
                renderInitialCover()
            }
            binding.ownInitialLoading.isVisible = false
            val allPages = entries.map { OwnPlaybackPager.Page(item.cover, it.streams, "${item.id}_${it.number ?: 0}") }
            val expectedKey = "${item.id}_${startEpisode}"
            if (adoptedImmediatelyKey == expectedKey) {
                // 原地补全前后剧集，不打断已热接管的正在播画面
                playback?.hydrateAroundActive(allPages, start, position)
                showEpisode(start)
            } else {
                playback?.replace(allPages, start, position)
            }
        }
    }

    private fun showInitialPoster(loading: Boolean) {
        if (initialFrameRendered) return
        renderInitialCover()
        binding.ownInitialPoster.isVisible = true
        binding.ownInitialLoading.isVisible = loading
    }

    private fun renderInitialCover() {
        Glide.with(binding.ownInitialPoster)
            .load(initialCover)
            .placeholder(android.R.color.black)
            .error(android.R.color.black)
            .into(binding.ownInitialPoster)
    }

    private fun hideInitialPosterAfterFirstFrame() {
        initialFrameRendered = true
        binding.ownInitialLoading.isVisible = false
        binding.ownInitialPoster.isVisible = false
    }

    private fun hideInitialPosterForError() {
        if (initialFrameRendered) return
        binding.ownInitialLoading.isVisible = false
        binding.ownInitialPoster.isVisible = false
    }

    private fun retry() {
        val active = playback ?: return
        val index = active.pageIndex
        val number = episodes.getOrNull(index)?.number
        if (number == null || !active.hasStreamError) {
            loadDetail()
            return
        }
        val target = card?.lookup ?: lookup ?: return
        if (request?.isActive == true) return
        val position = active.position
        active.showRequestState(true)
        request = lifecycleScope.launch {
            val updated = OwnCatalog.detail(target)
            if (active.pageIndex != index) return@launch
            val streams = updated?.episodes?.firstOrNull { it.number == number }?.streams
                ?.takeIf { it.isNotEmpty() }
                ?: updated?.edition?.firstEpisodeStreams?.takeIf { number == 1 }.orEmpty()
            if (streams.isEmpty()) active.retry() else {
                episodes = episodes.mapIndexed { i, episode -> if (i == index) episode.copy(streams = streams) else episode }
                active.updateStreams(index, streams, position, mediaKey = "${card?.id ?: ""}_${number}")
                renderEpisode(index)
            }
        }
    }

    private fun showEpisode(index: Int) {
        val episode = episodes.getOrNull(index)?.number ?: return
        val isAutoAdvance = pendingAutoAdvanceIndex == index
        pendingAutoAdvanceIndex = -1
        introController.onEpisodeSelected(episode)
        renderEpisode(index, keepImmersive = isAutoAdvance)
        handleEpisodeSelection(episode)
    }

    private fun renderEpisode(index: Int, keepImmersive: Boolean = false) {
        val episode = episodes.getOrNull(index)?.number ?: return
        binding.textPlayEp.text = getString(R.string.own_episode_progress, episode, card?.episodeCount ?: episodes.size)
        binding.tvOwnImmersiveEp.text = "Ep.$episode"
        binding.btnOwnMore.isEnabled = episodes.isNotEmpty()
        val curPos = playback?.position ?: 0L
        val curDur = playback?.duration ?: 0L
        binding.seekbar.renderPlaybackSeek(curPos, curDur)
        if (keepImmersive && isImmersiveMode && !nonPausingSheetOpen) {
            enterImmersiveMode(manual = manualImmersive)
        } else {
            showPlaybackControls()
        }
    }

    private fun handleEpisodeSelection(episode: Int) {
        if (preUnlockedBySelectorEpisode == episode) {
            preUnlockedBySelectorEpisode = -1
            lastIsEven = episode % 2 == 0
            hasSelectedFirstEpisode = true
            lastEpisodeSwitchAtMs = System.currentTimeMillis()
            AdUtils.preloadUnlock()
            AdUtils.preloadReward()
            return
        }
        val now = System.currentTimeMillis()
        if (!hasSelectedFirstEpisode) {
            // 刚进入详情页落地当前集，不算切集，不弹切集插屏广告
            hasSelectedFirstEpisode = true
            lastIsEven = episode % 2 == 0
            lastEpisodeSwitchAtMs = now
            AdUtils.preloadUnlock()
            unlockEpisode(episode)
            logError("OWN unlock skipped on initial page enter episode=$episode")
            return
        }

        val previousWasEven = lastIsEven
        val currentIsEven = episode % 2 == 0
        lastIsEven = currentIsEven
        AdUtils.preloadUnlock()

        val isContinuousSwipe = (now - lastEpisodeSwitchAtMs) <= CONTINUOUS_SWIPE_WINDOW_MS
        lastEpisodeSwitchAtMs = now

        val elapsedSinceEnterMs = if (pageEnteredAtMs > 0L) {
            SystemClock.elapsedRealtime() - pageEnteredAtMs
        } else {
            Long.MAX_VALUE
        }
        if (elapsedSinceEnterMs < ENTER_PAGE_SWITCH_AD_GRACE_MS) {
            logError("OWN unlock skipped within 15s enter grace (${elapsedSinceEnterMs}ms) episode=$episode")
            unlockEpisode(episode)
            return
        }

        val requiresUnlockAd = episode >= unlockIndex && episode % 2 == 1
        val hasUnlockAd = AdUtils.isUnlockAdHaveCache()
        logError(
            "OWN unlock select episode=$episode requiresAd=$requiresUnlockAd " +
                "hasCache=$hasUnlockAd forceAd=$isForceShowAd previousEven=$previousWasEven",
        )
        if (requiresUnlockAd) {
            localEvent("ad_chance", hashMapOf("ad_pos_id" to SWITCH_AD_POSITION))
        }

        val withinPopupCooldown = (now - HelperRewardShow.lastRewardPopupAdDismissMs) < POPUP_TO_SWITCH_AD_COOLDOWN_MS

        if (hasUnlockAd) {
            when {
                requiresUnlockAd -> {
                    if (withinPopupCooldown && !isContinuousSwipe) {
                        logError("OWN unlock deferred by 25s popup-ad cooldown episode=$episode")
                        isForceShowAd = true
                        unlockEpisode(episode)
                    } else {
                        showUnlockAd(episode)
                    }
                }
                isForceShowAd -> {
                    if (withinPopupCooldown && !isContinuousSwipe) {
                        logError("OWN forced unlock deferred by 25s popup-ad cooldown episode=$episode")
                        unlockEpisode(episode)
                    } else {
                        isForceShowAd = false
                        showUnlockAd(episode)
                    }
                }
                else -> {
                    if (previousWasEven && currentIsEven) isForceShowAd = true
                    unlockEpisode(episode)
                }
            }
        } else {
            unlockEpisode(episode)
            if (episode >= unlockIndex) isForceShowAd = true
        }
    }

    private fun showUnlockAd(episode: Int) {
        logError("OWN unlock show episode=$episode position=$SWITCH_AD_POSITION")
        playback?.setUserInputEnabled(false)
        playback?.suspendPlayback(true)
        AdUtils.showUnlockAd(
            this,
            adPosId = SWITCH_AD_POSITION,
            onAdShowed = {
                logError("OWN unlock shown episode=$episode")
            },
            onAdDismissed = {
                AdUtils.preloadUnlock()
                unlockEpisode(episode)
                playback?.setUserInputEnabled(true)
                playback?.suspendPlayback(false)
                logError("OWN unlock dismissed episode=$episode")
            },
        )
    }

    private fun unlockEpisode(episode: Int) {
        val entity = episodeEntity ?: return
        val updated = entity.numbers.toMutableSet().apply { add(episode) }.toMutableList()
        entity.numbers = updated
        logError("OWN unlock pass episode=$episode numbers=$updated")
        lifecycleScope.launch(Dispatchers.IO) {
            database.episodeDao().updateItemById(entity.dramaId, updated)
        }
        playback?.suspendPlayback(false)
    }

    private fun reportEpisodeProgress(position: Long, duration: Long) {
        val item = card ?: return
        val active = playback?.pageIndex ?: return
        val episode = episodes.getOrNull(active)?.number ?: return
        DramaPlayMetricsTracker.reportProgress(
            source = "own",
            dramaId = item.id,
            dramaName = item.title,
            episode = episode,
            progress = position,
            duration = duration,
        )
    }

    private fun onPlaybackChanged(isPlaying: Boolean) {
        syncRewardCounting(isPlaying)
        if (isPlaying) {
            if (!isImmersiveMode) scheduleControlHide()
        } else if (!isImmersiveMode || playback?.isUserPaused == true) {
            showPlaybackControls()
        }
    }

    private fun isPlaybackAllowedNow(): Boolean {
        if (!getActivityState()) return false
        if (pauseDialogCount > 0) return false
        return hasWindowFocus() || awaitingEnterWindowFocus || nonPausingSheetOpen
    }

    private fun refreshPauseDialogState() {
        binding.root.post {
            if (isFinishing || isDestroyed) return@post
            runCatching {
                pauseDialogCount = DialogFragmentDisplayHelper.countShowingPauseDialogFragments(supportFragmentManager)
                syncPlaybackAllowance()
            }
        }
    }

    private fun syncPlaybackAllowance() {
        playback?.setAllowed(isPlaybackAllowedNow())
        syncRewardCounting()
    }

    private fun syncRewardCounting(isPlayingOverride: Boolean? = null) {
        val activePlaying = isPlayingOverride ?: (playback?.isPlaying == true)
        val activelyWatching = activePlaying && isPlaybackAllowedNow()
        rewards.update(activelyWatching)
        backRecommendWatchTimer.onPlayingChanged(activelyWatching)
    }

    private fun showPlaybackControls() {
        controlHideJob?.cancel()
        if ((episodes.isEmpty() && adoptedImmediatelyKey == null) || nonPausingSheetOpen) return
        isImmersiveMode = false
        manualImmersive = false
        binding.groupControl.visibility = View.VISIBLE
        binding.layoutPlayList.visibility = View.VISIBLE
        introController.onControlsVisibilityChanged(visible = true, dropOffsetPx = 0f)
        syncBottomScrimVisibility()
        setImmersiveEpisodeVisible(false)
        setImmersiveExitVisible(false)
        setTopSpeedVisible(true)
    }

    private fun scheduleControlHide() {
        controlHideJob?.cancel()
        if (isImmersiveMode || nonPausingSheetOpen || introController.isExpandedNow ||
            binding.seekbar.isTrackingPlaybackSeek || playback?.isPlaying != true
        ) return
        val delayMs = if (!hasCompletedInitialLongHide && introController.isFeaturedPeriod) {
            FIRST_ENTRY_CONTROL_HIDE_DELAY_MS
        } else {
            CONTROL_HIDE_DELAY_MS
        }
        controlHideJob = lifecycleScope.launch {
            delay(delayMs)
            enterImmersiveMode(manual = false)
        }
    }

    private fun enterImmersiveMode(manual: Boolean = false) {
        if (nonPausingSheetOpen) return
        controlHideJob?.cancel()
        hasCompletedInitialLongHide = true
        isImmersiveMode = true
        manualImmersive = manual
        binding.groupControl.visibility = View.INVISIBLE
        // 沉浸式时保留底部剧集入口，与沉浸式退出按钮并排显示在底部
        binding.layoutPlayList.visibility = View.VISIBLE
        introController.onControlsVisibilityChanged(
            visible = false,
            dropOffsetPx = 0f,
            forceHide = manual,
        )
        syncBottomScrimVisibility()
        setImmersiveEpisodeVisible(true)
        setImmersiveExitVisible(true)
        setTopSpeedVisible(true)
    }

    private fun setTopSpeedVisible(visible: Boolean) {
        val shouldShow = visible && !nonPausingSheetOpen
        binding.layoutImmersiveSpeed.animate().cancel()
        binding.layoutImmersiveSpeed.isVisible = shouldShow
        binding.layoutImmersiveSpeed.alpha = 1f
        binding.btnOwnMore.animate().cancel()
        binding.btnOwnMore.isVisible = shouldShow
        binding.btnOwnMore.alpha = 1f
    }

    private fun setImmersiveExitVisible(visible: Boolean) {
        val target = binding.btnImmersiveExit
        val shouldShow = visible && !nonPausingSheetOpen && (episodes.isNotEmpty() || adoptedImmediatelyKey != null)
        target.animate().cancel()
        if (shouldShow) {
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
        binding.ownControlsScrim.isVisible = !nonPausingSheetOpen && (controlsVisible || introVisible)
    }

    private fun setImmersiveEpisodeVisible(visible: Boolean) {
        val target = binding.tvOwnImmersiveEp
        val shouldShow = visible && !nonPausingSheetOpen && episodes.isNotEmpty()
        target.animate().cancel()
        if (shouldShow) {
            if (!target.isVisible) {
                target.alpha = 0f
                target.isVisible = true
                target.animate().alpha(1f).setDuration(180L).start()
            } else {
                target.alpha = 1f
            }
        } else {
            target.isVisible = false
            target.alpha = 1f
        }
    }

    private fun advance() {
        val active = playback ?: return
        val next = active.pageIndex + 1
        if (next < episodes.size && isPlaybackAllowedNow()) {
            pendingAutoAdvanceIndex = next
            active.select(next)
        } else {
            pendingAutoAdvanceIndex = -1
            showPlaybackControls()
        }
    }

    private fun halfScreenSheetHeightPx(): Int {
        val totalHeight = binding.root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        return (totalHeight * 0.5f).toInt().coerceAtLeast(1)
    }

    private fun optionSheetHeightPx(): Int {
        val totalHeight = binding.root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val minHeight = (164f * resources.displayMetrics.density).toInt()
        return (totalHeight * 0.20f).toInt().coerceAtLeast(minHeight).coerceAtMost((totalHeight * 0.32f).toInt())
    }

    private fun moreSheetHeightPx(): Int {
        val totalHeight = binding.root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val minHeight = (228f * resources.displayMetrics.density).toInt()
        return (totalHeight * 0.28f).toInt().coerceAtLeast(minHeight).coerceAtMost((totalHeight * 0.36f).toInt())
    }

    private fun enterHalfScreenSheet(sheetHeightPx: Int) {
        activeNonPausingSheet?.setOnDismissListener(null)
        activeNonPausingSheet?.dismiss()
        activeNonPausingSheet = null
        nonPausingSheetOpen = true
        isImmersiveMode = false
        manualImmersive = false
        controlHideJob?.cancel()
        binding.groupControl.visibility = View.INVISIBLE
        binding.layoutPlayList.visibility = View.INVISIBLE
        binding.ownControlsScrim.isVisible = false
        binding.seekbar.visibility = View.INVISIBLE
        binding.layoutPriceProgress.visibility = View.INVISIBLE
        binding.tvTipsNum.visibility = View.INVISIBLE
        introController.setSuppressedBySheet(true)
        setImmersiveEpisodeVisible(false)
        setImmersiveExitVisible(false)
        setTopSpeedVisible(false)
        playback?.setFitMode(true)
        animateVideoBottomMargin(sheetHeightPx)
        syncPlaybackAllowance()
    }

    private fun exitHalfScreenSheet(resumeIfPaused: Boolean = false) {
        activeNonPausingSheet = null
        if (!nonPausingSheetOpen) return
        nonPausingSheetOpen = false
        if (resumeIfPaused) {
            // BottomSheet 关闭瞬间窗口焦点尚未回到 Activity，短暂宽限以确保立即可恢复播放
            awaitingEnterWindowFocus = true
        }
        binding.seekbar.visibility = View.VISIBLE
        binding.layoutPlayList.visibility = View.VISIBLE
        binding.layoutPriceProgress.visibility = View.VISIBLE
        binding.tvTipsNum.visibility = View.VISIBLE
        introController.setSuppressedBySheet(false)
        animateVideoBottomMargin(0) {
            if (!nonPausingSheetOpen) {
                playback?.setFitMode(false)
            }
        }
        syncPlaybackAllowance()
        if (resumeIfPaused) {
            playback?.resumeIfPaused()
        }
        showPlaybackControls()
        if (playback?.isPlaying == true || resumeIfPaused) {
            scheduleControlHide()
        }
        syncBottomScrimVisibility()
    }

    private fun animateVideoBottomMargin(targetMarginPx: Int, onEnd: (() -> Unit)? = null) {
        splitMarginAnimator?.cancel()
        val lp = binding.fragmentContainer.layoutParams as? ConstraintLayout.LayoutParams ?: run {
            onEnd?.invoke()
            return
        }
        val startMargin = lp.bottomMargin
        if (startMargin == targetMarginPx) {
            onEnd?.invoke()
            return
        }
        splitMarginAnimator = ValueAnimator.ofInt(startMargin, targetMarginPx).apply {
            duration = 240L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val value = anim.animatedValue as Int
                binding.fragmentContainer.updateLayoutParams<ConstraintLayout.LayoutParams> {
                    bottomMargin = value
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    onEnd?.invoke()
                }
            })
            start()
        }
    }

    private fun chooseEpisode() {
        val active = playback ?: return
        if (episodes.isEmpty()) {
            loadDetail()
            return
        }
        val currentEp = episodes.getOrNull(active.pageIndex)?.number ?: 1
        val total = (card?.episodeCount ?: episodes.size).coerceAtLeast(episodes.size)
        val sheetHeight = halfScreenSheetHeightPx()
        enterHalfScreenSheet(sheetHeight)
        activeNonPausingSheet = showOwnIndexSelectorDialog(
            title = card?.title.orEmpty(),
            description = card?.description.orEmpty(),
            totalEpisodes = total,
            currentEpisode = currentEp,
            episodeEntity = episodeEntity,
            sheetHeightPx = sheetHeight,
            onChoose = { chosenEpisode, requiresAd ->
                val targetIndex = episodes.indexOfFirst { it.number == chosenEpisode }
                if (targetIndex < 0) return@showOwnIndexSelectorDialog
                if (!requiresAd) {
                    val smooth = kotlin.math.abs(targetIndex - active.pageIndex) <= 1
                    active.select(targetIndex, smoothScroll = smooth)
                } else {
                    unlockAndJumpEpisodeByAd(chosenEpisode, targetIndex)
                }
            },
            onDismiss = { fromTouchOutside ->
                exitHalfScreenSheet(resumeIfPaused = fromTouchOutside)
            },
        )
    }

    /**
     * 选集点击后续未解锁集数：先展示广告，看完广告后再解锁并跳转到目标集数。
     */
    private fun unlockAndJumpEpisodeByAd(chosenEpisode: Int, targetIndex: Int) {
        val active = playback ?: return
        active.setUserInputEnabled(false)
        active.suspendPlayback(true)
        localEvent("ad_chance", hashMapOf("ad_pos_id" to SWITCH_AD_POSITION))
        logError("OWN selector jump ad episode=$chosenEpisode unlockCache=${AdUtils.isUnlockAdHaveCache()} rvCache=${AdUtils.isRewardAdHaveCache()}")

        val completeJump = {
            if (!isFinishing && !isDestroyed) {
                preUnlockedBySelectorEpisode = chosenEpisode
                unlockEpisode(chosenEpisode)
                active.setUserInputEnabled(true)
                active.suspendPlayback(false)
                val smooth = kotlin.math.abs(targetIndex - active.pageIndex) <= 1
                active.select(targetIndex, smoothScroll = smooth)
            }
        }
        val cancelJump = {
            if (!isFinishing && !isDestroyed) {
                active.setUserInputEnabled(true)
                active.suspendPlayback(false)
            }
        }

        when {
            AdUtils.isUnlockAdHaveCache() -> {
                AdUtils.showUnlockAd(
                    this,
                    adPosId = SWITCH_AD_POSITION,
                    onAdDismissed = {
                        AdUtils.preloadUnlock()
                        completeJump()
                    },
                )
            }

            AdUtils.isRewardAdHaveCache() -> {
                AdUtils.showRvAd(
                    this,
                    adPosId = SWITCH_AD_POSITION,
                    dismiss = { isRewarded ->
                        if (isRewarded) {
                            completeJump()
                        } else {
                            cancelJump()
                        }
                    },
                )
            }

            else -> {
                AdUtils.preloadUnlock()
                AdUtils.preloadReward()
                completeJump()
            }
        }
    }

    private fun chooseSpeed() {
        val speeds = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
        val sheetHeight = optionSheetHeightPx()
        enterHalfScreenSheet(sheetHeight)
        activeNonPausingSheet = showOwnOptionBottomSheet(
            titleRes = R.string.speed,
            labels = speeds.map(::speedName),
            checkedIndex = speeds.indexOf(speed),
            sheetHeightPx = sheetHeight,
            onSelect = { index ->
                speed = speeds[index]
                playback?.setSpeed(speed)
                renderSpeed()
            },
            onDismiss = { fromTouchOutside ->
                exitHalfScreenSheet(resumeIfPaused = fromTouchOutside)
            },
        )
    }

    private fun openMoreSettingsSheet() {
        val index = playback?.pageIndex ?: return
        val speeds = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
        val options = listOf(null) + qualityOptions(index)
        val autoKey = episodes.getOrNull(index)?.streams.orEmpty().defaultAutoQualityKey()
        val autoLabel = if (autoKey != null) {
            "${getString(R.string.own_quality_auto)} (${qualityName(autoKey)})"
        } else {
            getString(R.string.own_quality_auto)
        }
        val qualityLabels = options.map { it?.let(::qualityName) ?: autoLabel }
        val sheetHeight = moreSheetHeightPx()
        enterHalfScreenSheet(sheetHeight)
        activeNonPausingSheet = showPlaybackMoreBottomSheet(
            speedLabels = speeds.map(::speedName),
            checkedSpeedIndex = speeds.indexOf(speed).coerceAtLeast(0),
            qualityLabels = qualityLabels,
            checkedQualityIndex = options.indexOf(quality).coerceAtLeast(0),
            sheetHeightPx = sheetHeight,
            onSelectSpeed = { selected ->
                speed = speeds[selected]
                playback?.setSpeed(speed)
                renderSpeed()
            },
            onSelectQuality = { selected ->
                quality = options[selected]
                playback?.setQuality(quality)
                renderEpisode(index, keepImmersive = isImmersiveMode)
            },
            onDismiss = { fromTouchOutside ->
                exitHalfScreenSheet(resumeIfPaused = fromTouchOutside)
            },
        )
    }

    private fun qualityOptions(index: Int): List<String> =
        episodes.getOrNull(index)?.streams.orEmpty()
            .filter { listOf(it).playbackChoices(null).isNotEmpty() }
            .mapNotNull { it.qualityKey }
            .distinct()
            .sortedByDescending { it.toIntOrNull() ?: 0 }

    private fun qualityName(key: String) =
        key.toIntOrNull()?.let { getString(R.string.own_resolution_height, it) } ?: key

    private fun speedName(value: Float) = "${value.toString().removeSuffix(".0")}x"

    private fun renderSpeed() {
        binding.tvImmersiveSpeed.text = speedName(speed)
    }

    private fun toggleCollection() {
        val item = card ?: return
        if (collection?.isActive == true) return
        collection = lifecycleScope.launch {
            collected = OwnLibrary.toggleCollection(item)
            renderCollection()
            OwnCollectCountHelper.playCollectToggleAnim(binding.imageCollect, collected)
        }
    }

    private fun renderCollection() {
        binding.imageCollect.imageTintList = ColorStateList.valueOf(
            if (collected) ContextCompat.getColor(this, R.color.color_red) else Color.WHITE
        )
        val item = card
        binding.textCollect.text = if (item != null) {
            OwnCollectCountHelper.formatDramaCount(item.id, collected)
        } else {
            getString(R.string.collect)
        }
    }

    private fun observeRewards() {
        HelperRewardShow.registerConDialog(this)
        HelperRewardShow.registerGetMoney(this)
        HelperRewardShow.showBubbleTips.observe(this) { pair ->
            if (System.currentTimeMillis() - pair.second > 1500) return@observe
            binding.tipsBubble.setTextAndDismiss(pair)
        }
        HelperRewardShow.curGetMoneyAnimLiveData.observe(this) { binding.tvCurMoney.text = it }
        HelperRewardShow.numProgress.observe(this) { binding.progressPrice.progress = it }
        HelperRewardShow.numTime.observe(this) { binding.tvTipsNum.text = it }
        HelperRewardShow.nextRewordType.observe(this) {
            if (it == 1) spine.addViewMoney2(binding.layoutAnim, this)
            else spine.addViewMoney1(binding.layoutAnim, this)
        }
        HelperRewardShow.observeFlyMoney(
            owner = this,
            startViewProvider = { binding.layoutPriceProgress },
            targetViewProvider = { binding.iv1 },
            capsuleViewProvider = { binding.layoutTop },
            balanceTextViewProvider = { binding.tvCurMoney },
        )
        spine.addViewMoney1(binding.layoutAnim, this)
    }

    private fun saveProgress(index: Int, position: Long, duration: Long) {
        val item = card ?: return
        val episode = episodes.getOrNull(index)?.number ?: return
        OwnLibrary.saveProgress(item, episode, position, duration)
    }

    private fun OwnDramaCard.toBackRecommendation() = OwnBackRecommendation(
        id = id,
        byEdition = byEdition,
        title = title,
        cover = cover,
        episodeCount = episodeCount,
        category = category,
        description = description,
    )

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) awaitingEnterWindowFocus = false
        syncPlaybackAllowance()
    }

    override fun onResume() {
        super.onResume()
        introController.onResume()
        pageResumeAtMs = System.currentTimeMillis()
        pauseDialogCount = DialogFragmentDisplayHelper.countShowingPauseDialogFragments(supportFragmentManager)
        syncPlaybackAllowance()
        localEvent("drame_page")
        AdUtils.preloadUnlock()
        AdUtils.preloadReward()
    }

    override fun onPause() {
        awaitingEnterWindowFocus = false
        introController.onPause()
        if (pageResumeAtMs > 0L) {
            val staySec = ((System.currentTimeMillis() - pageResumeAtMs) / 1000L).toInt().coerceAtLeast(0)
            if (staySec > 0) {
                localEvent("drame_page_stay", hashMapOf("stay_times" to staySec))
            }
        }
        pageResumeAtMs = 0L
        showPlaybackControls()
        playback?.let {
            if (isFinishing && !returningToForYou && !switchingToOtherDrama) {
                // 系统手势/物理返回直接 finish 时同样开启无暂停热交接
                prepareSeamlessReturnToForYou()
            }
            it.setAllowed(false)
            if (!returningToForYou) {
                it.clearPendingPreload()
            }
            saveProgress(it.pageIndex, it.position, it.duration)
        }
        rewards.update(false)
        backRecommendWatchTimer.onPlayingChanged(false)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        val active = playback
        val current = active?.let { episodes.getOrNull(it.pageIndex)?.number }
        outState.putInt(EPISODE, current ?: resumeEpisode)
        outState.putLong(POSITION, if (current != null) active.position else resumePosition)
        outState.putFloat(SPEED, speed)
        outState.putString(QUALITY, quality)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        supportFragmentManager.unregisterFragmentLifecycleCallbacks(dialogLifecycleCallbacks)
        splitMarginAnimator?.cancel()
        splitMarginAnimator = null
        activeNonPausingSheet?.setOnDismissListener(null)
        activeNonPausingSheet?.dismiss()
        activeNonPausingSheet = null
        nonPausingSheetOpen = false
        introController.release()
        playback?.release()
        playback = null
        super.onDestroy()
    }

    companion object {
        private const val CONTROL_HIDE_DELAY_MS = 5000L
        private const val FIRST_ENTRY_CONTROL_HIDE_DELAY_MS = 12000L
        private const val ENTER_PAGE_SWITCH_AD_GRACE_MS = 15_000L
        private const val POPUP_TO_SWITCH_AD_COOLDOWN_MS = 25_000L
        private const val CONTINUOUS_SWIPE_WINDOW_MS = 4_000L
        private const val SWITCH_AD_POSITION = "dlmsf_switch_int"
        private const val BACK_RECOMMEND_COUNT = 10
        private const val ID = "own_id"
        private const val BY_EDITION = "own_edition_id"
        private const val EPISODE = "own_episode"
        private const val POSITION = "own_position_ms"
        private const val TOTAL = "own_total"
        private const val COVER = "own_cover"
        private const val TITLE = "own_title"
        private const val SPEED = "own_speed"
        private const val QUALITY = "own_quality"

        fun open(
            context: Context,
            lookup: EditionLookup,
            episode: Int = 0,
            position: Long = 0,
            total: Int? = null,
            cover: String? = null,
            title: String? = null,
        ) {
            val id = when (lookup) {
                is EditionLookup.ById -> lookup.editionId
                is EditionLookup.ByDrama -> lookup.dramaCode
            }
            context.startActivity(Intent(context, OwnDramaPlayActivity::class.java)
                .putExtra(ID, id)
                .putExtra(BY_EDITION, lookup is EditionLookup.ById)
                .putExtra(EPISODE, episode)
                .putExtra(POSITION, position)
                .putExtra(TOTAL, total ?: 0)
                .putExtra(COVER, cover)
                .putExtra(TITLE, title))
        }

    }
}
