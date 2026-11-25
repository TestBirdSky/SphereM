package com.sphere.shortvideos.activity

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.core.os.BundleCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bumptech.glide.Glide
import com.sphere.shortvideos.GlobalConstants
import com.sphere.shortvideos.R
import com.sphere.shortvideos.baseui.GenericBindActivity
import com.sphere.shortvideos.database
import com.sphere.shortvideos.database.DramaEpisodeEntity
import com.sphere.shortvideos.data.own.DramaEpisode
import com.sphere.shortvideos.data.own.EditionLookup
import com.sphere.shortvideos.data.own.OwnCatalog
import com.sphere.shortvideos.data.own.OwnDramaCard
import com.sphere.shortvideos.data.own.OwnLibrary
import com.sphere.shortvideos.databinding.ActivityDramaPlayPangleBinding
import com.sphere.shortvideos.databinding.LayoutOwnPlaybackPagerBinding
import com.sphere.shortvideos.dialogs.OwnBackRecommendDialogFragment
import com.sphere.shortvideos.dialogs.OwnBackRecommendation
import com.sphere.shortvideos.dialogs.TaskInfoDialogFragment
import com.sphere.shortvideos.helper.HelperRewardShow
import com.sphere.shortvideos.helper.ad.AdUtils
import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.logError
import com.sphere.shortvideos.unlockIndex
import com.sphere.shortvideos.playback.OwnPlaybackPager
import com.sphere.shortvideos.playback.OwnWatchRewards
import com.sphere.shortvideos.playback.bindPlaybackSeek
import com.sphere.shortvideos.playback.isTrackingPlaybackSeek
import com.sphere.shortvideos.playback.playbackChoices
import com.sphere.shortvideos.playback.qualityKey
import com.sphere.shortvideos.playback.renderPlaybackSeek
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
    private val completedEpisodes70 = mutableSetOf<Int>()
    private var pageResumeAtMs = 0L
    private var isCheckingBackRecommend = false
    private var backRecommendRequest: Deferred<List<OwnDramaCard>>? = null
    private var initialFrameRendered = false
    private var initialCover: String? = null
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
        initialCover = intent.getStringExtra(COVER)
        showInitialPoster(loading = true)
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
        }
        binding.ownBack.isVisible = true
        binding.ownBack.setOnClickListener { onBackActioned() }
        binding.groupControl.isVisible = false
        binding.layoutPriceProgress.isVisible = false
        binding.tvTipsNum.isVisible = false
        binding.seekbar.bindPlaybackSeek(onTrackingChanged = { tracking ->
            if (tracking) showPlaybackControls() else scheduleControlHide()
        }) { playback?.seekTo(it) }
        binding.btnEp.setOnClickListener { chooseEpisode() }
        binding.layoutPlayList.setOnClickListener { chooseEpisode() }
        binding.btnSpeed.setOnClickListener { chooseSpeed() }
        binding.btnResolution.setOnClickListener { chooseQuality() }
        binding.btnCollect.setOnClickListener { toggleCollection() }
        binding.layoutPriceProgress.setOnClickListener {
            if (!supportFragmentManager.isStateSaved) {
                TaskInfoDialogFragment().show(supportFragmentManager, "own_task_info")
            }
        }
        binding.layoutTop.setOnClickListener {
            localEvent("earn_banner_c", hashMapOf("from" to "drama"))
            startActivity(Intent(this, MainActivity::class.java)
                .putExtra(GlobalConstants.EXTRA_KEY_OPEN_WALLET, true))
            finish()
        }
        renderSpeed()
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
            finish()
            target?.let {
                OwnDramaPlayActivity.open(
                    this,
                    it.lookup,
                    total = it.episodeCount,
                    cover = it.cover,
                )
            }
        }
        backRecommendRequest = lifecycleScope.async(Dispatchers.IO) {
            OwnCatalog.forYou(1)?.cards.orEmpty()
        }
        AdUtils.preloadUnlock()
        AdUtils.preloadReward()
        loadDetail()
    }

    override fun onBackActioned() {
        if (isCheckingBackRecommend) return
        if (supportFragmentManager.findFragmentByTag(OwnBackRecommendDialogFragment.TAG) != null) return
        val current = card ?: return finish()
        isCheckingBackRecommend = true
        playback?.suspendPlayback(true)
        lifecycleScope.launch {
            val recommendations = runCatching {
                val candidates = backRecommendRequest?.await()
                    ?: withContext(Dispatchers.IO) { OwnCatalog.forYou(1)?.cards.orEmpty() }
                candidates
                    .filter { it.lookup != current.lookup }
                    .shuffled()
                    .take(BACK_RECOMMEND_COUNT)
                    .map { it.toBackRecommendation() }
            }.getOrDefault(emptyList())
            isCheckingBackRecommend = false
            if (isFinishing || isDestroyed) return@launch
            if (recommendations.isEmpty() || supportFragmentManager.isStateSaved) {
                finish()
            } else {
                OwnBackRecommendDialogFragment.newInstance(recommendations)
                    .show(supportFragmentManager, OwnBackRecommendDialogFragment.TAG)
            }
        }
    }

    private fun loadDetail() {
        val target = lookup ?: run { finish(); return }
        if (request?.isActive == true) return
        showInitialPoster(loading = true)
        playback?.showRequestState(true)
        request = lifecycleScope.launch {
            val detail = OwnCatalog.detail(target)
            if (detail == null) {
                hideInitialPosterForError()
                playback?.showRequestState(false, OwnPlaybackPager.Notice.LOAD_FAILED)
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
            val item = OwnDramaCard(
                identity, dramaCode == null, edition?.title.orEmpty(), edition?.coverUrl ?: initialCover,
                edition?.episodeCount?.takeIf { it > 0 }
                    ?: intent.getIntExtra(TOTAL, 0).takeIf { it > 0 }
                    ?: entries.size,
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
            showPlaybackControls()
            binding.layoutPriceProgress.isVisible = true
            binding.tvTipsNum.isVisible = true
            initialCover = item.cover ?: initialCover
            renderInitialCover()
            binding.ownInitialLoading.isVisible = false
            playback?.replace(entries.map { OwnPlaybackPager.Page(item.cover, it.streams) }, start, position)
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
            .placeholder(R.drawable.bg_drama_cover_placeholder)
            .error(R.drawable.bg_drama_cover_placeholder)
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
                active.updateStreams(index, streams, position)
                renderEpisode(index)
            }
        }
    }

    private fun showEpisode(index: Int) {
        val episode = episodes.getOrNull(index)?.number ?: return
        renderEpisode(index)
        handleEpisodeSelection(episode)
    }

    private fun renderEpisode(index: Int) {
        val episode = episodes.getOrNull(index)?.number ?: return
        showPlaybackControls()
        binding.textPlayEp.text = getString(R.string.own_episode_progress, episode, card?.episodeCount ?: episodes.size)
        binding.btnResolution.isEnabled = qualityOptions(index).isNotEmpty()
        binding.btnResolution.text = quality?.takeIf { selected -> selected in qualityOptions(index) }
            ?.let(::qualityName) ?: getString(R.string.own_quality)
        binding.seekbar.renderPlaybackSeek(0, 0)
    }

    private fun handleEpisodeSelection(episode: Int) {
        val previousWasEven = lastIsEven
        val currentIsEven = episode % 2 == 0
        lastIsEven = currentIsEven
        AdUtils.preloadUnlock()

        val requiresUnlockAd = episode >= unlockIndex && episode % 2 == 1
        val hasUnlockAd = AdUtils.isUnlockAdHaveCache()
        logError(
            "OWN unlock select episode=$episode requiresAd=$requiresUnlockAd " +
                "hasCache=$hasUnlockAd forceAd=$isForceShowAd previousEven=$previousWasEven",
        )
        if (requiresUnlockAd) {
            localEvent("ad_chance", hashMapOf("ad_pos_id" to SWITCH_AD_POSITION))
        }

        if (hasUnlockAd) {
            when {
                requiresUnlockAd -> showUnlockAd(episode)
                isForceShowAd -> {
                    isForceShowAd = false
                    showUnlockAd(episode)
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
        if (duration <= 0 || position < duration * 0.7f || !completedEpisodes70.add(episode)) return
        localEvent("drame_num", hashMapOf(
            "num" to completedEpisodes70.size,
            "index" to episode,
            "drama_id" to item.id,
            "name" to item.title,
        ))
    }

    private fun onPlaybackChanged(isPlaying: Boolean) {
        rewards.update(isPlaying && getActivityState() && hasWindowFocus())
        if (isPlaying) scheduleControlHide() else showPlaybackControls()
    }

    private fun showPlaybackControls() {
        controlHideJob?.cancel()
        if (episodes.isEmpty()) return
        binding.groupControl.visibility = View.VISIBLE
        binding.ownControlsScrim.isVisible = true
    }

    private fun scheduleControlHide() {
        controlHideJob?.cancel()
        if (binding.seekbar.isTrackingPlaybackSeek || playback?.isPlaying != true) return
        controlHideJob = lifecycleScope.launch {
            delay(CONTROL_HIDE_DELAY_MS)
            binding.groupControl.visibility = View.INVISIBLE
            binding.ownControlsScrim.isVisible = false
        }
    }

    private fun advance() {
        val active = playback ?: return
        val next = active.pageIndex + 1
        if (next < episodes.size && getActivityState() && hasWindowFocus()) active.select(next)
    }

    private fun chooseEpisode() {
        val active = playback ?: return
        if (episodes.isEmpty()) return
        val labels = episodes.map { getString(R.string.own_episode_number, it.number ?: 0) }.toTypedArray()
        showChoices(R.string.episodes, labels, active.pageIndex) { active.select(it) }
    }

    private fun chooseSpeed() {
        val speeds = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
        showChoices(R.string.speed, speeds.map(::speedName).toTypedArray(), speeds.indexOf(speed)) { index ->
            speed = speeds[index]
            playback?.setSpeed(speed)
            renderSpeed()
        }
    }

    private fun chooseQuality() {
        val index = playback?.pageIndex ?: return
        val options = listOf(null) + qualityOptions(index)
        showChoices(R.string.own_quality, options.map { it?.let(::qualityName) ?: getString(R.string.own_quality_auto) }
            .toTypedArray(), options.indexOf(quality).coerceAtLeast(0)) { selected ->
            quality = options[selected]
            playback?.setQuality(quality)
            renderEpisode(index)
        }
    }

    private fun showChoices(title: Int, labels: Array<String>, checked: Int, select: (Int) -> Unit) {
        val player = playback ?: return
        player.suspendPlayback(true)
        AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(labels, checked) { dialog, index ->
            select(index)
            dialog.dismiss()
        }.create().apply {
            setOnDismissListener { player.suspendPlayback(false) }
            show()
        }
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
        binding.btnSpeed.text = if (speed == 1f) getString(R.string.speed) else speedName(speed)
    }

    private fun toggleCollection() {
        val item = card ?: return
        if (collection?.isActive == true) return
        collection = lifecycleScope.launch {
            collected = OwnLibrary.toggleCollection(item)
            renderCollection()
        }
    }

    private fun renderCollection() {
        binding.imageCollect.imageTintList = ColorStateList.valueOf(
            if (collected) ContextCompat.getColor(this, R.color.color_red) else Color.WHITE
        )
    }

    private fun observeRewards() {
        HelperRewardShow.registerConDialog(this)
        HelperRewardShow.registerGetMoney(this)
        HelperRewardShow.curGetMoneyAnimLiveData.observe(this) { binding.tvCurMoney.text = it }
        HelperRewardShow.numProgress.observe(this) { binding.progressPrice.progress = it }
        HelperRewardShow.numTime.observe(this) { binding.tvTipsNum.text = it }
        HelperRewardShow.nextRewordType.observe(this) {
            if (it == 1) spine.addViewMoney2(binding.layoutAnim, this)
            else spine.addViewMoney1(binding.layoutAnim, this)
        }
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
        playback?.setAllowed(hasFocus && getActivityState())
    }

    override fun onResume() {
        super.onResume()
        pageResumeAtMs = System.currentTimeMillis()
        playback?.setAllowed(hasWindowFocus())
        localEvent("drame_page")
        AdUtils.preloadUnlock()
        AdUtils.preloadReward()
    }

    override fun onPause() {
        if (pageResumeAtMs > 0L) {
            val staySec = ((System.currentTimeMillis() - pageResumeAtMs) / 1000L).toInt().coerceAtLeast(0)
            if (staySec > 0) {
                localEvent("drame_page_stay", hashMapOf("stay_times" to staySec))
            }
        }
        pageResumeAtMs = 0L
        showPlaybackControls()
        playback?.let {
            it.setAllowed(false)
            it.clearPendingPreload()
            saveProgress(it.pageIndex, it.position, it.duration)
        }
        rewards.update(false)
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
        playback?.release()
        playback = null
        super.onDestroy()
    }

    companion object {
        private const val CONTROL_HIDE_DELAY_MS = 5000L
        private const val SWITCH_AD_POSITION = "dlmsf_switch_int"
        private const val BACK_RECOMMEND_COUNT = 10
        private const val ID = "own_id"
        private const val BY_EDITION = "own_edition_id"
        private const val EPISODE = "own_episode"
        private const val POSITION = "own_position_ms"
        private const val TOTAL = "own_total"
        private const val COVER = "own_cover"
        private const val SPEED = "own_speed"
        private const val QUALITY = "own_quality"

        fun open(
            context: Context,
            lookup: EditionLookup,
            episode: Int = 0,
            position: Long = 0,
            total: Int? = null,
            cover: String? = null,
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
                .putExtra(COVER, cover))
        }

    }
}
