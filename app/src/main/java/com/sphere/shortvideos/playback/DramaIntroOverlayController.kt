package com.sphere.shortvideos.playback

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.text.TextUtils
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleCoroutineScope
import com.sphere.shortvideos.R
import com.sphere.shortvideos.helper.mmkv.mmkvIns
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 播放详情页底部短剧详情与简介双态控制器：
 * - FULL_FEATURED（首进第 1 集前 2 分钟）：2 行标题 + 分类/集数 + 2 行简介 + More 展开；
 *   独立于控制栏常驻显示，进入沉浸式时平滑下移贴底，呼出控制栏时平滑回位；
 * - COMPACT（超过 2 分钟或切到后续集数）：收缩为「1 行标题 + 1 行简介 + More」，
 *   跟随控制栏一起显隐（沉浸式时隐藏），随时可点 More 展开完整简介并暂停控制栏自动隐藏倒计时。
 */
class DramaIntroOverlayController(
    private val scope: LifecycleCoroutineScope,
    private val container: View,
    private val titleView: TextView,
    private val metaView: TextView,
    private val descView: TextView,
    private val toggleView: TextView,
    private val duplicateTitleView: View,
    private val onVisibilityChanged: ((Boolean) -> Unit)? = null,
    private val onExpandedChanged: ((Boolean) -> Unit)? = null,
) {
    private enum class Mode { NONE, FULL_FEATURED, COMPACT }

    private var mode: Mode = Mode.NONE
    private var dramaId: String? = null
    private var initialEpisode: Int? = null
    private var hasMeta = false
    private var hasDesc = false
    private var isExpanded = false
    private var isResumed = false
    private var controlsVisible = true
    private var forceHiddenInImmersive = false
    private var suppressedBySheet = false
    private var lastDropOffsetPx = 0f
    private var elapsedMs = 0L
    private var tickerJob: Job? = null

    val isFeaturedPeriod: Boolean get() = mode == Mode.FULL_FEATURED
    val isExpandedNow: Boolean get() = isExpanded

    init {
        container.setOnClickListener { toggleExpand() }
        toggleView.setOnClickListener { toggleExpand() }
    }

    fun bindDrama(
        id: String,
        episode: Int,
        title: String,
        meta: String,
        description: String,
    ) {
        dramaId = id
        initialEpisode = episode
        isExpanded = false

        val cleanTitle = title.trim()
        val cleanMeta = meta.trim()
        val cleanDesc = description.trim()
        hasMeta = cleanMeta.isNotEmpty()
        hasDesc = cleanDesc.isNotEmpty()

        if (cleanTitle.isEmpty() && cleanDesc.isEmpty()) {
            mode = Mode.NONE
            stopTicker()
            applyVisibility(animate = false)
            return
        }

        titleView.text = cleanTitle
        titleView.isVisible = cleanTitle.isNotEmpty()
        metaView.text = cleanMeta
        descView.ellipsize = TextUtils.TruncateAt.END
        descView.text = cleanDesc
        descView.isVisible = hasDesc

        val canShowFeatured = episode == 1 && !isPermanentlyCompact(id)
        if (canShowFeatured) {
            elapsedMs = loadElapsedMs(id)
            if (elapsedMs >= MAX_FEATURED_DURATION_MS) {
                markPermanentlyCompact(id)
                switchToMode(Mode.COMPACT, animate = false)
            } else {
                switchToMode(Mode.FULL_FEATURED, animate = false)
                if (isResumed) startTicker()
            }
        } else {
            switchToMode(Mode.COMPACT, animate = false)
        }
    }

    /**
     * 切集回调：一旦切到其他集（或非第 1 集），永久切换为精简态（1 行标题 + 1 行简介 + More）。
     */
    fun onEpisodeSelected(episode: Int) {
        val currentId = dramaId ?: return
        val first = initialEpisode
        if (first == null) {
            initialEpisode = episode
            if (episode != 1 && mode == Mode.FULL_FEATURED) {
                switchToMode(Mode.COMPACT, animate = true)
            }
            return
        }
        if (episode != first || episode != 1) {
            markPermanentlyCompact(currentId)
            if (mode == Mode.FULL_FEATURED) {
                switchToMode(Mode.COMPACT, animate = true)
            }
        }
    }

    /**
     * 响应底部控制栏显示/进入沉浸式隐藏：
     * - FULL_FEATURED 态：自动沉浸式时平滑下移贴底，手动清屏（forceHide=true）时一并隐藏；控制栏出现时平滑回位；
     * - COMPACT 态：跟随控制栏一起显隐（手动清屏时强制收起并隐藏，自动沉浸式展开读简介时保持可见）。
     */
    fun onControlsVisibilityChanged(visible: Boolean, dropOffsetPx: Float = 0f, forceHide: Boolean = false) {
        controlsVisible = visible
        forceHiddenInImmersive = !visible && forceHide
        if (dropOffsetPx > 0f) {
            lastDropOffsetPx = dropOffsetPx
        }
        if (mode == Mode.NONE) return
        if (forceHiddenInImmersive && isExpanded) {
            isExpanded = false
            applyTextStyleForCurrentState(animateLines = false)
            onExpandedChanged?.invoke(false)
        }
        if (mode == Mode.COMPACT) {
            if (!visible && isExpanded && !forceHiddenInImmersive) {
                // 展开读简介时不被自动隐藏倒计时强行隐藏
                return
            }
            container.animate().cancel()
            container.translationY = 0f
            applyVisibility(animate = true)
        } else if (mode == Mode.FULL_FEATURED) {
            if (forceHiddenInImmersive) {
                applyVisibility(animate = true)
                return
            }
            applyVisibility(animate = false)
            val targetTy = if (visible) 0f else lastDropOffsetPx
            container.animate().cancel()
            container.animate()
                .translationY(targetTy)
                .setDuration(220L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    fun setSuppressedBySheet(suppressed: Boolean) {
        if (suppressedBySheet == suppressed) return
        suppressedBySheet = suppressed
        if (suppressed && isExpanded) {
            isExpanded = false
            applyTextStyleForCurrentState(animateLines = false)
            onExpandedChanged?.invoke(false)
        }
        applyVisibility(animate = false)
    }

    fun onResume() {
        isResumed = true
        if (mode == Mode.FULL_FEATURED) startTicker()
    }

    fun onPause() {
        isResumed = false
        stopTicker()
        dramaId?.let { saveElapsedMs(it, elapsedMs) }
    }

    fun release() {
        isResumed = false
        stopTicker()
        dramaId?.let { saveElapsedMs(it, elapsedMs) }
    }

    private fun switchToMode(target: Mode, animate: Boolean) {
        val prev = mode
        mode = target
        if (target != Mode.FULL_FEATURED) {
            stopTicker()
        }
        if (prev == Mode.FULL_FEATURED && target == Mode.COMPACT && isExpanded) {
            isExpanded = false
            onExpandedChanged?.invoke(false)
        }
        applyTextStyleForCurrentState(animateLines = animate && prev != Mode.NONE)
        if (target == Mode.COMPACT) {
            if (controlsVisible || isExpanded) {
                container.animate().cancel()
                container.animate()
                    .translationY(0f)
                    .setDuration(180L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        } else if (target == Mode.FULL_FEATURED && !controlsVisible && lastDropOffsetPx > 0f) {
            container.translationY = lastDropOffsetPx
        }
        applyVisibility(animate = animate)
    }

    private fun applyTextStyleForCurrentState(animateLines: Boolean) {
        val collapsedDescLines = if (mode == Mode.FULL_FEATURED) FEATURED_DESC_LINES else COMPACT_DESC_LINES
        val targetDescLines = if (isExpanded) EXPANDED_DESC_LINES else collapsedDescLines
        titleView.maxLines = if (isExpanded || mode == Mode.FULL_FEATURED) FEATURED_TITLE_LINES else COMPACT_TITLE_LINES
        metaView.isVisible = hasMeta && (isExpanded || mode == Mode.FULL_FEATURED)

        if (hasDesc) {
            if (animateLines && descView.isVisible) {
                ObjectAnimator.ofInt(descView, "maxLines", descView.maxLines, targetDescLines).apply {
                    duration = 220L
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            descView.post { updateToggleVisibility() }
                        }
                    })
                    start()
                }
            } else {
                descView.maxLines = targetDescLines
                descView.post { updateToggleVisibility() }
            }
        } else {
            toggleView.isVisible = false
        }
    }

    private fun applyVisibility(animate: Boolean) {
        val shouldShow = when {
            suppressedBySheet || mode == Mode.NONE || forceHiddenInImmersive -> false
            mode == Mode.FULL_FEATURED -> true
            else -> controlsVisible || isExpanded
        }
        duplicateTitleView.alpha = if (mode != Mode.NONE) 0f else 1f
        if (shouldShow) {
            if (!container.isVisible) {
                container.animate().cancel()
                if (animate) {
                    container.alpha = 0f
                    container.isVisible = true
                    container.animate()
                        .alpha(1f)
                        .setDuration(180L)
                        .setListener(null)
                        .start()
                } else {
                    container.alpha = 1f
                    container.isVisible = true
                }
            } else {
                container.alpha = 1f
            }
            onVisibilityChanged?.invoke(true)
        } else {
            if (container.isVisible) {
                container.animate().cancel()
                if (animate) {
                    container.animate()
                        .alpha(0f)
                        .setDuration(180L)
                        .setListener(null)
                        .withEndAction {
                            container.isVisible = false
                            container.alpha = 1f
                            if (mode == Mode.COMPACT) {
                                container.translationY = 0f
                            }
                            onVisibilityChanged?.invoke(false)
                        }
                        .start()
                } else {
                    container.isVisible = false
                    container.alpha = 1f
                    if (mode == Mode.COMPACT) {
                        container.translationY = 0f
                    }
                    onVisibilityChanged?.invoke(false)
                }
            } else {
                if (mode == Mode.COMPACT) {
                    container.translationY = 0f
                }
                onVisibilityChanged?.invoke(false)
            }
        }
    }

    private fun toggleExpand() {
        if (!hasDesc || !toggleView.isVisible) return
        isExpanded = !isExpanded
        applyTextStyleForCurrentState(animateLines = true)
        onExpandedChanged?.invoke(isExpanded)
    }

    private fun updateToggleVisibility() {
        if (!hasDesc) {
            toggleView.isVisible = false
            return
        }
        if (isExpanded) {
            toggleView.setText(R.string.intro_less)
            toggleView.isVisible = true
            return
        }
        val limit = if (mode == Mode.FULL_FEATURED) FEATURED_DESC_LINES else COMPACT_DESC_LINES
        val layout = descView.layout
        val truncated = if (layout != null && layout.lineCount > 0) {
            layout.lineCount > limit || layout.getEllipsisCount(layout.lineCount - 1) > 0
        } else {
            hasMeta && mode == Mode.COMPACT
        }
        toggleView.setText(R.string.intro_more)
        // 精简态只要简介被截断或隐藏了分类/集数标签，都展示 More 供展开查看完整详情
        toggleView.isVisible = truncated || (mode == Mode.COMPACT && hasMeta)
    }

    private fun startTicker() {
        if (mode != Mode.FULL_FEATURED || tickerJob?.isActive == true) return
        val id = dramaId ?: return
        tickerJob = scope.launch {
            while (mode == Mode.FULL_FEATURED && isResumed) {
                delay(TICK_INTERVAL_MS)
                elapsedMs += TICK_INTERVAL_MS
                saveElapsedMs(id, elapsedMs)
                if (elapsedMs >= MAX_FEATURED_DURATION_MS) {
                    markPermanentlyCompact(id)
                    switchToMode(Mode.COMPACT, animate = true)
                    break
                }
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun isPermanentlyCompact(id: String): Boolean =
        mmkvIns.decodeBool(KEY_HIDDEN_PREFIX + id, false)

    private fun markPermanentlyCompact(id: String) {
        mmkvIns.encode(KEY_HIDDEN_PREFIX + id, true)
    }

    private fun loadElapsedMs(id: String): Long =
        mmkvIns.decodeLong(KEY_ELAPSED_PREFIX + id, 0L)

    private fun saveElapsedMs(id: String, value: Long) {
        mmkvIns.encode(KEY_ELAPSED_PREFIX + id, value)
    }

    companion object {
        private const val MAX_FEATURED_DURATION_MS = 2 * 60 * 1000L
        private const val TICK_INTERVAL_MS = 1000L
        private const val FEATURED_TITLE_LINES = 2
        private const val COMPACT_TITLE_LINES = 1
        private const val FEATURED_DESC_LINES = 2
        private const val COMPACT_DESC_LINES = 1
        private const val EXPANDED_DESC_LINES = 10
        private const val KEY_HIDDEN_PREFIX = "drama_intro_hidden_"
        private const val KEY_ELAPSED_PREFIX = "drama_intro_elapsed_"
    }
}
