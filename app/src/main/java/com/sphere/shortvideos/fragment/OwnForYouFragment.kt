package com.sphere.shortvideos.fragment

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.core.os.bundleOf
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.sphere.shortvideos.R
import com.sphere.shortvideos.activity.MainActivity
import com.sphere.shortvideos.activity.OwnDramaPlayActivity
import com.sphere.shortvideos.baseui.GenericFragment
import com.sphere.shortvideos.data.own.OwnCatalog
import com.sphere.shortvideos.data.own.OwnCatalogPage
import com.sphere.shortvideos.data.own.OwnCollectCountHelper
import com.sphere.shortvideos.data.own.OwnDramaCard
import com.sphere.shortvideos.data.own.OwnLibrary
import com.sphere.shortvideos.data.own.OwnPreloadCache
import com.sphere.shortvideos.databinding.FragmentPangleVideoContainerBinding
import com.sphere.shortvideos.databinding.LayoutOwnPlaybackPagerBinding
import com.sphere.shortvideos.dialogs.WelcomeBonusDialogFragment
import com.sphere.shortvideos.helper.HelperRewardShow
import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.helper.mmkv.MMKVRepository
import com.sphere.shortvideos.playback.DramaPlayMetricsTracker
import com.sphere.shortvideos.playback.ForYouWatchHelper
import com.sphere.shortvideos.playback.OwnPlaybackPager
import com.sphere.shortvideos.playback.OwnWatchRewards
import com.sphere.shortvideos.playback.SharedOwnPlayer
import com.sphere.shortvideos.playback.bindPlaybackSeek
import com.sphere.shortvideos.playback.renderPlaybackSeek
import com.sphere.shortvideos.view.SpineHelper
import com.sphere.shortvideos.view.initView
import com.sphere.shortvideos.view.refreshViewTagMoney
import com.sphere.shortvideos.vm.MainViewModel
import com.sphere.shortvideos.vm.OwnCatalogViewModel
import com.sphere.shortvideos.vm.OwnHomeViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class OwnForYouFragment : GenericFragment<FragmentPangleVideoContainerBinding>() {
    private val catalog by viewModels<OwnCatalogViewModel>()
    private val main by activityViewModels<MainViewModel>()
    private val homeHeader by activityViewModels<OwnHomeViewModel>()
    private val homeCatalog by activityViewModels<OwnCatalogViewModel>()
    private val rewards = OwnWatchRewards()
    private val spine = SpineHelper()
    private var player: OwnPlaybackPager? = null
    private var cards = emptyList<OwnDramaCard>()
    private var selected = -1
    private var lastPrefetchIndex = -1
    private var guideVisible = false
    private var navigating = false
    private var syncingDetailReturn = false
    private var awaitingReturnWindowFocus = false
    private var previewWork: Job? = null
    private var episodeResolveWork: Job? = null
    private var nextCardPrefetchWork: Job? = null
    private var collectionWork: Job? = null
    private var fingerAnimator: ObjectAnimator? = null
    private var homePreloadRequested = false
    private var activeEpisode = 1
    private var activeStartPositionMs = 0L
    private var playSegmentStartMs = 0L
    private var accumulatedPlayMs = 0L
    private var hasSavedForYou3s = false
    private val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
        if (hasFocus) awaitingReturnWindowFocus = false
        syncPlay()
    }

    override fun bindView(inflater: LayoutInflater, container: ViewGroup?) =
        FragmentPangleVideoContainerBinding.inflate(inflater, container, false)

    override fun initUI() {
        val pager = LayoutOwnPlaybackPagerBinding.inflate(layoutInflater, binding.fragmentContainer, true)
        player = OwnPlaybackPager(
            ui = pager,
            onPage = ::showCard,
            onTap = { player?.togglePause() },
            onPlaying = ::onPlaying,
            onEnded = ::finishPreview,
            onRetry = ::retry,
            onLeave = ::onLeaveCard,
            fillViewport = true,
        )
        binding.root.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        binding.layoutPlayList.setOnClickListener { openPreview() }
        binding.textName.setOnClickListener { openPreview() }
        binding.btnCollect.setOnClickListener { toggleCollection() }
        binding.ivFirstGuide.setOnClickListener { claimWelcome() }
        binding.ivFingerAnim.setOnClickListener { claimWelcome() }
        binding.seekbar.bindPlaybackSeek { player?.seekTo(it) }
        (activity as? MainActivity)?.let { binding.layoutMoney.initView(it, "for_you") }
        spine.addViewMoney1(binding.layoutAnim, requireContext())
        setContentControls(false)
        registerGuide()
        observeState()
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    player?.let { p ->
                        val pos = p.position
                        val dur = p.duration
                        binding.seekbar.renderPlaybackSeek(pos, dur)
                        val card = cards.getOrNull(selected)
                        if (card != null && p.pageIndex == selected) {
                            DramaPlayMetricsTracker.reportProgress(
                                source = "own",
                                dramaId = card.id,
                                dramaName = card.title,
                                episode = activeEpisode,
                                progress = pos,
                                duration = dur,
                            )
                            checkAndRecordForYouWatch3s(card, pos, dur)
                        }
                    }
                    delay(250)
                }
            }
        }
        if (catalog.state.value?.loaded != true) load(refresh = true)
    }

    private fun observeState() {
        catalog.state.observe(viewLifecycleOwner) { state ->
            if (state.cards != cards) {
                val pages = state.cards.map { OwnPlaybackPager.Page(it.cover, it.firstEpisodeStreams, mediaKey(it.id, 1)) }
                val append = cards.isNotEmpty() && state.cards.take(cards.size) == cards
                val previousSize = cards.size
                cards = state.cards
                if (append) player?.append(pages.drop(previousSize)) else {
                    selected = -1
                    lastPrefetchIndex = -1
                    player?.replace(pages)
                }
            }
            if (cards.isEmpty()) {
                setContentControls(false)
                player?.showRequestState(state.loading, when {
                    state.failed -> OwnPlaybackPager.Notice.LOAD_FAILED
                    state.loaded && !state.loading -> OwnPlaybackPager.Notice.EMPTY_FEED
                    else -> null
                })
            } else if (!state.loading && !state.failed) {
                preloadHome()
                prefetch()
            }
        }
        main.shouldPauseVideoByDialog.observe(viewLifecycleOwner) { syncPlay() }
        main.numProgress.observe(viewLifecycleOwner) { binding.progressPrice.progress = it }
        main.numTime.observe(viewLifecycleOwner) { binding.tvTipsNum.text = it }
        main.nextRewordType.observe(viewLifecycleOwner) {
            if (it == 1) spine.addViewMoney2(binding.layoutAnim, requireContext())
            else spine.addViewMoney1(binding.layoutAnim, requireContext())
        }
        HelperRewardShow.curGetMoneyAnimLiveData.observe(viewLifecycleOwner) { binding.layoutMoney.tvCurMoney.text = it }
        HelperRewardShow.curMoneyNeedAnimLiveData.observe(viewLifecycleOwner) { binding.layoutMoney.refreshViewTagMoney(it) }
        HelperRewardShow.showBubbleTips.observe(viewLifecycleOwner) { pair ->
            if (System.currentTimeMillis() - pair.second > 1000) return@observe
            binding.tvTis.setTextAndDismiss(pair)
        }
        HelperRewardShow.observeFlyMoney(
            owner = viewLifecycleOwner,
            startViewProvider = { binding.layoutPriceProgress },
            targetViewProvider = { binding.layoutMoney.ivPack },
            capsuleViewProvider = { binding.layoutMoney.layout },
            balanceTextViewProvider = { binding.layoutMoney.tvCurMoney },
        )
    }

    private fun setContentControls(visible: Boolean) {
        binding.layoutOptions.isVisible = visible
        binding.layoutPlayList.isVisible = visible
        binding.textName.isVisible = visible
        binding.seekbar.isVisible = visible
        binding.layoutPriceProgress.isVisible = visible
        binding.tvTipsNum.isVisible = visible
    }

    private fun showCard(index: Int) {
        val card = cards.getOrNull(index) ?: return
        previewWork?.cancel()
        episodeResolveWork?.cancel()
        selected = index
        activeEpisode = 1
        activeStartPositionMs = 0L
        playSegmentStartMs = 0L
        accumulatedPlayMs = 0L
        hasSavedForYou3s = false
        setContentControls(true)
        binding.textName.text = card.title
        renderEpisodeLabel(card, activeEpisode)
        binding.seekbar.renderPlaybackSeek(0, 0)
        renderCollection(false)
        refreshCollection()
        prefetch()
        resolveStartEpisodeForCard(index, card)
        prefetchNextCardResumeStream(index + 1)
    }

    private fun prefetchNextCardResumeStream(nextIndex: Int) {
        val nextCard = cards.getOrNull(nextIndex) ?: return
        nextCardPrefetchWork?.cancel()
        nextCardPrefetchWork = viewLifecycleOwner.lifecycleScope.launch {
            val startPoint = withContext(Dispatchers.IO) {
                ForYouWatchHelper.resolveOwnStart(nextCard.id, nextCard.episodeCount)
            }
            if (startPoint.episode <= 1) return@launch
            val detail = OwnPreloadCache.getOrFetchDetail(nextCard.lookup) ?: return@launch
            if (cards.getOrNull(nextIndex) != nextCard) return@launch
            val targetStreams = detail.episodes.firstOrNull { it.number == startPoint.episode }?.streams
                ?.takeIf { it.isNotEmpty() } ?: return@launch
            player?.updateStreams(
                nextIndex,
                targetStreams,
                startPoint.positionSec * 1000L,
                mediaKey = mediaKey(nextCard.id, startPoint.episode),
            )
        }
    }

    private fun renderEpisodeLabel(card: OwnDramaCard, episode: Int) {
        binding.textPlayEp.text = card.episodeCount?.let { getString(R.string.own_episode_progress, episode, it) }
            ?: getString(R.string.own_episode_number, episode)
    }

    private fun resolveStartEpisodeForCard(index: Int, card: OwnDramaCard) {
        episodeResolveWork = viewLifecycleOwner.lifecycleScope.launch {
            val startPoint = withContext(Dispatchers.IO) {
                ForYouWatchHelper.resolveOwnStart(card.id, card.episodeCount)
            }
            if (selected != index) return@launch
            activeEpisode = startPoint.episode.coerceAtLeast(1)
            activeStartPositionMs = startPoint.positionSec * 1000L
            renderEpisodeLabel(card, activeEpisode)
            val playback = player ?: return@launch
            if (activeEpisode > 1) {
                val detail = OwnPreloadCache.getOrFetchDetail(card.lookup)
                if (selected != index) return@launch
                val targetStreams = detail?.episodes?.firstOrNull { it.number == activeEpisode }?.streams
                    ?.takeIf { it.isNotEmpty() }
                if (targetStreams != null) {
                    playback.updateStreams(
                        index,
                        targetStreams,
                        activeStartPositionMs,
                        mediaKey = mediaKey(card.id, activeEpisode),
                    )
                } else {
                    activeEpisode = 1
                    activeStartPositionMs = 0L
                    renderEpisodeLabel(card, activeEpisode)
                }
            } else {
                if (activeStartPositionMs > 0L && card.firstEpisodeStreams.isNotEmpty()) {
                    playback.updateStreams(
                        index,
                        card.firstEpisodeStreams,
                        activeStartPositionMs,
                        mediaKey = mediaKey(card.id, 1),
                    )
                }
                // 尽快静默预热当前卡详情（300ms 避开首帧峰值），点进播放详情页时可直接命中缓存
                delay(300L)
                if (selected == index) {
                    OwnPreloadCache.getOrFetchDetail(card.lookup)
                }
            }
        }
    }

    private fun prefetch() {
        if (selected < 0 || selected < cards.lastIndex - 1 || selected == lastPrefetchIndex) return
        val state = catalog.state.value ?: return
        if (!state.hasMore || state.loading) return
        lastPrefetchIndex = selected
        load(refresh = false)
    }

    private fun load(refresh: Boolean) = catalog.load(refresh = refresh) { page ->
        if (refresh) {
            OwnPreloadCache.consumeForYouFirstPage()?.let { return@load it }
        }
        val first = OwnCatalog.forYou(page) ?: return@load null
        val combinedCards: List<OwnDramaCard>
        val finalNextPage: Int?
        if (refresh && first.nextPage != null &&
            withContext(Dispatchers.IO) { ForYouWatchHelper.areAllOwnWatched(first.cards) }
        ) {
            val second = OwnCatalog.forYou(first.nextPage)
            combinedCards = if (second != null) (first.cards + second.cards).distinctBy { it.lookup } else first.cards
            finalNextPage = second?.nextPage ?: first.nextPage
        } else {
            combinedCards = first.cards
            finalNextPage = first.nextPage
        }
        val prioritized = withContext(Dispatchers.IO) { ForYouWatchHelper.prioritizeOwn(combinedCards) }
        OwnCatalogPage(prioritized, finalNextPage)
    }

    private fun preloadHome() {
        if (homePreloadRequested) return
        homePreloadRequested = true
        homeHeader.load(refresh = false)
        homeCatalog.loadInitial { OwnCatalog.browse(null, it) }
    }

    private fun finishPreview() {
        val card = cards.getOrNull(selected) ?: return
        val durSec = ((player?.duration ?: 0L) / 1000L).toInt().coerceAtLeast(1)
        ForYouWatchHelper.recordForYouWatch(
            dramaId = card.id,
            isPangle = false,
            episode = activeEpisode,
            progressSec = durSec,
            durationSec = durSec,
        )
        hasSavedForYou3s = true
        val nextEp = activeEpisode + 1
        val count = card.episodeCount?.takeIf { it > 0 }
        if (count != null) {
            if (nextEp <= count) openEpisode(nextEp, 0)
            return
        }
        previewWork?.cancel()
        previewWork = viewLifecycleOwner.lifecycleScope.launch {
            if (OwnCatalog.detail(card.lookup)?.episodes?.any { it.number == nextEp } == true &&
                cards.getOrNull(selected) == card
            ) openEpisode(nextEp, 0)
        }
    }

    private fun retry() {
        val card = cards.getOrNull(selected)
        val playback = player
        if (card == null || playback == null) {
            load(refresh = true)
            return
        }
        if (previewWork?.isActive == true) return
        val index = selected
        val targetEpisode = activeEpisode
        val position = playback.position
        playback.showRequestState(true)
        previewWork = viewLifecycleOwner.lifecycleScope.launch {
            val detail = OwnCatalog.detail(card.lookup)
            if (selected != index) return@launch
            val streams = detail?.episodes?.firstOrNull { it.number == targetEpisode }?.streams
                ?.takeIf { it.isNotEmpty() }
                ?: detail?.edition?.firstEpisodeStreams?.takeIf { targetEpisode == 1 }.orEmpty()
            if (streams.isEmpty()) playback.retry()
            else playback.updateStreams(index, streams, position, mediaKey = mediaKey(card.id, targetEpisode))
        }
    }

    private fun openEpisode(episode: Int, position: Long) {
        val card = cards.getOrNull(selected) ?: return
        val playback = player ?: return
        if (playback.pageIndex != selected || !playback.hasRenderedCurrentPage) return
        if (!isResume || navigating || guideVisible || main.shouldPauseVideoByDialog.value == true) return
        flushCurrentCardProgress()
        // 同集进入详情页时开启无暂停热交接：不 pause 播放器，抓取当前帧供详情页零黑屏承接
        if (episode == activeEpisode) {
            playback.prepareHandoff(mediaKey(card.id, episode))
        }
        navigating = true
        syncPlay()
        OwnDramaPlayActivity.open(
            context = requireContext(),
            lookup = card.lookup,
            episode = episode,
            position = position,
            total = card.episodeCount,
            cover = card.cover,
            title = card.title,
        )
    }

    private fun openPreview() {
        val position = player?.takeUnless { it.ended }?.position ?: 0L
        openEpisode(activeEpisode, position)
    }

    private fun refreshCollection() {
        val card = cards.getOrNull(selected) ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val collected = OwnLibrary.isCollected(card)
            if (cards.getOrNull(selected) == card) renderCollection(collected)
        }
    }

    private fun toggleCollection() {
        val card = cards.getOrNull(selected) ?: return
        if (collectionWork?.isActive == true) return
        collectionWork = viewLifecycleOwner.lifecycleScope.launch {
            val collected = OwnLibrary.toggleCollection(card)
            if (cards.getOrNull(selected) == card) {
                renderCollection(collected)
                OwnCollectCountHelper.playCollectToggleAnim(binding.imageCollect, collected)
            }
        }
    }

    private fun renderCollection(collected: Boolean) {
        binding.imageCollect.imageTintList = ColorStateList.valueOf(
            if (collected) ContextCompat.getColor(requireContext(), R.color.color_red) else Color.WHITE
        )
        val card = cards.getOrNull(selected)
        binding.textCollect.text = if (card != null) {
            OwnCollectCountHelper.formatDramaCount(card.id, collected)
        } else {
            getString(R.string.collect)
        }
    }

    private fun onPlaying(playing: Boolean) {
        if (playing) {
            if (playSegmentStartMs == 0L) playSegmentStartMs = SystemClock.elapsedRealtime()
        } else {
            accumulatePlaySegment()
            flushCurrentCardProgress()
        }
        if (playing && MMKVRepository.isNewUser && !guideVisible) {
            val host = activity as? MainActivity ?: return
            if (host.supportFragmentManager.findFragmentByTag(WELCOME) == null) {
                guideVisible = true
                host.hideOrShowGuide()
                localEvent("new_guide")
                renderGuide()
                syncPlay()
            }
        }
        rewards.update(playing && !guideVisible && isResume)
    }

    private fun claimWelcome() {
        val host = activity as? MainActivity ?: return
        if (!guideVisible || host.supportFragmentManager.isStateSaved ||
            host.supportFragmentManager.findFragmentByTag(WELCOME) != null
        ) return
        localEvent("new_guide_c", hashMapOf("type" to "mask_1"))
        WelcomeBonusDialogFragment().apply {
            arguments = bundleOf(WelcomeBonusDialogFragment.RESULT_REQUEST to WELCOME)
        }.show(host.supportFragmentManager, WELCOME)
    }

    private fun registerGuide() {
        val host = activity as? MainActivity ?: return
        guideVisible = host.supportFragmentManager.findFragmentByTag(WELCOME) != null && MMKVRepository.isNewUser
        if (guideVisible) host.setGuideMaskVisible(true)
        renderGuide()
        host.supportFragmentManager.setFragmentResultListener(WELCOME, viewLifecycleOwner) { _, result ->
            if (MMKVRepository.isNewUser) {
                MMKVRepository.isNewUser = false
                val reward = result.getDouble(WelcomeBonusDialogFragment.RESULT_REWARD)
                HelperRewardShow.showFirstTips(reward)
                HelperRewardShow.addMoneyNotExChangeFlyAnim(reward)
            }
            guideVisible = false
            host.hideOrShowGuide(false)
            renderGuide()
            syncPlay()
        }
    }

    private fun renderGuide() {
        binding.ivFirstGuide.isVisible = guideVisible
        binding.ivFingerAnim.isVisible = guideVisible
        binding.tvTipsUser.isVisible = guideVisible
        if (guideVisible) startFingerAnim() else stopFingerAnim()
    }

    private fun startFingerAnim() {
        if (fingerAnimator != null) return
        binding.ivFingerAnim.scaleX = 0.8f
        binding.ivFingerAnim.scaleY = 0.8f
        val scaleX = PropertyValuesHolder.ofFloat(View.SCALE_X, 0.8f, 1.3f)
        val scaleY = PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.8f, 1.3f)
        fingerAnimator = ObjectAnimator.ofPropertyValuesHolder(binding.ivFingerAnim, scaleX, scaleY).apply {
            duration = 1000L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            start()
        }
    }

    private fun stopFingerAnim() {
        fingerAnimator?.cancel()
        fingerAnimator = null
    }

    private fun syncPlay() {
        if (syncingDetailReturn) return
        val hasFocus = binding.root.hasWindowFocus() || awaitingReturnWindowFocus
        player?.setAllowed(isResume && hasFocus && !guideVisible &&
            !navigating && main.shouldPauseVideoByDialog.value != true)
    }

    override fun onResume() {
        super.onResume()
        val returnedFromDetail = navigating
        navigating = false
        localEvent("foru_page")
        refreshCollection()
        player?.clearUserPause()
        if (returnedFromDetail) {
            syncCurrentCardAfterDetailReturn()
        } else {
            syncPlay()
        }
    }

    private fun syncCurrentCardAfterDetailReturn() {
        val index = selected
        val card = cards.getOrNull(index) ?: run {
            syncPlay()
            return
        }
        val playback = player ?: run {
            syncPlay()
            return
        }

        // 优先走 0ms 同步热接管：若全局 SharedOwnPlayer 正在播本剧任意一集，直接接管不断流，不等 Room/网络 IO
        val liveKey = SharedOwnPlayer.activeMediaKey
        val prefix = "${card.id}_"
        if (liveKey != null && liveKey.startsWith(prefix) && SharedOwnPlayer.canAdoptCurrentStream(liveKey)) {
            val mem = OwnLibrary.latestProgress(card.id)
            val liveEpisode = liveKey.removePrefix(prefix).toIntOrNull()?.coerceAtLeast(1)
                ?: mem?.episode?.coerceAtLeast(1)
                ?: activeEpisode
            activeEpisode = liveEpisode
            activeStartPositionMs = (mem?.progressSec ?: 0) * 1000L
            renderEpisodeLabel(card, activeEpisode)

            // 详情页返回时 onResume 略早于 onWindowFocusChanged(true)，放行 1~2 帧避免误暂停
            awaitingReturnWindowFocus = !binding.root.hasWindowFocus()
            syncingDetailReturn = false
            syncPlay()
            if (playback.adoptImmediately(index, mediaKey = liveKey, resumeAt = 0L)) {
                rewards.update(playback.isPlaying && !guideVisible && isResume)
                // 后台静默补齐流列表（用于后续清晰度切换或重试），不打断当前播放
                if (liveEpisode > 1) {
                    episodeResolveWork?.cancel()
                    episodeResolveWork = viewLifecycleOwner.lifecycleScope.launch {
                        val detail = OwnPreloadCache.getOrFetchDetail(card.lookup) ?: return@launch
                        if (selected != index || activeEpisode != liveEpisode) return@launch
                        val targetStreams = detail.episodes.firstOrNull { it.number == liveEpisode }?.streams
                            ?.takeIf { it.isNotEmpty() } ?: return@launch
                        playback.updateStreams(index, targetStreams, playback.position, mediaKey = liveKey)
                    }
                }
                return
            }
        }

        // 未命中共享流时走兜底异步恢复
        syncingDetailReturn = true
        episodeResolveWork?.cancel()
        episodeResolveWork = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val startPoint = withContext(Dispatchers.IO) {
                    ForYouWatchHelper.resolveOwnStart(card.id, card.episodeCount)
                }
                if (selected != index) return@launch
                val targetEpisode = startPoint.episode.coerceAtLeast(1)
                val targetPosMs = startPoint.positionSec * 1000L
                activeEpisode = targetEpisode
                activeStartPositionMs = targetPosMs
                renderEpisodeLabel(card, activeEpisode)
                val targetStreams = if (targetEpisode == 1 && card.firstEpisodeStreams.isNotEmpty()) {
                    card.firstEpisodeStreams
                } else {
                    val detail = OwnPreloadCache.getOrFetchDetail(card.lookup)
                    if (selected != index) return@launch
                    detail?.episodes?.firstOrNull { it.number == targetEpisode }?.streams
                        ?.takeIf { it.isNotEmpty() }
                        ?: card.firstEpisodeStreams.takeIf { targetEpisode == 1 }
                }
                if (!targetStreams.isNullOrEmpty()) {
                    playback.updateStreams(
                        index,
                        targetStreams,
                        targetPosMs,
                        mediaKey = mediaKey(card.id, targetEpisode),
                    )
                }
            } finally {
                syncingDetailReturn = false
                syncPlay()
            }
        }
    }

    private fun mediaKey(dramaId: String, episode: Int): String = "${dramaId}_${episode}"

    override fun onPause() {
        super.onPause()
        awaitingReturnWindowFocus = false
        accumulatePlaySegment()
        flushCurrentCardProgress()
        syncPlay()
        if (!navigating) {
            player?.clearPendingPreload()
        }
        rewards.update(false)
    }

    private fun onLeaveCard(index: Int, position: Long, duration: Long) {
        val card = cards.getOrNull(index) ?: return
        accumulatePlaySegment()
        if (!hasSavedForYou3s && currentWatchedMs() >= 3000L) {
            hasSavedForYou3s = true
        }
        if (hasSavedForYou3s) {
            ForYouWatchHelper.recordForYouWatch(
                dramaId = card.id,
                isPangle = false,
                episode = activeEpisode,
                progressSec = (position / 1000L).toInt().coerceAtLeast(0),
                durationSec = (duration / 1000L).toInt().coerceAtLeast(0),
            )
        }
    }

    private fun accumulatePlaySegment() {
        if (playSegmentStartMs > 0L) {
            accumulatedPlayMs += (SystemClock.elapsedRealtime() - playSegmentStartMs).coerceAtLeast(0L)
            playSegmentStartMs = 0L
        }
    }

    private fun currentWatchedMs(): Long {
        val live = if (playSegmentStartMs > 0L) {
            (SystemClock.elapsedRealtime() - playSegmentStartMs).coerceAtLeast(0L)
        } else 0L
        return accumulatedPlayMs + live
    }

    private fun checkAndRecordForYouWatch3s(card: OwnDramaCard, posMs: Long, durMs: Long) {
        if (hasSavedForYou3s) return
        if (currentWatchedMs() >= 3000L || (posMs - activeStartPositionMs) >= 3000L) {
            hasSavedForYou3s = true
            ForYouWatchHelper.recordForYouWatch(
                dramaId = card.id,
                isPangle = false,
                episode = activeEpisode,
                progressSec = (posMs / 1000L).toInt().coerceAtLeast(0),
                durationSec = (durMs / 1000L).toInt().coerceAtLeast(0),
            )
        }
    }

    private fun flushCurrentCardProgress() {
        val card = cards.getOrNull(selected) ?: return
        if (!hasSavedForYou3s && currentWatchedMs() >= 3000L) {
            hasSavedForYou3s = true
        }
        if (!hasSavedForYou3s) return
        val p = player ?: return
        ForYouWatchHelper.recordForYouWatch(
            dramaId = card.id,
            isPangle = false,
            episode = activeEpisode,
            progressSec = (p.position / 1000L).toInt().coerceAtLeast(0),
            durationSec = (p.duration / 1000L).toInt().coerceAtLeast(0),
        )
    }

    override fun onDestroyView() {
        syncingDetailReturn = false
        episodeResolveWork?.cancel()
        nextCardPrefetchWork?.cancel()
        stopFingerAnim()
        rewards.update(false)
        binding.root.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
        player?.release()
        player = null
        cards = emptyList()
        selected = -1
        lastPrefetchIndex = -1
        super.onDestroyView()
    }

    private companion object {
        const val WELCOME = "own_welcome"
    }
}
