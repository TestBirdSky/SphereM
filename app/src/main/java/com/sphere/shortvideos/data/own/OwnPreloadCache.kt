package com.sphere.shortvideos.data.own

import com.bumptech.glide.Glide
import com.sphere.shortvideos.data.DramaContentSource
import com.sphere.shortvideos.mApp
import com.sphere.shortvideos.playback.ForYouWatchHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 自有剧轻量内存预加载缓存：
 * 1. 开屏广告展示后若尚未缓存 For You 首屏数据，则后台静默预拉并预缓存首卡封面；
 * 2. 短时缓存剧集详情（5 分钟 TTL），供 For You 预拉下一卡续播流与进详情页秒开复用。
 */
object OwnPreloadCache {
    private const val FOR_YOU_TTL_MS = 3 * 60 * 1000L
    private const val DETAIL_TTL_MS = 5 * 60 * 1000L

    private data class CachedPage(val page: OwnCatalogPage, val cachedAtMs: Long)
    private data class CachedDetail(val detail: EditionDetail, val cachedAtMs: Long)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val preloadingForYou = AtomicBoolean(false)

    @Volatile
    private var cachedForYouFirstPage: CachedPage? = null

    private val detailCache = ConcurrentHashMap<EditionLookup, CachedDetail>()

    fun hasValidForYouCache(): Boolean {
        val cached = cachedForYouFirstPage ?: return false
        return System.currentTimeMillis() - cached.cachedAtMs <= FOR_YOU_TTL_MS && cached.page.cards.isNotEmpty()
    }

    /**
     * 仅在自有剧模式且当前无有效缓存时，在后台提前拉取 For You 首屏剧单并预缓存首图。
     */
    fun preloadForYouIfEmpty() {
        if (DramaContentSource.selected != DramaContentSource.OWN) return
        if (hasValidForYouCache()) return
        if (!preloadingForYou.compareAndSet(false, true)) return
        scope.launch {
            try {
                val first = OwnCatalog.forYou(1) ?: return@launch
                val combinedCards: List<OwnDramaCard>
                val finalNextPage: Int?
                if (first.nextPage != null && ForYouWatchHelper.areAllOwnWatched(first.cards)) {
                    val second = OwnCatalog.forYou(first.nextPage)
                    combinedCards = if (second != null) {
                        (first.cards + second.cards).distinctBy { it.lookup }
                    } else first.cards
                    finalNextPage = second?.nextPage ?: first.nextPage
                } else {
                    combinedCards = first.cards
                    finalNextPage = first.nextPage
                }
                val prioritized = ForYouWatchHelper.prioritizeOwn(combinedCards)
                if (prioritized.isNotEmpty()) {
                    cachedForYouFirstPage = CachedPage(
                        page = OwnCatalogPage(prioritized, finalNextPage),
                        cachedAtMs = System.currentTimeMillis(),
                    )
                    prioritized.firstOrNull()?.cover?.takeIf(String::isNotBlank)?.let { coverUrl ->
                        runCatching { Glide.with(mApp).load(coverUrl).preload() }
                    }
                }
            } finally {
                preloadingForYou.set(false)
            }
        }
    }

    fun consumeForYouFirstPage(): OwnCatalogPage? {
        val cached = cachedForYouFirstPage ?: return null
        cachedForYouFirstPage = null
        if (System.currentTimeMillis() - cached.cachedAtMs > FOR_YOU_TTL_MS) return null
        return cached.page
    }

    suspend fun getOrFetchDetail(lookup: EditionLookup, forceRefresh: Boolean = false): EditionDetail? {
        if (!forceRefresh) {
            val cached = detailCache[lookup]
            if (cached != null && System.currentTimeMillis() - cached.cachedAtMs <= DETAIL_TTL_MS) {
                return cached.detail
            }
        }
        val fetched = withContext(Dispatchers.IO) { OwnCatalog.detail(lookup) } ?: return null
        if (detailCache.size > 24) {
            detailCache.clear()
        }
        detailCache[lookup] = CachedDetail(fetched, System.currentTimeMillis())
        return fetched
    }
}
