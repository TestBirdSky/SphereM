package com.sphere.shortvideos.helper

import com.bytedance.sdk.shortplay.api.PSSDK
import com.bytedance.sdk.shortplay.api.PSSDK.QueryRequestParameters
import com.bytedance.sdk.shortplay.api.ShortPlay
import com.sphere.shortvideos.database
import com.sphere.shortvideos.logError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Calendar
import kotlin.coroutines.resume

/**
 * 首页 Banner 与详情页返回推荐共用的热门剧推荐池（PSSDK.requestPopularDrama，按 T-1 播放量排序）
 */
object DramaRecommendPool {

    private const val CACHE_DURATION_MS = 30 * 60 * 1000L
    private const val REQUEST_COUNT = 100
    private const val BANNER_COUNT = 5
    private const val BACK_RECOMMEND_COUNT = 10

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    @Volatile
    private var cache: List<ShortPlay> = emptyList()

    @Volatile
    private var loadedAtMs: Long = 0L

    private fun isFresh() = cache.isNotEmpty() && System.currentTimeMillis() - loadedAtMs < CACHE_DURATION_MS

    /** 缓存过期或为空时请求接口；并发调用合并为一次请求，失败时保留旧缓存 */
    suspend fun load(): List<ShortPlay> = mutex.withLock {
        if (isFresh()) return cache
        val result = requestPopularDrama()
        if (!result.isNullOrEmpty()) {
            cache = result.distinctBy { it.id }
            loadedAtMs = System.currentTimeMillis()
        }
        cache
    }

    fun prefetch() {
        if (isFresh()) return
        scope.launch { load() }
    }

    suspend fun pickBanner(): List<ShortPlay> = load().shuffled().take(BANNER_COUNT)

    /** 返回推荐不等待网络：只用已有缓存，排除当前剧和今天看过的剧 */
    suspend fun pickBackRecommend(currentDramaId: Long): List<ShortPlay> = withContext(Dispatchers.IO) {
        val pool = cache
        if (pool.isEmpty()) {
            prefetch()
            return@withContext emptyList()
        }
        val watchedToday = runCatching {
            database.historyDao().getDramaIdsWatchedSince(startOfToday()).toSet()
        }.getOrDefault(emptySet())
        pool.filter { it.id != currentDramaId && it.id.toString() !in watchedToday }
            .shuffled()
            .take(BACK_RECOMMEND_COUNT)
    }

    private fun startOfToday(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private suspend fun requestPopularDrama(): List<ShortPlay>? = suspendCancellableCoroutine { continuation ->
        val queryRequestParameters = QueryRequestParameters()
        queryRequestParameters.index = 1
        queryRequestParameters.count = REQUEST_COUNT;
        // 分类ID集合
        queryRequestParameters.categoryIds = null

        PSSDK.requestPopularDrama(queryRequestParameters, object : PSSDK.FeedListResultListener {
            override fun onFail(errorInfo: PSSDK.ErrorInfo?) {
                logError("requestPopularDrama fail-->${errorInfo?.code},${errorInfo?.msg}")
                if (continuation.isActive) continuation.resume(null)
            }

            override fun onSuccess(result: PSSDK.FeedListLoadResult<ShortPlay>?) {
                if (continuation.isActive) continuation.resume(result?.dataList)
            }
        });
    }
}
