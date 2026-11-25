package com.sphere.shortvideos.playback

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.preload.BasePreloadManager
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.PreloadException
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
) {
    data class Page(val cover: String?, val streams: List<EpisodeStream>)

    enum class Notice(val title: Int, val description: Int, val action: Int) {
        EMPTY_FEED(R.string.own_feed_empty_title, R.string.own_feed_empty_description, R.string.own_refresh),
        EMPTY_EPISODES(R.string.own_episodes_empty_title, R.string.own_episodes_empty_description, R.string.own_refresh),
        LOAD_FAILED(R.string.own_load_error_title, R.string.own_load_error_description, R.string.own_retry),
        PLAY_FAILED(R.string.own_play_error_title, R.string.own_play_error_description, R.string.own_retry),
    }

    private val preloadStatus = DefaultPreloadManager.Status(
        DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS, 3_000L,
    )
    private val preloadBuilder = DefaultPreloadManager.Builder(ui.root.context) { index ->
        preloadStatus.takeIf { index == active + 1 }
    }
    private val preloadManager = preloadBuilder.build()
    private val player = preloadBuilder.buildExoPlayer().apply {
        setAudioAttributes(AudioAttributes.DEFAULT, true)
        setHandleAudioBecomingNoisy(true)
    }
    private val adapter = SurfaceAdapter()
    private val pages = ui.pages
    private val recycler = pages.getChildAt(0) as RecyclerView
    private var items = emptyList<Page>()
    private var target: SurfaceHolder? = null
    private var active = -1
    private var quality: String? = null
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
    private var switchingPage = false
    private val positions = mutableMapOf<Int, Long>()
    private var preloadingItem: MediaItem? = null
    private var playingPreloadedItem: MediaItem? = null
    private val preloadLog = if (fillViewport) "OwnPreload detail" else "OwnPreload for_you"

    val position: Long get() = if (failed) retryPosition else player.currentPosition.coerceAtLeast(0)
    val duration: Long get() = player.duration.coerceAtLeast(0)
    val pageIndex: Int get() = active
    val isPlaying: Boolean get() = player.isPlaying
    val hasStreamError: Boolean get() = failed
    val hasRenderedCurrentPage: Boolean
        get() = rendered && !failed && active == pages.currentItem &&
            pages.scrollState == ViewPager2.SCROLL_STATE_IDLE
    val ended: Boolean get() = player.playbackState == Player.STATE_ENDED

    private val pageCallback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageSelected(position: Int) = scheduleSelection()
        override fun onPageScrollStateChanged(state: Int) {
            syncPlay()
            if (state == ViewPager2.SCROLL_STATE_IDLE) scheduleSelection()
        }
    }

    init {
        recycler.overScrollMode = RecyclerView.OVER_SCROLL_NEVER
        pages.adapter = adapter
        pages.registerOnPageChangeCallback(pageCallback)
        ui.retry.setOnClickListener { onRetry() }
        preloadManager.addListener(object : BasePreloadManager.Listener {
            override fun onCompleted(mediaItem: MediaItem) {
                if (mediaItem == preloadingItem) logError("$preloadLog ready page=${mediaItem.mediaId}")
            }

            override fun onError(exception: PreloadException) {
                val item = preloadingItem ?: return
                if (item != exception.mediaItem) return
                // Leave the failed target marked until it changes, so playback can load it normally.
                preloadManager.remove(item)
                preloadManager.invalidate()
                logError("$preloadLog failed page=${item.mediaId} type=${exception.cause?.javaClass?.simpleName}")
            }
        })
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = onPlaying(isPlaying)

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) syncPreload()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (!failed && active >= 0) {
                    ui.loading.isVisible = playbackState == Player.STATE_BUFFERING
                }
                if (playbackState == Player.STATE_ENDED && active >= 0 && !failed &&
                    pages.currentItem == active && pages.scrollState == ViewPager2.SCROLL_STATE_IDLE
                ) onEnded()
            }

            override fun onRenderedFirstFrame() {
                rendered = true
                target?.binding?.poster?.isVisible = false
                onFirstFrame()
            }

            override fun onPlayerError(error: PlaybackException) {
                prepareNext(player.currentPosition.coerceAtLeast(0))
            }
        })
    }

    @Suppress("NotifyDataSetChanged")
    fun replace(newItems: List<Page>, index: Int = 0, position: Long = 0) {
        if (active >= 0) player.pause()
        detach()
        active = -1
        player.clearMediaItems()
        preloadManager.reset()
        preloadingItem = null
        playingPreloadedItem = null
        items = newItems
        positions.clear()
        initialPosition = position.coerceAtLeast(0)
        adapter.notifyDataSetChanged()
        if (items.isNotEmpty()) {
            pages.setCurrentItem(index.coerceIn(items.indices), false)
            scheduleSelection()
        }
    }

    fun append(newItems: List<Page>) {
        if (newItems.isEmpty()) return
        val start = items.size
        items = items + newItems
        adapter.notifyItemRangeInserted(start, newItems.size)
        syncPreload()
    }

    fun updateStreams(index: Int, streams: List<EpisodeStream>, resumeAt: Long) {
        if (index !in items.indices) return
        items = items.toMutableList().apply { this[index] = this[index].copy(streams = streams) }
        if (active == index) open(resumeAt)
        else if (index == active + 1) syncPreload()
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

    fun select(index: Int) {
        if (index in items.indices) pages.setCurrentItem(index, true)
    }

    fun setUserInputEnabled(value: Boolean) {
        pages.isUserInputEnabled = value
    }

    fun setAllowed(value: Boolean) {
        allowed = value
        syncPlay()
    }

    fun suspendPlayback(value: Boolean) {
        suspended = value
        syncPlay()
    }

    fun clearPendingPreload() {
        val item = preloadingItem ?: return
        preloadingItem = null
        if (preloadManager.remove(item)) preloadManager.invalidate()
    }

    fun togglePause() {
        if (failed || active == -1) return
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0)
            userPaused = false
        } else {
            userPaused = !userPaused
        }
        target?.binding?.playIcon?.isVisible = userPaused
        syncPlay()
    }

    fun setSpeed(speed: Float) = player.setPlaybackSpeed(speed)
    fun seekTo(position: Long) = player.seekTo(position.coerceIn(0, duration))

    fun setQuality(value: String?) {
        if (quality == value) return
        quality = value
        if (active >= 0) open(position)
    }

    fun retry() {
        if (active >= 0) open(position)
    }

    fun release() {
        released = true
        player.pause()
        pages.unregisterOnPageChangeCallback(pageCallback)
        detach()
        pages.adapter = null
        player.release()
        preloadManager.release()
    }

    private fun scheduleSelection() {
        pages.post {
            if (released || pages.scrollState != ViewPager2.SCROLL_STATE_IDLE) return@post
            val index = pages.currentItem
            if (index !in items.indices) return@post
            if (active != index) {
                val resumeAt = if (active < 0) initialPosition else positions[index] ?: 0L
                if (active >= 0) {
                    val ended = player.playbackState == Player.STATE_ENDED
                    onLeave(active, position, duration)
                    positions[active] = if (ended) 0L else position
                    player.pause()
                }
                detach()
                active = index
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

    private fun open(resumeAt: Long) {
        player.pause()
        failed = false
        retryPosition = resumeAt
        choices = items[active].streams.playbackChoices(quality)
        nextChoice = 0
        prepareNext(resumeAt)
    }

    private fun prepareNext(resumeAt: Long) {
        rendered = false
        target?.binding?.poster?.isVisible = true
        val choice = choices.getOrNull(nextChoice++)
        if (choice == null) {
            failed = true
            retryPosition = resumeAt
            player.pause()
            onPlaybackFailed()
            showRequestState(false, Notice.PLAY_FAILED)
            syncPreload()
            return
        }
        showRequestState(true)
        val item = choice.mediaItem(active)
        val preloadedSource = if (resumeAt == 0L && item == preloadingItem) {
            preloadManager.getMediaSource(item)
        } else null
        val previousSource = playingPreloadedItem
        playingPreloadedItem = if (preloadedSource != null) item else null
        if (preloadedSource != null) {
            preloadingItem = null
            player.setMediaSource(preloadedSource)
            logError("$preloadLog reuse page=${item.mediaId}")
        } else {
            player.setMediaItem(item, resumeAt)
        }
        previousSource?.let { preloadManager.remove(it) }
        preloadManager.setCurrentPlayingIndex(active)
        player.prepare()
        syncPlay()
    }

    private fun OwnStreamChoice.mediaItem(index: Int): MediaItem =
        MediaItem.Builder().setMediaId(index.toString()).setUri(url).apply {
            val path = url.substringBefore('?').substringBefore('#')
            if (format.equals("hls", true) || format.equals("m3u8", true) ||
                path.endsWith(".m3u8", true)
            ) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()

    private fun syncPreload() {
        // Page callbacks can change playback before the new page takes its preloaded source.
        if (released || switchingPage) return
        val index = active + 1
        val nextItem = if (active >= 0 && positions[index].let { it == null || it == 0L }) {
            items.getOrNull(index)?.streams?.playbackChoices(quality)?.firstOrNull()?.mediaItem(index)
        } else null
        if (nextItem == preloadingItem) return

        clearPendingPreload()
        if (nextItem != null && allowed && !suspended && player.isPlaying && active == pages.currentItem &&
            pages.scrollState == ViewPager2.SCROLL_STATE_IDLE
        ) {
            preloadingItem = nextItem
            preloadManager.add(nextItem, index)
            logError("$preloadLog request page=$index")
            preloadManager.invalidate()
        }
    }

    private fun syncPlay() {
        player.playWhenReady = allowed && !suspended && !userPaused && !failed &&
            target != null && active == pages.currentItem && pages.scrollState == ViewPager2.SCROLL_STATE_IDLE
        syncPreload()
    }

    private fun attachCurrent() {
        val holder = recycler.findViewHolderForAdapterPosition(active) as? SurfaceHolder ?: return
        if (target == holder) return
        detach()
        target = holder
        holder.binding.playerView.player = player
        holder.binding.poster.isVisible = !rendered
        holder.binding.playIcon.isVisible = userPaused
    }

    private fun detach() {
        target?.binding?.apply {
            playerView.player = null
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
            if (fillViewport) binding.playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            return SurfaceHolder(binding)
        }

        override fun onBindViewHolder(holder: SurfaceHolder, position: Int) {
            val binding = holder.binding
            val posterPlaceholder = ColorDrawable(Color.BLACK)
            Glide.with(binding.poster)
                .load(items[position].cover)
                .placeholder(posterPlaceholder)
                .error(posterPlaceholder)
                .into(binding.poster)
            val tap = {
                if (active == holder.bindingAdapterPosition) onTap()
            }
            binding.root.setOnClickListener { tap() }
            binding.playerView.setOnClickListener { tap() }
        }

        override fun onViewAttachedToWindow(holder: SurfaceHolder) = scheduleSelection()

        override fun onViewDetachedFromWindow(holder: SurfaceHolder) {
            if (target == holder) {
                detach()
                syncPlay()
            }
        }
    }
}
