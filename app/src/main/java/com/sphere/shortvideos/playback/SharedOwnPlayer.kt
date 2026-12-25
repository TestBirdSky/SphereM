package com.sphere.shortvideos.playback

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.sphere.shortvideos.logError
import com.sphere.shortvideos.mApp
import kotlin.math.abs

/**
 * 全局自有剧双实例热切换播放器池（对标 FreeReels PlayerControllerCache + RenderBindingOwnership）：
 * 1. 双 ExoPlayer 实例池：
 *    - activeSlot：当前正在播放的主播放器（持有音频焦点）；
 *    - warmSlot：首帧渲染后在后台预热的副播放器（playWhenReady=false、静音、无音频焦点），
 *      提前完成清单解析、MediaCodec 初始化与首帧解码，滑动切换时直接交换槽位秒开，
 *      且旧主播自动降级为 warmSlot，上滑回看上一部同样秒开；
 * 2. 调优短剧起播缓冲（DefaultLoadControl：500ms 起播 / 1200ms 复播）+ SimpleCache 本地磁盘缓存；
 * 3. 单调递增的渲染所有权 Token + 无暂停跨 Activity 交接窗口（beginHandoff）：
 *    - ForYou ↔ 详情页跳转时不断流、不 pause，配合 PlayerView.switchTargetView 热切 Surface；
 *    - 旧页面 onPause / onDestroy 时校验所有权与交接状态，绝不误停新页面正在播的流；
 *    - 交接期间附带 TextureView 最后一帧截图兜底，消除闪黑与静态封面跳变。
 */
@OptIn(UnstableApi::class)
internal object SharedOwnPlayer {

    interface Owner {
        val ownerTag: String
        fun onOwnershipRevoked()
    }

    private class PlayerSlot(
        val slotName: String,
        val player: ExoPlayer,
    ) {
        var mediaKey: String? = null
        var streamUrl: String? = null
        var isFirstFrameRendered: Boolean = false
        var hasError: Boolean = false
        var targetPositionMs: Long = 0L

        fun isHealthy(): Boolean {
            if (hasError || player.playerError != null) return false
            val state = player.playbackState
            return state != Player.STATE_IDLE && state != Player.STATE_ENDED && player.currentMediaItem != null
        }

        fun matches(key: String?, candidateUrls: List<String>): Boolean {
            if (!isHealthy()) return false
            val keyMatch = !key.isNullOrBlank() && key == mediaKey
            val urlMatch = !streamUrl.isNullOrBlank() && candidateUrls.isNotEmpty() && streamUrl in candidateUrls
            return keyMatch || urlMatch
        }

        fun matchesUrl(key: String?, url: String): Boolean {
            if (!isHealthy()) return false
            val keyMatch = !key.isNullOrBlank() && key == mediaKey
            val urlMatch = !streamUrl.isNullOrBlank() && streamUrl == url
            return keyMatch || urlMatch
        }
    }

    private const val HANDOFF_TIMEOUT_MS = 2_000L

    private val mainHandler = Handler(Looper.getMainLooper())

    private var activeSlot: PlayerSlot? = null
    private var warmSlot: PlayerSlot? = null

    private var currentOwner: Owner? = null
    private var currentToken: Long = 0L
    private var currentListener: Player.Listener? = null
    private var attachedView: PlayerView? = null

    // 跨 Activity 无暂停交接状态
    private var handoffOwner: Owner? = null
    private var handoffMediaKey: String? = null
    private var handoffDeadlineMs: Long = 0L
    private var handoffSnapshot: Bitmap? = null
    private var handoffSnapshotKey: String? = null

    private val handoffTimeoutTask = Runnable {
        val pendingOwner = handoffOwner ?: return@Runnable
        clearHandoffInternal(keepSnapshot = false)
        // 如果 2 秒后仍无人接管（例如跳转被取消或退到后台），安全暂停防止后台漏音
        if (currentOwner === pendingOwner) {
            activeSlot?.player?.let { p ->
                p.playWhenReady = false
                p.pause()
            }
            logError("SharedOwnPlayer handoff timeout -> auto paused owner=${pendingOwner.ownerTag}")
        }
    }

    val activeMediaKey: String?
        get() = activeSlot?.mediaKey

    val activeStreamUrl: String?
        get() = activeSlot?.streamUrl

    val isFirstFrameRendered: Boolean
        get() = activeSlot?.isFirstFrameRendered == true

    private fun createLoadControl(): DefaultLoadControl =
        DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 12_000,
                /* maxBufferMs = */ 30_000,
                /* bufferForPlaybackMs = */ 500,
                /* bufferForPlaybackAfterRebufferMs = */ 1_200,
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

    private fun createSlot(slotName: String, handleAudioFocus: Boolean): PlayerSlot {
        val appContext = mApp.applicationContext
        val mediaSourceFactory = OwnMediaCache.createMediaSourceFactory(appContext)
        val player = ExoPlayer.Builder(appContext)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(createLoadControl())
            .build()
            .apply {
                setAudioAttributes(AudioAttributes.DEFAULT, handleAudioFocus)
                setHandleAudioBecomingNoisy(true)
                if (!handleAudioFocus) {
                    volume = 0f
                }
            }
        val slot = PlayerSlot(slotName, player)
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                slot.isFirstFrameRendered = true
            }

            override fun onPlayerError(error: PlaybackException) {
                slot.hasError = true
                slot.isFirstFrameRendered = false
            }
        })
        return slot
    }

    private fun ensureActiveSlot(): PlayerSlot {
        activeSlot?.let { return it }
        return createSlot("slotA", handleAudioFocus = true).also { activeSlot = it }
    }

    private fun ensureWarmSlot(): PlayerSlot {
        warmSlot?.let { return it }
        return createSlot("slotB", handleAudioFocus = false).also { warmSlot = it }
    }

    fun isOwner(owner: Owner): Boolean = currentOwner === owner

    fun currentToken(owner: Owner): Long = if (isOwner(owner)) currentToken else -1L

    /**
     * 申请播放器持有权：
     * - 递增所有权 Token，安全替换监听者，但保留 attachedView 直到新页面 attachView 时
     *   用 PlayerView.switchTargetView 零黑屏热切换 Surface；
     * - 保留 activeSlot 与 warmSlot 的解码缓冲，不打断正在播放的音视频流。
     */
    fun acquire(owner: Owner, listener: Player.Listener): Long {
        val slot = ensureActiveSlot()
        val player = slot.player
        clearHandoffInternal(keepSnapshot = true)

        if (currentOwner === owner) {
            if (currentListener !== listener) {
                currentListener?.let { player.removeListener(it) }
                currentListener = listener
                player.addListener(listener)
            }
            return currentToken
        }

        val previousOwner = currentOwner
        val previousListener = currentListener

        currentOwner = owner
        currentToken += 1L
        previousListener?.let { player.removeListener(it) }
        currentListener = listener
        player.addListener(listener)

        previousOwner?.onOwnershipRevoked()
        logError("SharedOwnPlayer acquire token=$currentToken -> ${owner.ownerTag} (from ${previousOwner?.ownerTag})")
        return currentToken
    }

    /**
     * 标记即将进行跨 Activity 无暂停交接（例如 ForYou -> 详情页 或 详情页 -> ForYou）：
     * - 在交接窗口（2 秒）内，旧页面的 onPause/setAllowed(false) 不会调用 pause()；
     * - 顺手抓取当前 TextureView 最后一帧截图供新页面过渡兜底。
     */
    fun beginHandoff(owner: Owner, targetMediaKey: String? = null) {
        if (!isOwner(owner)) return
        val slot = activeSlot ?: return
        if (!slot.isHealthy()) return
        val key = targetMediaKey?.takeIf(String::isNotBlank) ?: slot.mediaKey
        handoffOwner = owner
        handoffMediaKey = key
        handoffDeadlineMs = SystemClock.elapsedRealtime() + HANDOFF_TIMEOUT_MS
        val snapshot = captureAttachedFrame()
        if (snapshot != null && !key.isNullOrBlank()) {
            handoffSnapshot = snapshot
            handoffSnapshotKey = key
        }
        mainHandler.removeCallbacks(handoffTimeoutTask)
        mainHandler.postDelayed(handoffTimeoutTask, HANDOFF_TIMEOUT_MS)
        logError("SharedOwnPlayer beginHandoff owner=${owner.ownerTag} key=$key hasSnap=${snapshot != null}")
    }

    fun isHandoffActiveFor(owner: Owner): Boolean =
        isOwner(owner) &&
            handoffOwner === owner &&
            SystemClock.elapsedRealtime() <= handoffDeadlineMs

    fun cancelHandoff(owner: Owner) {
        if (handoffOwner === owner) {
            clearHandoffInternal(keepSnapshot = false)
        }
    }

    fun peekHandoffSnapshot(mediaKey: String?): Bitmap? {
        if (mediaKey.isNullOrBlank()) return null
        val snap = handoffSnapshot ?: return null
        if (snap.isRecycled) return null
        return if (handoffSnapshotKey == mediaKey) snap else null
    }

    fun consumeHandoffSnapshot(mediaKey: String?): Bitmap? {
        val snap = peekHandoffSnapshot(mediaKey) ?: return null
        handoffSnapshot = null
        handoffSnapshotKey = null
        return snap
    }

    private fun captureAttachedFrame(): Bitmap? = runCatching {
        val tv = attachedView?.videoSurfaceView as? TextureView ?: return null
        if (!tv.isAvailable || tv.width <= 0 || tv.height <= 0) return null
        // 降采样到 1/2 尺寸，抓取耗时 < 3ms 且内存占用极小
        val w = (tv.width / 2).coerceAtLeast(1)
        val h = (tv.height / 2).coerceAtLeast(1)
        tv.getBitmap(w, h)
    }.getOrNull()

    private fun clearHandoffInternal(keepSnapshot: Boolean) {
        mainHandler.removeCallbacks(handoffTimeoutTask)
        handoffOwner = null
        handoffMediaKey = null
        handoffDeadlineMs = 0L
        if (!keepSnapshot) {
            handoffSnapshot = null
            handoffSnapshotKey = null
        }
    }

    /**
     * 页面销毁释放持有权：
     * - 仅当前合法持有者（且未处于交接窗口）才会暂停播放器；
     * - 若新页面已抢走所有权（如详情页 onDestroy 晚于首页 onResume），此处为完全 NO-OP，绝不误伤。
     */
    fun releaseOwner(owner: Owner, clearMedia: Boolean = false) {
        if (!isOwner(owner)) return
        val inHandoff = isHandoffActiveFor(owner)
        val slot = activeSlot ?: return
        val player = slot.player

        attachedView?.let { oldView ->
            if (oldView.player === player) {
                oldView.player = null
            }
        }
        attachedView = null
        currentListener?.let { player.removeListener(it) }
        currentListener = null

        if (!inHandoff) {
            player.playWhenReady = false
            player.pause()
            clearHandoffInternal(keepSnapshot = false)
        }
        if (clearMedia) {
            clearHandoffInternal(keepSnapshot = false)
            player.clearMediaItems()
            slot.mediaKey = null
            slot.streamUrl = null
            slot.isFirstFrameRendered = false
            slot.hasError = false
        }
        currentOwner = null
        logError("SharedOwnPlayer release -> ${owner.ownerTag} inHandoff=$inHandoff clearMedia=$clearMedia")
    }

    /**
     * 热切换渲染目标 View：优先使用 Media3 官方 PlayerView.switchTargetView 避免中间空窗黑屏。
     */
    fun attachView(owner: Owner, view: PlayerView) {
        if (!isOwner(owner)) return
        val player = activeSlot?.player ?: return
        val prev = attachedView
        if (prev === view && view.player === player) return
        if (prev != null && prev !== view && prev.player === player) {
            PlayerView.switchTargetView(player, prev, view)
        } else {
            view.player = player
        }
        attachedView = view
    }

    fun detachView(owner: Owner, view: PlayerView, force: Boolean = false) {
        val player = activeSlot?.player
        if (attachedView === view) {
            if (isOwner(owner) || force) {
                if (view.player === player) {
                    view.player = null
                }
                attachedView = null
            }
        } else if (view.player === player && !isOwner(owner)) {
            view.player = null
        }
    }

    /**
     * 判断当前主槽位或预热槽位是否已就绪同一媒体流（支持仅凭 mediaKey 匹配，供详情页零等待接管）。
     */
    fun canAdoptCurrentStream(mediaKey: String?, candidateUrls: List<String> = emptyList()): Boolean {
        if (activeSlot?.matches(mediaKey, candidateUrls) == true) return true
        if (warmSlot?.matches(mediaKey, candidateUrls) == true) return true
        return false
    }

    /**
     * 无缝接管主槽位（或将预热槽位秒级晋升为主槽位）：不重新 prepare。
     */
    fun adoptCurrentStream(
        owner: Owner,
        mediaKey: String?,
        candidateUrls: List<String> = emptyList(),
        resumeAt: Long = 0L,
        seekIfDiffMs: Long = 2_500L,
    ): Boolean {
        if (!isOwner(owner)) return false
        val active = activeSlot
        if (active != null && active.matches(mediaKey, candidateUrls)) {
            if (!mediaKey.isNullOrBlank()) active.mediaKey = mediaKey
            seekIfNeeded(active.player, resumeAt, seekIfDiffMs)
            logError("SharedOwnPlayer seamless adopt active key=${active.mediaKey} pos=${active.player.currentPosition}")
            return true
        }
        val warm = warmSlot
        if (warm != null && warm.matches(mediaKey, candidateUrls)) {
            promoteWarmSlot(mediaKey, resumeAt, seekIfDiffMs)
            logError("SharedOwnPlayer seamless promote warm -> active key=${activeSlot?.mediaKey} state=${activeSlot?.player?.playbackState}")
            return true
        }
        return false
    }

    /**
     * 准备新流（优先命中并晋升 warmSlot，未命中再在 activeSlot 上 prepare）。
     * 返回 true 表示命中了双实例预热槽位（免 MediaCodec 重建）。
     */
    fun prepareOrPromoteStream(
        owner: Owner,
        mediaItem: MediaItem,
        url: String,
        mediaKey: String?,
        resumeAt: Long,
        playbackSpeed: Float,
    ): Boolean {
        if (!isOwner(owner)) return false
        ensureActiveSlot()

        val warm = warmSlot
        if (warm != null && warm.matchesUrl(mediaKey, url)) {
            promoteWarmSlot(mediaKey, resumeAt, seekIfDiffMs = 1_500L)
            activeSlot?.player?.setPlaybackSpeed(playbackSpeed)
            logError("SharedOwnPlayer promote warm HIT key=$mediaKey state=${activeSlot?.player?.playbackState}")
            return true
        }

        val slot = ensureActiveSlot()
        val player = slot.player
        slot.isFirstFrameRendered = false
        slot.hasError = false
        slot.mediaKey = mediaKey
        slot.streamUrl = url
        slot.targetPositionMs = resumeAt.coerceAtLeast(0L)
        player.setAudioAttributes(AudioAttributes.DEFAULT, true)
        player.volume = 1f
        player.setPlaybackSpeed(playbackSpeed)
        player.setMediaItem(mediaItem, resumeAt.coerceAtLeast(0L))
        player.prepare()
        return false
    }

    /**
     * 将预热好的 warmSlot 与当前 activeSlot 互换：
     * - 旧 activeSlot 静音暂停后退居 warmSlot（保留解码现场，支持上滑秒回看）；
     * - 原 warmSlot 接管监听器、音频焦点、音量与渲染 View。
     */
    private fun promoteWarmSlot(mediaKey: String?, resumeAt: Long, seekIfDiffMs: Long) {
        val oldActive = activeSlot ?: return
        val nextActive = warmSlot ?: return

        val listener = currentListener
        val targetView = attachedView

        // 1. 剥离旧主槽位的监听与画面，静音降级为 warmSlot
        listener?.let { oldActive.player.removeListener(it) }
        if (targetView != null && targetView.player === oldActive.player) {
            targetView.player = null
        }
        oldActive.player.playWhenReady = false
        oldActive.player.pause()
        oldActive.player.volume = 0f
        oldActive.player.setAudioAttributes(AudioAttributes.DEFAULT, false)

        // 2. 交换槽位引用
        activeSlot = nextActive
        warmSlot = oldActive

        // 3. 激活新主槽位
        if (!mediaKey.isNullOrBlank()) nextActive.mediaKey = mediaKey
        nextActive.player.setAudioAttributes(AudioAttributes.DEFAULT, true)
        nextActive.player.volume = 1f
        listener?.let { nextActive.player.addListener(it) }
        if (targetView != null) {
            targetView.player = nextActive.player
        }
        seekIfNeeded(nextActive.player, resumeAt, seekIfDiffMs)
    }

    private fun seekIfNeeded(player: ExoPlayer, resumeAt: Long, seekIfDiffMs: Long) {
        if (resumeAt <= 0L) return
        val cur = player.currentPosition.coerceAtLeast(0L)
        if (abs(cur - resumeAt) >= seekIfDiffMs) {
            val dur = player.duration.coerceAtLeast(0L)
            val target = if (dur > 0L) resumeAt.coerceIn(0L, dur) else resumeAt
            player.seekTo(target)
        }
    }

    /**
     * 首帧渲染后预热下一部/下一集到 warmSlot（双实例解码器预热）：
     * - 仅在 warmSlot 当前不是同一条健康流时才重新 prepare；
     * - 不会在 ViewPager 拖动过程中被清空，彻底修复旧版滑动即删预加载的 Bug。
     */
    fun preheatNext(
        owner: Owner,
        mediaItem: MediaItem?,
        url: String?,
        mediaKey: String?,
        resumeAt: Long = 0L,
    ): Boolean {
        if (!isOwner(owner)) return false
        if (mediaItem == null || url.isNullOrBlank()) return false
        // 如果已经在主槽位播放，无需预热
        if (activeSlot?.matchesUrl(mediaKey, url) == true) return false

        val warm = ensureWarmSlot()
        val desiredPos = resumeAt.coerceAtLeast(0L)
        if (warm.matchesUrl(mediaKey, url) && abs(warm.targetPositionMs - desiredPos) < 1_500L) {
            return false
        }

        warm.hasError = false
        warm.isFirstFrameRendered = false
        warm.mediaKey = mediaKey
        warm.streamUrl = url
        warm.targetPositionMs = desiredPos

        val player = warm.player
        player.playWhenReady = false
        player.volume = 0f
        player.setAudioAttributes(AudioAttributes.DEFAULT, false)
        player.setMediaItem(mediaItem, desiredPos)
        player.prepare()
        logError("SharedOwnPlayer preheat warm key=$mediaKey pos=$desiredPos")
        return true
    }

    fun clearPendingPreload(owner: Owner) {
        if (!isOwner(owner)) return
        // 不再粗暴销毁 warmSlot 解码器，仅暂停后台磁盘预下载队列
        OwnMediaCache.cancelDiskPreload()
    }

    fun setPlayWhenReady(owner: Owner, playWhenReady: Boolean) {
        if (!isOwner(owner)) return
        if (!playWhenReady && isHandoffActiveFor(owner)) return
        activeSlot?.player?.playWhenReady = playWhenReady
    }

    fun pause(owner: Owner) {
        if (!isOwner(owner)) return
        if (isHandoffActiveFor(owner)) return
        activeSlot?.player?.pause()
    }

    fun seekTo(owner: Owner, positionMs: Long) {
        if (!isOwner(owner)) return
        val player = activeSlot?.player ?: return
        val dur = player.duration.coerceAtLeast(0L)
        val clamped = if (dur > 0L) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
        player.seekTo(clamped)
    }

    fun setSpeed(owner: Owner, speed: Float) {
        if (!isOwner(owner)) return
        activeSlot?.player?.setPlaybackSpeed(speed)
    }

    fun currentPosition(owner: Owner): Long {
        if (!isOwner(owner)) return 0L
        return activeSlot?.player?.currentPosition?.coerceAtLeast(0L) ?: 0L
    }

    fun duration(owner: Owner): Long {
        if (!isOwner(owner)) return 0L
        return activeSlot?.player?.duration?.coerceAtLeast(0L) ?: 0L
    }

    fun isPlaying(owner: Owner): Boolean = isOwner(owner) && (activeSlot?.player?.isPlaying == true)

    fun playbackState(owner: Owner): Int =
        if (isOwner(owner)) activeSlot?.player?.playbackState ?: Player.STATE_IDLE else Player.STATE_IDLE
}
