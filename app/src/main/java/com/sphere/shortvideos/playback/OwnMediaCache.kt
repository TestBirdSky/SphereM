package com.sphere.shortvideos.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import com.sphere.shortvideos.logError
import com.sphere.shortvideos.mApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * 自有剧磁盘视频缓存与后台滑动窗口预下载队列：
 * - 进程唯一 SimpleCache 单例（150MB LRU 自动淘汰）；
 * - 后台按窗口顺序把后续 2~3 条视频的头部字节（MP4 前 1MB / HLS 播放列表 + 首 2 个分片）落盘，
 *   连滑多部剧也能直接命中本地磁盘；
 * - 配置 FLAG_IGNORE_CACHE_ON_ERROR，磁盘异常或空间不足时自动降级直连网络。
 */
@OptIn(UnstableApi::class)
internal object OwnMediaCache {
    private const val CACHE_DIR_NAME = "own_video_cache"
    private const val MAX_CACHE_BYTES = 150L * 1024L * 1024L // 150 MB
    private const val MP4_PRELOAD_BYTES = 1024L * 1024L      // 1 MB
    private const val HLS_PRELOAD_BUDGET_BYTES = 1024L * 1024L // 1 MB
    private const val HLS_MAX_SEGMENTS = 2

    private val lock = Any()
    private val preloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var cache: SimpleCache? = null

    @Volatile
    private var preloadJob: Job? = null

    @Volatile
    private var lastWindowUrls: List<String> = emptyList()

    private val completedUrls = ConcurrentHashMap.newKeySet<String>()

    private fun cacheDir(context: Context): File = File(context.applicationContext.cacheDir, CACHE_DIR_NAME)

    fun getOrCreateCache(context: Context = mApp): SimpleCache? {
        cache?.let { return it }
        synchronized(lock) {
            cache?.let { return it }
            return runCatching {
                val appContext = context.applicationContext
                val dir = cacheDir(appContext).apply { mkdirs() }
                SimpleCache(
                    dir,
                    LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES),
                    StandaloneDatabaseProvider(appContext),
                ).also { cache = it }
            }.onFailure {
                logError("OwnMediaCache init failed: ${it.message}")
            }.getOrNull()
        }
    }

    fun createDataSourceFactory(context: Context = mApp): DataSource.Factory {
        val appContext = context.applicationContext
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(12_000)
        val upstreamFactory = DefaultDataSource.Factory(appContext, httpFactory)
        val simpleCache = getOrCreateCache(appContext) ?: return upstreamFactory
        return CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun createMediaSourceFactory(context: Context = mApp): MediaSource.Factory =
        DefaultMediaSourceFactory(createDataSourceFactory(context))

    /**
     * 更新后台磁盘预加载窗口（按优先级顺序预下载后续 2~3 条视频头部数据到 SimpleCache）。
     * 串行单协程执行，避免与当前播放流抢占带宽。
     */
    fun updateDiskPreloadWindow(urls: List<String>) {
        val normalized = urls.map(String::trim).filter(String::isNotBlank).distinct().take(3)
        if (normalized == lastWindowUrls && preloadJob?.isActive == true) return
        lastWindowUrls = normalized
        preloadJob?.cancel()
        if (normalized.isEmpty()) return
        val simpleCache = getOrCreateCache(mApp) ?: return
        val cacheFactory = createDataSourceFactory(mApp) as? CacheDataSource.Factory ?: return

        preloadJob = preloadScope.launch {
            for (url in normalized) {
                currentCoroutineContext().ensureActive()
                if (completedUrls.contains(url)) continue
                runCatching {
                    val ds = cacheFactory.createDataSource()
                    if (isHlsUrl(url)) {
                        preloadHlsHead(simpleCache, ds, url)
                    } else {
                        preloadProgressiveHead(simpleCache, ds, url, MP4_PRELOAD_BYTES)
                    }
                    completedUrls.add(url)
                }.onFailure {
                    // 取消或单条预加载失败不影响后续条目
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    logError("OwnMediaCache disk preload skipped: ${it.javaClass.simpleName}")
                }
            }
        }
    }

    fun cancelDiskPreload() {
        lastWindowUrls = emptyList()
        preloadJob?.cancel()
        preloadJob = null
    }

    private suspend fun preloadProgressiveHead(
        simpleCache: SimpleCache,
        dataSource: CacheDataSource,
        url: String,
        maxBytes: Long,
    ) {
        currentCoroutineContext().ensureActive()
        val cachedBytes = simpleCache.getCachedBytes(url, 0L, maxBytes)
        if (cachedBytes >= maxBytes * 3 / 4) return
        val dataSpec = DataSpec.Builder()
            .setUri(Uri.parse(url))
            .setPosition(0L)
            .setLength(maxBytes)
            .build()
        val writer = CacheWriter(dataSource, dataSpec, ByteArray(32 * 1024), null)
        writer.cache()
    }

    /**
     * HLS 头部预加载：先通过 CacheDataSource 拉取 m3u8 列表（自动落盘），
     * 若为主播放列表则继续解析首个子播放列表，再缓存 init 分片 + 前 2 个媒体分片（总量上限 1MB）。
     */
    private suspend fun preloadHlsHead(
        simpleCache: SimpleCache,
        dataSource: CacheDataSource,
        playlistUrl: String,
    ) {
        val text = readAndCacheSmallText(dataSource, playlistUrl) ?: return
        var mediaPlaylistUrl = playlistUrl
        var mediaText = text

        if (text.contains("#EXT-X-STREAM-INF")) {
            val variantRel = pickFirstHlsVariant(text) ?: return
            mediaPlaylistUrl = resolveUrl(playlistUrl, variantRel) ?: return
            mediaText = readAndCacheSmallText(dataSource, mediaPlaylistUrl) ?: return
        }

        val segmentUrls = extractHlsHeadSegments(mediaPlaylistUrl, mediaText, HLS_MAX_SEGMENTS)
        var remaining = HLS_PRELOAD_BUDGET_BYTES
        for (segUrl in segmentUrls) {
            currentCoroutineContext().ensureActive()
            if (remaining <= 0L) break
            val before = simpleCache.getCachedBytes(segUrl, 0L, remaining)
            if (before > 0L) {
                remaining -= before
                continue
            }
            val spec = DataSpec.Builder()
                .setUri(Uri.parse(segUrl))
                .setPosition(0L)
                .setLength(remaining)
                .build()
            var written = 0L
            val writer = CacheWriter(dataSource, spec, ByteArray(32 * 1024)) { _, bytesCached, _ ->
                written = bytesCached
            }
            writer.cache()
            remaining -= written.coerceAtLeast(64 * 1024L)
        }
    }

    private suspend fun readAndCacheSmallText(dataSource: CacheDataSource, url: String): String? {
        currentCoroutineContext().ensureActive()
        val spec = DataSpec.Builder()
            .setUri(Uri.parse(url))
            .setLength(256L * 1024L)
            .build()
        return try {
            dataSource.open(spec)
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = dataSource.read(buf, 0, buf.size)
                if (n == -1) break
                out.write(buf, 0, n)
                if (out.size() >= 256 * 1024) break
            }
            out.toString(Charsets.UTF_8.name())
        } finally {
            runCatching { dataSource.close() }
        }
    }

    private fun pickFirstHlsVariant(masterText: String): String? {
        val lines = masterText.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        var bestUrl: String? = null
        var bestBandwidth = Int.MAX_VALUE
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val next = lines.getOrNull(i + 1)?.takeIf { !it.startsWith("#") }
                if (next != null) {
                    val bw = Regex("BANDWIDTH=(\\d+)").find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
                        ?: Int.MAX_VALUE
                    // 优先低/中码率档位以匹配 540P 首帧起播
                    if (bestUrl == null || bw < bestBandwidth) {
                        bestUrl = next
                        bestBandwidth = bw
                    }
                }
                i += 2
            } else {
                i++
            }
        }
        return bestUrl
    }

    private fun extractHlsHeadSegments(baseUrl: String, playlistText: String, maxSegments: Int): List<String> {
        val out = ArrayList<String>(maxSegments + 1)
        val lines = playlistText.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        for (line in lines) {
            if (line.startsWith("#EXT-X-MAP:")) {
                val uriAttr = Regex("URI=\"([^\"]+)\"").find(line)?.groupValues?.getOrNull(1)
                if (!uriAttr.isNullOrBlank()) {
                    resolveUrl(baseUrl, uriAttr)?.let { out.add(it) }
                }
                break
            }
        }
        var count = 0
        for (line in lines) {
            if (!line.startsWith("#")) {
                resolveUrl(baseUrl, line)?.let {
                    out.add(it)
                    count++
                }
                if (count >= maxSegments) break
            }
        }
        return out
    }

    private fun resolveUrl(baseUrl: String, relative: String): String? = runCatching {
        URI(baseUrl).resolve(relative).toString()
    }.getOrNull()

    private fun isHlsUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#')
        return path.endsWith(".m3u8", ignoreCase = true)
    }

    fun cacheSizeBytes(context: Context = mApp): Long = runCatching {
        val activeCache = cache
        if (activeCache != null) return@runCatching activeCache.cacheSpace
        val dir = cacheDir(context)
        if (!dir.exists()) return@runCatching 0L
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }.getOrDefault(0L)

    /**
     * 通过官方 API 移除缓存条目（不直接删目录，防止运行期 SimpleCache 句柄异常）。
     */
    fun clearCache() {
        cancelDiskPreload()
        completedUrls.clear()
        val activeCache = cache ?: return
        runCatching {
            val keys = activeCache.keys.toList()
            for (key in keys) {
                activeCache.removeResource(key)
            }
        }.onFailure {
            logError("OwnMediaCache clear failed: ${it.message}")
        }
    }
}
