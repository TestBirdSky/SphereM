package com.sphere.shortvideos.fragment

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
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
import com.sphere.shortvideos.data.own.OwnDramaCard
import com.sphere.shortvideos.data.own.OwnLibrary
import com.sphere.shortvideos.databinding.FragmentPangleVideoContainerBinding
import com.sphere.shortvideos.databinding.LayoutOwnPlaybackPagerBinding
import com.sphere.shortvideos.dialogs.WelcomeBonusDialogFragment
import com.sphere.shortvideos.helper.HelperRewardShow
import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.helper.mmkv.MMKVRepository
import com.sphere.shortvideos.playback.OwnPlaybackPager
import com.sphere.shortvideos.playback.OwnWatchRewards
import com.sphere.shortvideos.playback.bindPlaybackSeek
import com.sphere.shortvideos.playback.renderPlaybackSeek
import com.sphere.shortvideos.view.SpineHelper
import com.sphere.shortvideos.view.initView
import com.sphere.shortvideos.view.refreshViewTagMoney
import com.sphere.shortvideos.vm.MainViewModel
import com.sphere.shortvideos.vm.OwnCatalogViewModel
import com.sphere.shortvideos.vm.OwnHomeViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    private var previewWork: Job? = null
    private var collectionWork: Job? = null
    private var homePreloadRequested = false
    private val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { syncPlay() }

    override fun bindView(inflater: LayoutInflater, container: ViewGroup?) =
        FragmentPangleVideoContainerBinding.inflate(inflater, container, false)

    override fun initUI() {
        val pager = LayoutOwnPlaybackPagerBinding.inflate(layoutInflater, binding.fragmentContainer, true)
        player = OwnPlaybackPager(
            ui = pager,
            onPage = ::showCard,
            onTap = ::openPreview,
            onPlaying = ::onPlaying,
            onEnded = ::finishPreview,
            onRetry = ::retry,
        )
        binding.root.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        binding.btnEp.setOnClickListener { openPreview() }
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
                    player?.let { binding.seekbar.renderPlaybackSeek(it.position, it.duration) }
                    delay(250)
                }
            }
        }
        if (catalog.state.value?.loaded != true) load(refresh = true)
    }

    private fun observeState() {
        catalog.state.observe(viewLifecycleOwner) { state ->
            if (state.cards != cards) {
                val pages = state.cards.map { OwnPlaybackPager.Page(it.cover, it.firstEpisodeStreams) }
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
        selected = index
        setContentControls(true)
        binding.textName.text = card.title
        binding.textPlayEp.text = card.episodeCount?.let { getString(R.string.own_episode_progress, 1, it) }
            ?: getString(R.string.own_episode_number, 1)
        binding.seekbar.renderPlaybackSeek(0, 0)
        renderCollection(false)
        refreshCollection()
        prefetch()
    }

    private fun prefetch() {
        if (selected < 0 || selected < cards.lastIndex - 1 || selected == lastPrefetchIndex) return
        val state = catalog.state.value ?: return
        if (!state.hasMore || state.loading) return
        lastPrefetchIndex = selected
        load(refresh = false)
    }

    private fun load(refresh: Boolean) = catalog.load(refresh = refresh, request = OwnCatalog::forYou)

    private fun preloadHome() {
        if (homePreloadRequested) return
        homePreloadRequested = true
        homeHeader.load(refresh = false)
        homeCatalog.loadInitial { OwnCatalog.browse(null, it) }
    }

    private fun finishPreview() {
        val card = cards.getOrNull(selected) ?: return
        val count = card.episodeCount?.takeIf { it > 0 }
        if (count != null) {
            if (count > 1) openEpisode(2, 0)
            return
        }
        previewWork?.cancel()
        previewWork = viewLifecycleOwner.lifecycleScope.launch {
            if (OwnCatalog.detail(card.lookup)?.episodes?.any { it.number == 2 } == true &&
                cards.getOrNull(selected) == card
            ) openEpisode(2, 0)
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
        val position = playback.position
        playback.showRequestState(true)
        previewWork = viewLifecycleOwner.lifecycleScope.launch {
            val detail = OwnCatalog.detail(card.lookup)
            if (selected != index) return@launch
            val streams = detail?.episodes?.firstOrNull { it.number == 1 }?.streams
                ?.takeIf { it.isNotEmpty() } ?: detail?.edition?.firstEpisodeStreams.orEmpty()
            if (streams.isEmpty()) playback.retry() else playback.updateStreams(index, streams, position)
        }
    }

    private fun openEpisode(episode: Int, position: Long) {
        val card = cards.getOrNull(selected) ?: return
        val playback = player ?: return
        if (playback.pageIndex != selected || !playback.hasRenderedCurrentPage) return
        if (!isResume || navigating || guideVisible || main.shouldPauseVideoByDialog.value == true) return
        navigating = true
        syncPlay()
        OwnDramaPlayActivity.open(
            context = requireContext(),
            lookup = card.lookup,
            episode = episode,
            position = position,
            total = card.episodeCount,
            cover = card.cover,
        )
    }

    private fun openPreview() {
        val position = player?.takeUnless { it.ended }?.position ?: 0L
        openEpisode(1, position)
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
            if (cards.getOrNull(selected) == card) renderCollection(collected)
        }
    }

    private fun renderCollection(collected: Boolean) {
        binding.imageCollect.imageTintList = ColorStateList.valueOf(
            if (collected) ContextCompat.getColor(requireContext(), R.color.color_red) else Color.WHITE
        )
    }

    private fun onPlaying(playing: Boolean) {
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
    }

    private fun syncPlay() {
        player?.setAllowed(isResume && binding.root.hasWindowFocus() && !guideVisible &&
            !navigating && main.shouldPauseVideoByDialog.value != true)
    }

    override fun onResume() {
        super.onResume()
        navigating = false
        localEvent("foru_page")
        refreshCollection()
        syncPlay()
    }

    override fun onPause() {
        super.onPause()
        syncPlay()
        player?.clearPendingPreload()
        rewards.update(false)
    }

    override fun onDestroyView() {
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
