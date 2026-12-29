package com.sphere.shortvideos.playback

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.TextureView
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.Glide
import com.sphere.shortvideos.R
import com.sphere.shortvideos.data.own.EpisodeStream
import com.sphere.shortvideos.databinding.ItemOwnPlaybackSurfaceBinding
import com.sphere.shortvideos.databinding.LayoutOwnPlaybackPagerBinding
import com.sphere.shortvideos.logError

@OptIn(UnstableApi::class)
internal class OwnPlaybackPager(
    private val ui: LayoutOwnPlaybackPagerBinding,
    private val onPage: (Int) -> Unit,
    private val onTap: () -> Unit,
    private val onPlaying: (Boolean) -> Unit,
    private val onEnded: () -> Unit,
    private val onRetry: () -> Unit,
    private val onFirstFrame: () -> Unit = {},
    private val onPlaybackFailed: () -> Unit = {},
    private val onLeave: (Int, Long, Long) -> Unit = { _, _, _ -> },
    private val fillViewport: Boolean = false,
) : SharedOwnPlayer.Owner {

    data class Page(
        val cover: String?,
        val streams: List<EpisodeStream>,
        val mediaKey: String? = null,
    )

    enum class Notice(val title: Int, val description: Int, val action: Int) {
        EMPTY_FEED(R.string.own_feed_empty_title, R.string.own_feed_empty_description, R.string.own_refresh),
        EMPTY_EPISODES(R.string.own_episodes_empty_title, R.string.own_episodes_empty_description, R.string.own_refresh),
        LOAD_FAILED(R.string.own_load_error_title, R.string.own_load_error_description, R.string.own_retry),
        PLAY_FAILED(R.string.own_play_error_title, R.string.own_play_error_description, R.string.own_retry),
    }

    override val ownerTag: String = "${if (fillViewport) "detail" else "for_you"}#${System.identityHashCode(this)}"

    private val adapter = SurfaceAdapter()
    private val pages = ui.pages
    private val recycler = pages.getChildAt(0) as RecyclerView
    private var items = emptyList<Page>()
    private var target: SurfaceHolder? = null
    private var active = -1
    private var quality: String? = null
    private var playbackSpeed = 1f
    private var fitOverride = false
    private var choices = emptyList<OwnStreamChoice>()
    private var nextChoice = 0
    private var allowed = false
    private var userPaused = false
    private var failed = false
    private var suspended = false
    private var released = false
    private var rendered = false
    private var initialPosition = 0L
    private var retryPosition = 0L
    private var lastKnownPosition = 0L
    private var lastKnownDuration = 0L
    private var switchingPage = false
    private var preheatScheduledForActive = -1
    private var revealPosterFallback: Runnable? = null
    private val positions = mutableMapOf<Int, Long>()
    private val preloadLog = if (fillViewport) "OwnPreload detail" else "OwnPreload for_you"

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!SharedOwnPlayer.isOwner(this@OwnPlaybackPager) || released) return
            onPlaying(isPlaying)
            if (isPlaying && rendered) {
                schedulePreheatAfterFirstFrame()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (!SharedOwnPlayer.isOwner(this@OwnPlaybackPager) || released) return
            if (!failed && active >= 0) {
                ui.loading.isVisible = playbackState == Player.STATE_BUFFERING
            }
            if (playbackState == Player.STATE_ENDED && active >= 0 && !failed &&
                pages.currentItem == active && pages.scrollState == ViewPager2.SCROLL_STATE_IDLE
            ) onEnded()
        }

        override fun onRenderedFirstFrame() {
            if (!SharedOwnPlayer.isOwner(this@OwnPlaybackPager) || released) return
            markCurrentSurfaceRendered()
        }

        override fun onPlayerError(error: PlaybackException) {
            if (!SharedOwnPlayer.isOwner(this@OwnPlaybackPager) || released) return
            prepareNext(SharedOwnPlayer.currentPosition(this@OwnPlaybackPager))
        }
    }

    val position: Long
        get() {
            if (failed) return retryPosition
            if (SharedOwnPlayer.isOwner(this)) {
                lastKnownPosition = SharedOwnPlayer.currentPosition(this)
            }
            return lastKnownPosition
        }

    val duration: Long
        get() {
            if (SharedOwnPlayer.isOwner(this)) {
                lastKnownDuration = SharedOwnPlayer.duration(this)
            }
            return lastKnownDuration
        }

    val pageIndex: Int get() = active
    val isPlaying: Boolean get() = SharedOwnPlayer.isPlaying(this)
    val isUserPaused: Boolean get() = userPaused
    val hasStreamError: Boolean get() = failed
    val hasRenderedCurrentPage: Boolean
        get() = rendered && !failed && active == pages.currentItem &&
            pages.scrollState != ViewPager2.SCROLL_STATE_DRAGGING
    val ended: Boolean get() = SharedOwnPlayer.playbackState(this) == Player.STATE_ENDED

    private val pageCallback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageSelected(position: Int) = scheduleSelection()
        override fun onPageScrollStateChanged(state: Int) {
            // 仅在手指拖动中暂缓播放；松手进入 SETTLING 或 IDLE 时立刻切页并播放，不空等惯性动画
            if (state != ViewPager2.SCROLL_STATE_DRAGGING) {
                scheduleSelection()
            }
            syncPlay()
        }
    }

    init {
        recycler.overScrollMode = RecyclerView.OVER_SCROLL_NEVER
        recycler.setItemViewCacheSize(2)
        // 提前创建下一页 ViewHolder 与 TextureView，滑动惯性阶段即可直接渲染
        pages.offscreenPageLimit = 1
        pages.adapter = adapter
        pages.registerOnPageChangeCallback(pageCallback)
        ui.retry.setOnClickListener { onRetry() }
    }

    override fun onOwnershipRevoked() {
        cancelPosterRevealFallback()
        if (active >= 0) {
            positions[active] = lastKnownPosition
        }
        // 在交出所有权前把当前最后一帧冻结到 poster 上，避免离场页面闪回静态封面
        val currentHolder = target
        if (currentHolder != null) {
            val frozen = captureHolderFrame(currentHolder)
            if (frozen != null) {
                currentHolder.binding.poster.setImageBitmap(frozen)
            }
            currentHolder.binding.poster.isVisible = true
            currentHolder.binding.playIcon.isVisible = false
        }
        target = null
        rendered = false
        onPlaying(false)
    }

    private fun ensureOwnership() {
        if (released) return
        SharedOwnPlayer.acquire(this, playerListener)
        SharedOwnPlayer.setSpeed(this, playbackSpeed)
    }

    /**
     * 即将跨 Activity 跳转到另一个复用同流的页面时调用：
     * 抓取当前帧并开启 2 秒无暂停交接窗口。
     */
    fun prepareHandoff(targetMediaKey: String? = null) {
        if (released || !SharedOwnPlayer.isOwner(this)) return
        val key = targetMediaKey?.takeIf(String::isNotBlank) ?: items.getOrNull(active)?.mediaKey
        SharedOwnPlayer.beginHandoff(this, key)
    }

    fun cancelHandoff() {
        SharedOwnPlayer.cancelHandoff(this)
    }

    @Suppress("NotifyDataSetChanged")
    fun replace(newItems: List<Page>, index: Int = 0, position: Long = 0) {
        val safeIndex = index.coerceIn(newItems.indices.takeIf { !it.isEmpty() } ?: 0..0)
        val incomingPage = newItems.getOrNull(safeIndex)
        val canKeepPlaying = incomingPage != null &&
            SharedOwnPlayer.canAdoptCurrentStream(incomingPage.mediaKey, incomingPage.streams.playbackChoices(quality).map { it.url })

        if (active >= 0 && SharedOwnPlayer.isOwner(this) && !canKeepPlaying) {
            SharedOwnPlayer.pause(this)
        }
        detach(forcePlayerClear = !canKeepPlaying)
        active = -1
        preheatScheduledForActive = -1
        items = newItems
        positions.clear()
        initialPosition = position.coerceAtLeast(0)
        lastKnownPosition = initialPosition
        lastKnownDuration = 0L
        adapter.notifyDataSetChanged()
        if (items.isNotEmpty()) {
            pages.setCurrentItem(safeIndex, false)
            scheduleSelection()
        }
    }

    /**
     * 详情页零等待首帧接管专用：
     * 刚进入详情页时先用单页占位（[ep]）立刻接管正在播放的 SharedOwnPlayer；
     * 等全集列表接口返回后，调用本方法在当前正在播的页前后原地插入其他集数，
     * 不触发 notifyDataSetChanged、不解绑 TextureView、不断流。
     */
    fun hydrateAroundActive(allPages: List<Page>, newActiveIndex: Int, fallbackPositionMs: Long) {
        if (released || allPages.isEmpty() || newActiveIndex !in allPages.indices) return
        val currentPage = items.getOrNull(active)
        val targetPage = allPages[newActiveIndex]
        val canHydrateInPlace = items.size == 1 &&
            active == 0 &&
            target != null &&
            !currentPage?.mediaKey.isNullOrBlank() &&
            currentPage?.mediaKey == targetPage.mediaKey

        if (!canHydrateInPlace) {
            replace(allPages, newActiveIndex, fallbackPositionMs)
            return
        }

        items = allPages
        active = newActiveIndex
        preheatScheduledForActive = -1
        if (newActiveIndex > 0) {
            adapter.notifyItemRangeInserted(0, newActiveIndex)
        }
        val trailingCount = allPages.size - newActiveIndex - 1
        if (trailingCount > 0) {
            adapter.notifyItemRangeInserted(newActiveIndex + 1, trailingCount)
        }
        if (pages.currentItem != newActiveIndex) {
            pages.setCurrentItem(newActiveIndex, false)
        }
        pages.post {
            if (released) return@post
            attachCurrent()
            syncPlay()
            schedulePreheatAfterFirstFrame()
        }
    }

    fun append(newItems: List<Page>) {
        if (newItems.isEmpty()) return
        val start = items.size
        items = items + newItems
        adapter.notifyItemRangeInserted(start, newItems.size)
        if (rendered) {
            syncPreload()
        }
    }

    fun updateStreams(
        index: Int,
        streams: List<EpisodeStream>,
        resumeAt: Long,
        mediaKey: String? = items.getOrNull(index)?.mediaKey,
    ) {
        if (index !in items.indices) return
        val previous = items[index]
        val sameStreams = previous.streams == streams && previous.mediaKey == mediaKey
        if (active == index && sameStreams && !failed && SharedOwnPlayer.isOwner(this)) {
            if (resumeAt > 0L && kotlin.math.abs(position - resumeAt) >= 1500L) {
                seekTo(resumeAt)
            }
            return
        }
        items = items.toMutableList().apply {
            this[index] = previous.copy(
                streams = if (streams.isNotEmpty()) streams else previous.streams,
                mediaKey = mediaKey,
            )
        }
        if (active == index) {
            if (!mediaKey.isNullOrBlank() &&
                previous.mediaKey == mediaKey &&
                !failed &&
                SharedOwnPlayer.isOwner(this) &&
                SharedOwnPlayer.activeMediaKey == mediaKey
            ) {
                return
            }
            positions[index] = resumeAt.coerceAtLeast(0L)
            open(resumeAt)
        } else {
            if (resumeAt > 0L) {
                positions[index] = resumeAt
            }
            if (index == active + 1 && rendered) {
                syncPreload()
            }
        }
    }

    /**
     * 详情页返回 ForYou 时的同步零等待接管入口：
     * 直接按当前活跃 mediaKey 同步接管 SharedOwnPlayer（不等待详情接口或 Room IO）。
     */
    fun adoptImmediately(
        index: Int,
        mediaKey: String,
        streams: List<EpisodeStream> = emptyList(),
        resumeAt: Long = 0L,
    ): Boolean {
        if (released || index !in items.indices) return false
        val previous = items[index]
        items = items.toMutableList().apply {
            this[index] = previous.copy(
                streams = if (streams.isNotEmpty()) streams else previous.streams,
                mediaKey = mediaKey,
            )
        }
        if (active != index) {
            active = index
            if (pages.currentItem != index) {
                pages.setCurrentItem(index, false)
            }
        }
        positions[index] = resumeAt.coerceAtLeast(0L)
        if (!SharedOwnPlayer.canAdoptCurrentStream(mediaKey, items[index].streams.playbackChoices(quality).map { it.url })) {
            return false
        }
        open(resumeAt, allowAdopt = true)
        return true
    }

    fun showRequestState(loading: Boolean, notice: Notice? = null) {
        ui.loading.isVisible = loading
        ui.status.isVisible = notice != null
        ui.statusScrim.isVisible = notice != null && active >= 0
        if (notice != null) {
            ui.statusTitle.setText(notice.title)
            ui.statusDescription.setText(notice.description)
            ui.retry.setText(notice.action)
        }
    }

    fun select(index: Int, smoothScroll: Boolean = true) {
        if (index in items.indices) pages.setCurrentItem(index, smoothScroll)
    }

    fun setUserInputEnabled(value: Boolean) {
        pages.isUserInputEnabled = value
    }

    /**
     * 半屏弹窗（选集/倍速/清晰度）展示时切换为 FIT，确保完整竖屏画面在屏幕上半区居中显示不裁切；
     * 关闭弹窗后恢复 fillViewport 默认填充模式。
     */
    fun setFitMode(fit: Boolean) {
        if (fitOverride == fit) return
        fitOverride = fit
        val mode = currentResizeMode()
        target?.binding?.playerView?.resizeMode = mode
        for (i in 0 until recycler.childCount) {
            val holder = recycler.getChildViewHolder(recycler.getChildAt(i)) as? SurfaceHolder
            holder?.binding?.playerView?.resizeMode = mode
        }
    }

    private fun currentResizeMode(): Int =
        if (fitOverride || !fillViewport) AspectRatioFrameLayout.RESIZE_MODE_FIT
        else AspectRatioFrameLayout.RESIZE_MODE_ZOOM

    fun setAllowed(value: Boolean) {
        allowed = value
        if (!value) {
            if (SharedOwnPlayer.isOwner(this)) {
                lastKnownPosition = SharedOwnPlayer.currentPosition(this)
                lastKnownDuration = SharedOwnPlayer.duration(this)
                if (active >= 0) positions[active] = lastKnownPosition
                // 跨 Activity 交接窗口内不 pause，保证音视频丝滑不断流
                if (!SharedOwnPlayer.isHandoffActiveFor(this)) {
                    SharedOwnPlayer.setPlayWhenReady(this, false)
                    SharedOwnPlayer.pause(this)
                }
            }
            return
        }
        if (!released && !suspended && active >= 0 && !SharedOwnPlayer.isOwner(this)) {
            val resumeAt = positions[active] ?: lastKnownPosition
            open(resumeAt)
            return
        }
        syncPlay()
    }

    fun suspendPlayback(value: Boolean) {
        suspended = value
        if (value && SharedOwnPlayer.isOwner(this)) {
            if (!SharedOwnPlayer.isHandoffActiveFor(this)) {
                SharedOwnPlayer.setPlayWhenReady(this, false)
                SharedOwnPlayer.pause(this)
            }
            return
        }
        if (!value && allowed && !released && active >= 0 && !SharedOwnPlayer.isOwner(this)) {
            open(positions[active] ?: lastKnownPosition)
            return
        }
        syncPlay()
    }

    fun clearPendingPreload() {
        SharedOwnPlayer.clearPendingPreload(this)
    }

    fun togglePause() {
        if (failed || active == -1 || released) return
        if (!SharedOwnPlayer.isOwner(this)) {
            open(positions[active] ?: lastKnownPosition)
            return
        }
        if (SharedOwnPlayer.playbackState(this) == Player.STATE_ENDED) {
            SharedOwnPlayer.seekTo(this, 0L)
            userPaused = false
        } else {
            userPaused = !userPaused
        }
        target?.binding?.playIcon?.isVisible = userPaused
        syncPlay()
    }

    /**
     * 若当前处于用户手动暂停或播完态，则恢复继续播放（不影响已在播放中的状态）。
     */
    fun resumeIfPaused() {
        if (failed || active == -1 || released) return
        if (!SharedOwnPlayer.isOwner(this)) {
            userPaused = false
            target?.binding?.playIcon?.isVisible = false
            open(positions[active] ?: lastKnownPosition)
            return
        }
        val ended = SharedOwnPlayer.playbackState(this) == Player.STATE_ENDED
        if (!userPaused && !ended) return
        if (ended) {
            SharedOwnPlayer.seekTo(this, 0L)
        }
        userPaused = false
        target?.binding?.playIcon?.isVisible = false
        syncPlay()
    }

    /**
     * 清除用户手动暂停标记（并在播完态下回到开头），实际是否起播仍由 setAllowed()/syncPlay() 决定。
     */
    fun clearUserPause() {
        if (released) return
        userPaused = false
        target?.binding?.playIcon?.isVisible = false
        if (SharedOwnPlayer.isOwner(this) && SharedOwnPlayer.playbackState(this) == Player.STATE_ENDED) {
            SharedOwnPlayer.seekTo(this, 0L)
        }
    }

    fun setSpeed(speed: Float) {
        playbackSpeed = speed
        SharedOwnPlayer.setSpeed(this, speed)
    }

    fun seekTo(position: Long) {
        lastKnownPosition = position.coerceAtLeast(0L)
        if (active >= 0) positions[active] = lastKnownPosition
        SharedOwnPlayer.seekTo(this, position)
    }

    fun setQuality(value: String?) {
        if (quality == value) return
        quality = value
        if (active >= 0) open(position, allowAdopt = false)
    }

    fun retry() {
        if (active >= 0) open(position, allowAdopt = false)
    }

    fun release() {
        released = true
        cancelPosterRevealFallback()
        if (SharedOwnPlayer.isOwner(this)) {
            lastKnownPosition = SharedOwnPlayer.currentPosition(this)
            lastKnownDuration = SharedOwnPlayer.duration(this)
        }
        pages.unregisterOnPageChangeCallback(pageCallback)
        detach(forcePlayerClear = true)
        pages.adapter = null
        SharedOwnPlayer.releaseOwner(this, clearMedia = false)
    }

    private fun scheduleSelection() {
        pages.post {
            if (released || pages.scrollState == ViewPager2.SCROLL_STATE_DRAGGING) return@post
            val index = pages.currentItem
            if (index !in items.indices) return@post
            if (active != index) {
                val resumeAt = if (active < 0) initialPosition else positions[index] ?: 0L
                if (active >= 0) {
                    val endedNow = SharedOwnPlayer.playbackState(this) == Player.STATE_ENDED
                    val curPos = position
                    val curDur = duration
                    onLeave(active, curPos, curDur)
                    positions[active] = if (endedNow) 0L else curPos
                    // 不直接 pause 主槽位，由 prepareOrPromoteStream 在必要时降级到 warmSlot
                }
                detach(forcePlayerClear = false)
                active = index
                preheatScheduledForActive = -1
                userPaused = false
                switchingPage = true
                try {
                    onPage(index)
                    open(resumeAt)
                } finally {
                    switchingPage = false
                }
            }
            attachCurrent()
            syncPlay()
        }
    }

    private fun open(resumeAt: Long, allowAdopt: Boolean = true) {
        if (released || active !in items.indices) return
        ensureOwnership()
        failed = false
        retryPosition = resumeAt
        val page = items[active]
        choices = page.streams.playbackChoices(quality)
        nextChoice = 0

        val candidateUrls = choices.map { it.url }
        // 1. 优先尝试 0ms 无缝接管（activeSlot 同流热切，或 warmSlot 预热槽位秒晋升）
        if (allowAdopt && SharedOwnPlayer.canAdoptCurrentStream(page.mediaKey, candidateUrls)) {
            val adopted = SharedOwnPlayer.adoptCurrentStream(
                owner = this,
                mediaKey = page.mediaKey,
                candidateUrls = candidateUrls,
                resumeAt = resumeAt,
            )
            if (adopted) {
                SharedOwnPlayer.setSpeed(this, playbackSpeed)
                lastKnownPosition = SharedOwnPlayer.currentPosition(this)
                lastKnownDuration = SharedOwnPlayer.duration(this)
                val state = SharedOwnPlayer.playbackState(this)
                rendered = SharedOwnPlayer.isFirstFrameRendered || state == Player.STATE_READY
                showRequestState(state == Player.STATE_BUFFERING)
                attachCurrent(isSeamlessAdopt = true)
                syncPlay()
                if (SharedOwnPlayer.isPlaying(this)) {
                    onPlaying(true)
                }
                if (rendered) {
                    schedulePreheatAfterFirstFrame()
                }
                return
            }
        }

        // 2. 冷启动/未命中预热时再准备新流
        SharedOwnPlayer.pause(this)
        prepareNext(resumeAt)
    }

    private fun prepareNext(resumeAt: Long) {
        if (released || !SharedOwnPlayer.isOwner(this) || active !in items.indices) return
        rendered = false
        target?.binding?.poster?.isVisible = true
        val choice = choices.getOrNull(nextChoice++)
        if (choice == null) {
            failed = true
            retryPosition = resumeAt
            SharedOwnPlayer.pause(this)
            onPlaybackFailed()
            showRequestState(false, Notice.PLAY_FAILED)
            syncPreload()
            return
        }
        showRequestState(true)
        val item = choice.mediaItem(active)
        val page = items[active]
        val promotedWarm = SharedOwnPlayer.prepareOrPromoteStream(
            owner = this,
            mediaItem = item,
            url = choice.url,
            mediaKey = page.mediaKey,
            resumeAt = resumeAt,
            playbackSpeed = playbackSpeed,
        )
        if (promotedWarm) {
            logError("$preloadLog warm-slot PROMOTE page=${item.mediaId} key=${page.mediaKey}")
        }
        attachCurrent(isSeamlessAdopt = promotedWarm)
        syncPlay()
    }

    private fun OwnStreamChoice.mediaItem(index: Int): MediaItem =
        MediaItem.Builder().setMediaId(index.toString()).setUri(url).apply {
            val path = url.substringBefore('?').substringBefore('#')
            if (format.equals("hls", true) || format.equals("m3u8", true) ||
                path.endsWith(".m3u8", true)
            ) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()

    /**
     * 对标 FreeReels preheat_after_first_frame：
     * 等当前视频首帧渲染完成后再异步触发下一部解码器预热 + 后续 3 条磁盘预下载，
     * 绝不与当前页首帧抢占解码器和带宽。
     */
    private fun schedulePreheatAfterFirstFrame() {
        if (released || active < 0 || preheatScheduledForActive == active) return
        preheatScheduledForActive = active
        pages.post {
            if (!released && SharedOwnPlayer.isOwner(this)) {
                syncPreload()
            }
        }
    }

    private fun syncPreload() {
        if (released || switchingPage || !SharedOwnPlayer.isOwner(this) || active < 0) return
        if (!allowed || suspended) return

        // 1. 下一部/下一集进入 warmSlot 提前完成 MediaCodec 初始化与首帧解码（支持续播进度）
        val nextIndex = active + 1
        val nextPage = items.getOrNull(nextIndex)
        val nextChoice = nextPage?.streams?.playbackChoices(quality)?.firstOrNull()
        if (nextPage != null && nextChoice != null) {
            val nextResumeAt = positions[nextIndex] ?: 0L
            SharedOwnPlayer.preheatNext(
                owner = this,
                mediaItem = nextChoice.mediaItem(nextIndex),
                url = nextChoice.url,
                mediaKey = nextPage.mediaKey,
                resumeAt = nextResumeAt,
            )
        }

        // 2. 后台磁盘预下载窗口：把后续 3 条视频头部（前 1MB / HLS 首 2 分片）写入 SimpleCache
        val diskUrls = ArrayList<String>(3)
        for (offset in 1..3) {
            val p = items.getOrNull(active + offset) ?: break
            val url = p.streams.playbackChoices(quality).firstOrNull()?.url
            if (!url.isNullOrBlank()) diskUrls.add(url)
            // 顺带把后续 2 张封面图预进 Glide 内存缓存
            if (offset <= 2 && !p.cover.isNullOrBlank()) {
                runCatching { Glide.with(pages.context).load(p.cover).preload() }
            }
        }
        OwnMediaCache.updateDiskPreloadWindow(diskUrls)
    }

    private fun syncPlay() {
        if (released || !SharedOwnPlayer.isOwner(this)) return
        val shouldPlay = allowed && !suspended && !userPaused && !failed &&
            target != null && active == pages.currentItem &&
            pages.scrollState != ViewPager2.SCROLL_STATE_DRAGGING
        SharedOwnPlayer.setPlayWhenReady(this, shouldPlay)
    }

    private fun attachCurrent(isSeamlessAdopt: Boolean = false) {
        if (released || !SharedOwnPlayer.isOwner(this)) return
        val holder = recycler.findViewHolderForAdapterPosition(active) as? SurfaceHolder ?: return
        val page = items.getOrNull(active)
        if (target === holder) {
            SharedOwnPlayer.attachView(this, holder.binding.playerView)
            if (isSeamlessAdopt && rendered) {
                revealLiveSurfaceSafely(holder, page?.mediaKey)
            }
            return
        }
        detach(forcePlayerClear = false)
        target = holder
        holder.binding.playerView.resizeMode = currentResizeMode()

        // 若有跨 Activity 交接留存的最后一帧截图，先贴到 poster 上无缝兜底，绝不闪黑或闪静态封面
        val handoffSnap = SharedOwnPlayer.consumeHandoffSnapshot(page?.mediaKey)
        if (handoffSnap != null) {
            holder.binding.poster.setImageBitmap(handoffSnap)
            holder.binding.poster.isVisible = true
        } else {
            holder.binding.poster.isVisible = !rendered
        }
        holder.binding.playIcon.isVisible = userPaused

        SharedOwnPlayer.attachView(this, holder.binding.playerView)
        if (isSeamlessAdopt && (rendered || handoffSnap != null)) {
            revealLiveSurfaceSafely(holder, page?.mediaKey)
        }
    }

    /**
     * 对标 FreeReels SurfaceTexture.getTimestamp() 帧确认机制：
     * 切入新 TextureView 后，等 ExoPlayer 触发 onRenderedFirstFrame 或 TextureView 时间戳刷新后再撤掉过渡截图，
     * 并带 120ms 兜底超时防止暂停态下封面卡住。
     */
    private fun revealLiveSurfaceSafely(holder: SurfaceHolder, mediaKey: String?) {
        cancelPosterRevealFallback()
        val tv = holder.binding.playerView.videoSurfaceView as? TextureView
        val baselineTs = runCatching { tv?.surfaceTexture?.timestamp ?: 0L }.getOrDefault(0L)
        val deadlineNanos = System.nanoTime() + 120_000_000L

        val checker = object : Runnable {
            override fun run() {
                if (released || target !== holder || !SharedOwnPlayer.isOwner(this@OwnPlaybackPager)) return
                val curTs = runCatching { tv?.surfaceTexture?.timestamp ?: 0L }.getOrDefault(0L)
                val surfacePainted = tv?.isAvailable == true && curTs != 0L && curTs != baselineTs
                if (surfacePainted || System.nanoTime() >= deadlineNanos) {
                    markCurrentSurfaceRendered()
                } else {
                    holder.binding.root.postOnAnimation(this)
                }
            }
        }
        revealPosterFallback = checker
        holder.binding.root.postOnAnimation(checker)
    }

    private fun markCurrentSurfaceRendered() {
        cancelPosterRevealFallback()
        rendered = true
        target?.binding?.poster?.isVisible = false
        ui.loading.isVisible = false
        onFirstFrame()
        schedulePreheatAfterFirstFrame()
    }

    private fun cancelPosterRevealFallback() {
        val task = revealPosterFallback ?: return
        revealPosterFallback = null
        target?.binding?.root?.removeCallbacks(task)
    }

    private fun captureHolderFrame(holder: SurfaceHolder): Bitmap? = runCatching {
        val tv = holder.binding.playerView.videoSurfaceView as? TextureView ?: return null
        if (!tv.isAvailable || tv.width <= 0 || tv.height <= 0) return null
        val w = (tv.width / 2).coerceAtLeast(1)
        val h = (tv.height / 2).coerceAtLeast(1)
        tv.getBitmap(w, h)
    }.getOrNull()

    private fun detach(forcePlayerClear: Boolean) {
        cancelPosterRevealFallback()
        target?.binding?.apply {
            SharedOwnPlayer.detachView(this@OwnPlaybackPager, playerView, force = forcePlayerClear)
            poster.isVisible = true
            playIcon.isVisible = false
        }
        target = null
    }

    private class SurfaceHolder(val binding: ItemOwnPlaybackSurfaceBinding) : RecyclerView.ViewHolder(binding.root)

    private inner class SurfaceAdapter : RecyclerView.Adapter<SurfaceHolder>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SurfaceHolder {
            val binding = ItemOwnPlaybackSurfaceBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            binding.playerView.resizeMode = currentResizeMode()
            return SurfaceHolder(binding)
        }

        override fun onBindViewHolder(holder: SurfaceHolder, position: Int) {
            val binding = holder.binding
            val page = items[position]
            val handoffSnap = if (position == active) SharedOwnPlayer.peekHandoffSnapshot(page.mediaKey) else null
            if (handoffSnap != null) {
                binding.poster.setImageBitmap(handoffSnap)
            } else {
                val posterPlaceholder = ColorDrawable(Color.BLACK)
                Glide.with(binding.poster)
                    .load(page.cover)
                    .placeholder(posterPlaceholder)
                    .error(posterPlaceholder)
                    .into(binding.poster)
            }
            val tap = {
                if (active == holder.bindingAdapterPosition) onTap()
            }
            binding.root.setOnClickListener { tap() }
            binding.playerView.setOnClickListener { tap() }
        }

        override fun onViewAttachedToWindow(holder: SurfaceHolder) = scheduleSelection()

        override fun onViewDetachedFromWindow(holder: SurfaceHolder) {
            if (target === holder) {
                detach(forcePlayerClear = false)
                syncPlay()
            }
        }
    }
}
