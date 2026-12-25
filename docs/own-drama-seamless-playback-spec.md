---
title: Android Short-Drama Seamless Playback & Preload Technical Specification
id: android-short-drama-seamless-playback-spec
version: 2.0
status: production-verified
portability: project-agnostic (drop-in reference for any Android Media3 short-drama / vertical-video app)
platform: Android (Kotlin + Media3 ExoPlayer 1.5+ + ViewPager2)
scope:
  - Cross-Activity pause-free playback handoff (Vertical Feed <-> Play Detail)
  - Zero-delay vertical swipe switching (Dual ExoPlayer warm pool + windowed disk preload)
  - Anti-black-screen & anti-poster-flash surface transition (TextureView + snapshot + timestamp reveal)
  - Shared-player side-effect isolation (external observers, initial-landing callbacks, non-pausing bottom sheets)
  - Production bug postmortems & regression guardrails
---

# Android Short-Drama Seamless Playback & Preload Technical Specification

> **AI-Reading Guide**: This document is a **project-agnostic** technical blueprint and core implementation reference for building seamless short-drama / vertical-video playback on Android with **Media3 ExoPlayer + ViewPager2**. It contains no app-specific package or business coupling. When implementing or migrating this architecture into a new project:
> 1. Treat **Section 2 (Hard Invariants)** as non-negotiable constraints.
> 2. Adapt **Section 5 (Core Reference Implementations)** directly to your package and data models.
> 3. Cross-check **Section 7 (Pitfalls & Bug Postmortems)** before finalizing lifecycle, overlay, or callback hooks.

---

## 1. Problem Statement & Core Architectural Principles

1. **Multi-Activity is NOT the stutter bottleneck**: Seamless Feed ↔ Detail transitions do **not** require a single-Activity refactor. Two independent Activities can share the same live `ExoPlayer` stream with `0ms` audio/video interruption.
2. **Root causes of stutter in naive implementations**:
   - Calling `pause()` inside `onPause()` or before `startActivity()`/`finish()` breaks audio/video continuity.
   - Blocking player attachment on network API or DB IO creates a black-screen/spinner gap on Activity creation or return.
   - Using a single `ExoPlayer` forces `MediaCodec` teardown + re-initialization (`150–450ms`) on every vertical swipe.
   - Clearing preload queues during `ViewPager2.SCROLL_STATE_DRAGGING` drops preload hit rate to `~0%`.
   - Waiting for `SCROLL_STATE_IDLE` wastes the `200–350ms` fling/settling window.
   - Defaulting to `1080P` and ExoPlayer's default `DefaultLoadControl` (`2500ms` startup buffer) delays first frame.
   - `Activity.onResume()` executes `1–2` frames before `onWindowFocusChanged(true)`, causing focus-gated playback checks to pause an already-playing stream.

---

## 2. Hard Invariants (Normative Rules)

Every implementation or port **MUST** preserve these 13 invariants:

| ID | Invariant | Rationale |
| :--- | :--- | :--- |
| **INV-01** | **Process-scoped player lifecycle.** Keep `ExoPlayer` instances inside a singleton (`SharedPlayerPool`) built with `applicationContext`, completely decoupled from Activity/Fragment lifecycles. | Enables cross-Activity reuse without tearing down decoders or dropping buffers. |
| **INV-02** | **Dual-slot pool (`activeSlot` + `warmSlot`).** Only `activeSlot` holds `handleAudioFocus = true` and `volume = 1f`. `warmSlot` MUST use `playWhenReady = false`, `volume = 0f`, `handleAudioFocus = false`. | Eliminates `MediaCodec` cold-start on swipe while preventing audio focus conflicts and background sound leaks. |
| **INV-03** | **Preheat strictly after first frame.** Never prepare `warmSlot` or start disk preload before the active item renders its first frame. | Prevents decoder/bandwidth contention with the active video's first frame. |
| **INV-04** | **Never clear `warmSlot` on `ViewPager2` drag/scroll.** Only update `warmSlot` after the newly active page renders. | Clearing preload on `SCROLL_STATE_DRAGGING` destroys the pre-decoded next item right before promotion. |
| **INV-05** | **Monotonic ownership token guard.** Every mutating player call (`pause`, `detachView`, `releaseOwner`) MUST check `isOwner(owner)` and no-op if ownership moved. | On Back navigation, Android runs `B.onPause → A.onResume → B.onStop → B.onDestroy`. Late `B.onDestroy` must never affect `A`. |
| **INV-06** | **Bounded pause-free handoff window (`2000ms`).** `beginHandoff()` suppresses `pause()` during cross-Activity navigation and schedules a `2000ms` auto-pause safety timer. | Zero pause on real handoff; zero background audio leak if navigation is cancelled or user hits Home. |
| **INV-07** | **Hot-swap surfaces via `TextureView` + `PlayerView.switchTargetView`.** Avoid `SurfaceView` in vertical `ViewPager2`/cross-Activity handoff; never clear `oldView.player` before `switchTargetView`. | Eliminates `SurfaceView` z-order black holes and surface teardown flicker. |
| **INV-08** | **In-place list hydration (`hydrateAroundActive`).** When Detail opens with a 1-item adopted placeholder and full episodes arrive later, insert leading/trailing items via `notifyItemRangeInserted`, NEVER `notifyDataSetChanged()`. | Preserves the live `ViewHolder` and `TextureView` without detaching or re-preparing the player. |
| **INV-09** | **Window-focus grace flag on seamless entry/return.** Allow playback while `awaitingWindowFocus == true` until `onWindowFocusChanged(true)` arrives; clear unconditionally on `onPause()`. | Prevents the 1–2 frame pause caused by `onResume()` preceding `onWindowFocusChanged(true)`. |
| **INV-10** | **Verify new surface frame before hiding snapshot.** Keep the captured half-scale `TextureView` snapshot visible until `onRenderedFirstFrame()` OR `SurfaceTexture.timestamp` advances (with `120ms` max fallback). | Prevents both black flash and static-poster jump. |
| **INV-11** | **Reference-count global playback observers & level-sync on lifecycle edges.** Never let an outgoing page's `onPause()` pause a process-global playback listener/timer if an incoming page is active; never rely solely on `onIsPlayingChanged(false → true)` after adopting an already-playing stream. | A pause-free shared player does not re-emit `onIsPlayingChanged(true)`, and outgoing `onPause()` races with incoming `onResume()`. |
| **INV-12** | **Distinguish initial page-landing selection from user page/episode switches.** The first `onPageSelected` / `onItemSelected` fired when Detail loads or hydrates is initial entry, NOT a switch. | Prevents switch-triggered hooks (e.g., frequency caps, interstitial gates, analytics switch counters) from firing immediately upon entering Detail. |
| **INV-13** | **Coordinate non-pausing overlays with focus gating and outside-tap resume.** Allow playback while a non-pausing bottom sheet is open (still blocked by modal pause dialogs); when closed by tapping the visible video area (`touch_outside`), bridge focus return (`awaitingWindowFocus = true`) and resume if previously paused. | `BottomSheetDialog` takes window focus while open and takes ~16–50ms to return focus to the host Activity on dismiss. |

---

## 3. Architecture & Sequence Flows

### 3.1 Component Topology

```mermaid
flowchart LR
    Feed["FeedScreen (Activity/Fragment)"] -->|Owner A| PagerA["PlaybackPagerController (VP2 offscreen=1)"]
    Detail["DetailScreen (Activity)"] -->|Owner B| PagerB["PlaybackPagerController (VP2 offscreen=1)"]

    PagerA --> Pool["SharedPlayerPool (Process Singleton)"]
    PagerB --> Pool

    subgraph Dual["Dual ExoPlayer Pool"]
        Active["activeSlot (AudioFocus=true, vol=1)"]
        Warm["warmSlot (AudioFocus=false, vol=0, autoPlay=false)"]
        Active <-->|"Swap on swipe HIT"| Warm
    end

    Pool --> Dual
    Dual --> Cache["MediaDiskCache (150MB SimpleCache)"]
    PagerA -->|"Window: active+1..+3"| DiskPre["Single-Coroutine Disk Preloader (MP4 1MB / HLS 2 segs)"]
    PagerB -->|"Window: active+1..+3"| DiskPre
    DiskPre --> Cache
```

### 3.2 Flow A: Vertical Feed Swipe (Warm Promotion)

```mermaid
sequenceDiagram
    participant User
    participant VP2 as ViewPager2 (offscreen=1)
    participant Pager as PlaybackPagerController
    participant Pool as SharedPlayerPool
    participant Disk as MediaDiskCache

    Note over Pager,Pool: Item N renders first frame
    Pool-->>Pager: onRenderedFirstFrame()
    Pager->>Pager: Hide poster & schedulePreheatAfterFirstFrame()
    Pager->>Pool: preheatNext(Item N+1 -> warmSlot, playWhenReady=false)
    Pager->>Disk: updateDiskPreloadWindow([N+1, N+2, N+3])

    User->>VP2: Flick up (DRAGGING -> onPageSelected(N+1) -> SETTLING)
    Note over Pager: Keep warmSlot intact during DRAGGING
    VP2->>Pager: onPageSelected(N+1) during SETTLING
    Pager->>Pool: prepareOrPromoteStream(N+1)
    Pool->>Pool: Swap warmSlot <-> activeSlot (old N demoted to warmSlot)
    Pager->>Pool: attachView(offscreen TextureView N+1) & playWhenReady=true
    Note over User,VP2: Item N+1 plays live while settling into viewport
```

### 3.3 Flow B: Feed → Detail (0ms Pause-Free Handoff + In-Place Hydration)

```mermaid
sequenceDiagram
    participant Feed as FeedScreen
    participant Pool as SharedPlayerPool
    participant Detail as DetailScreen
    participant PagerD as Detail PlaybackPagerController

    Feed->>Pool: beginHandoff(key="item_ep", capture 1/2-scale TextureView Bitmap)
    Feed->>Detail: startActivity(id, episode, position, cover)
    Feed->>Feed: onPause() -> isHandoffActiveFor(Feed)==true -> SKIP pause()

    Detail->>Pool: canAdoptCurrentStream("item_ep") == true
    Detail->>Detail: Show handoffSnapshot on initialPoster (no spinner)
    Detail->>PagerD: setAllowed(true) + replace([placeholder("item_ep")], 0)
    PagerD->>Pool: acquire(PagerD) [token++, Feed.onOwnershipRevoked()]
    PagerD->>Pool: attachView() -> PlayerView.switchTargetView(feedView, detailView)
    Pool-->>PagerD: onRenderedFirstFrame / SurfaceTexture.timestamp changed
    PagerD->>Detail: onFirstFrame -> hide initialPoster

    Note over Detail: Async episode list API returns [Ep 1..N]
    Detail->>PagerD: hydrateAroundActive(allPages, startIndex)
    PagerD->>PagerD: notifyItemRangeInserted(leading & trailing) without detaching ViewHolder
    PagerD->>Pool: preheatNext(Ep start+1 -> warmSlot)
```

### 3.4 Flow C: Detail → Feed Return (0ms Pause-Free Return + Token Guard)

```mermaid
sequenceDiagram
    participant Detail as DetailScreen
    participant Store as In-Memory Progress Map
    participant Pool as SharedPlayerPool
    participant Feed as FeedScreen

    Detail->>Store: saveProgressSync(itemId, currentEp, pos, dur)
    Detail->>Pool: beginHandoff(key="item_currentEp", capture snapshot)
    Detail->>Detail: finish() -> onPause() skips pause() because handoff active

    Feed->>Feed: onResume() [before onWindowFocusChanged(true)]
    Feed->>Pool: Check activeMediaKey starts with "${itemId}_"
    Feed->>Store: latestProgress(itemId) [0ms sync read]
    Feed->>Feed: Update UI badge + set awaitingWindowFocus=true
    Feed->>Pool: adoptImmediately() -> acquire(Feed) [token++] + switchTargetView(detailView, feedView)

    Detail->>Detail: onDestroy() -> releaseOwner(PagerD)
    Pool->>Pool: isOwner(PagerD) == false -> NO-OP
```

---

## 4. Recommended Tuning Constants

| Parameter | Value | Rationale |
| :--- | :--- | :--- |
| `minBufferMs` | `12_000 ms` | Balances memory and rebuffer safety for 1–2 min episodes. |
| `maxBufferMs` | `30_000 ms` | Caps RAM across 2 concurrent `ExoPlayer` instances. |
| `bufferForPlaybackMs` | `500 ms` | Cuts startup gate from ExoPlayer default `2500ms` to `500ms`. |
| `bufferForPlaybackAfterRebufferMs` | `1_200 ms` | Cuts stall recovery from `5000ms` to `1200ms`. |
| `prioritizeTimeOverSizeThresholds` | `true` | Predictable time-based startup trigger across bitrates. |
| `HANDOFF_TIMEOUT_MS` | `2_000 ms` | Safety auto-pause if target Activity never acquires ownership. |
| `offscreenPageLimit` | `1` | Pre-inflates adjacent `ViewHolder` & `TextureView` for settling-phase attach. |
| `itemViewCacheSize` | `2` | Avoids ViewHolder re-bind on back-and-forth vertical swipes. |
| `MAX_CACHE_BYTES` | `150 MB` | LRU disk cache for multi-episode & multi-drama reuse. |
| `MP4_PRELOAD_BYTES` | `1 MB` | Pre-caches MP4 moov + opening ~3–5s into `SimpleCache`. |
| `HLS_PRELOAD_BUDGET_BYTES` | `1 MB` | Pre-caches master/media `.m3u8` + `EXT-X-MAP` + first `2` segments. |
| `Disk Preload Window` | `active + 1..3` | Sequential 3-item lookahead queue (single coroutine). |
| `Auto Startup Resolution` | `480–600p (540p) > 601–760p (720p) > 320–479p (360p) > 760p+` | Fast first frame; within same tier prefers lower bitrate. |
| `Snapshot Downscale` | `width / 2 × height / 2` | `< 3ms` main-thread capture, 75% less bitmap memory. |
| `Surface Reveal Timeout` | `120 ms` | Fallback reveal so snapshot never freezes when paused on adopt. |

---

## 5. Core Reference Implementations (Portable Kotlin)

### 5.1 XML Surface Layout (`item_playback_surface.xml`)

`PlayerView` **MUST** use `texture_view` (required for `ViewPager2` clipping, frame snapshots, and flicker-free `switchTargetView`):

```xml
<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:background="@android:color/black">

    <androidx.media3.ui.PlayerView
        android:id="@+id/player_view"
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        app:resize_mode="zoom"
        app:shutter_background_color="@android:color/transparent"
        app:surface_type="texture_view"
        app:use_controller="false" />

    <ImageView
        android:id="@+id/poster"
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:scaleType="centerCrop" />

    <ImageView
        android:id="@+id/play_icon"
        android:layout_width="56dp"
        android:layout_height="56dp"
        android:layout_gravity="center"
        android:visibility="gone" />
</FrameLayout>
```

---

### 5.2 Dual-Slot Global Player Pool (`SharedPlayerPool.kt`)

Core responsibilities: dual `ExoPlayer` slots, tuned `DefaultLoadControl`, monotonic ownership token, 2s handoff window + half-scale snapshot, `PlayerView.switchTargetView`, and zero-interruption warm promotion.

```kotlin
@OptIn(UnstableApi::class)
object SharedPlayerPool {

    interface Owner {
        val ownerTag: String
        fun onOwnershipRevoked()
    }

    private class PlayerSlot(val name: String, val player: ExoPlayer) {
        var mediaKey: String? = null
        var streamUrl: String? = null
        var isFirstFrameRendered: Boolean = false
        var hasError: Boolean = false

        fun isHealthy(): Boolean =
            !hasError && player.playerError == null &&
                player.playbackState != Player.STATE_IDLE &&
                player.playbackState != Player.STATE_ENDED &&
                player.currentMediaItem != null

        fun matches(key: String?, urls: List<String>): Boolean =
            isHealthy() && (
                (!key.isNullOrBlank() && key == mediaKey) ||
                    (!streamUrl.isNullOrBlank() && streamUrl in urls)
            )
    }

    private const val HANDOFF_TIMEOUT_MS = 2_000L
    private lateinit var appContext: Context
    private val mainHandler = Handler(Looper.getMainLooper())

    private var activeSlot: PlayerSlot? = null
    private var warmSlot: PlayerSlot? = null
    private var currentOwner: Owner? = null
    private var currentToken: Long = 0L
    private var currentListener: Player.Listener? = null
    private var attachedView: PlayerView? = null

    private var handoffOwner: Owner? = null
    private var handoffDeadlineMs: Long = 0L
    private var handoffSnapshot: Bitmap? = null
    private var handoffSnapshotKey: String? = null

    private val handoffTimeoutTask = Runnable {
        val pending = handoffOwner ?: return@Runnable
        clearHandoffInternal(keepSnapshot = false)
        if (currentOwner === pending) {
            activeSlot?.player?.let { it.playWhenReady = false; it.pause() }
        }
    }

    fun init(application: Application) {
        appContext = application.applicationContext
    }

    val activeMediaKey: String? get() = activeSlot?.mediaKey
    val isFirstFrameRendered: Boolean get() = activeSlot?.isFirstFrameRendered == true
    fun isOwner(owner: Owner): Boolean = currentOwner === owner

    private fun createLoadControl(): DefaultLoadControl =
        DefaultLoadControl.Builder()
            .setBufferDurationsMs(12_000, 30_000, 500, 1_200)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

    private fun createSlot(name: String, handleAudioFocus: Boolean): PlayerSlot {
        val player = ExoPlayer.Builder(appContext)
            .setMediaSourceFactory(MediaDiskCache.createMediaSourceFactory(appContext))
            .setLoadControl(createLoadControl())
            .build()
            .apply {
                setAudioAttributes(AudioAttributes.DEFAULT, handleAudioFocus)
                setHandleAudioBecomingNoisy(true)
                if (!handleAudioFocus) volume = 0f
            }
        val slot = PlayerSlot(name, player)
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() { slot.isFirstFrameRendered = true }
            override fun onPlayerError(error: PlaybackException) {
                slot.hasError = true
                slot.isFirstFrameRendered = false
            }
        })
        return slot
    }

    private fun ensureActiveSlot(): PlayerSlot =
        activeSlot ?: createSlot("slotA", handleAudioFocus = true).also { activeSlot = it }

    private fun ensureWarmSlot(): PlayerSlot =
        warmSlot ?: createSlot("slotB", handleAudioFocus = false).also { warmSlot = it }

    fun acquire(owner: Owner, listener: Player.Listener): Long {
        val player = ensureActiveSlot().player
        clearHandoffInternal(keepSnapshot = true)

        if (currentOwner === owner) {
            if (currentListener !== listener) {
                currentListener?.let { player.removeListener(it) }
                currentListener = listener
                player.addListener(listener)
            }
            return currentToken
        }

        val prevOwner = currentOwner
        val prevListener = currentListener
        currentOwner = owner
        currentToken += 1L
        prevListener?.let { player.removeListener(it) }
        currentListener = listener
        player.addListener(listener)
        prevOwner?.onOwnershipRevoked()
        return currentToken
    }

    fun beginHandoff(owner: Owner, targetMediaKey: String? = null) {
        if (!isOwner(owner)) return
        val slot = activeSlot ?: return
        if (!slot.isHealthy()) return
        val key = targetMediaKey?.takeIf(String::isNotBlank) ?: slot.mediaKey
        handoffOwner = owner
        handoffDeadlineMs = SystemClock.elapsedRealtime() + HANDOFF_TIMEOUT_MS
        val snap = captureAttachedFrame()
        if (snap != null && !key.isNullOrBlank()) {
            handoffSnapshot = snap
            handoffSnapshotKey = key
        }
        mainHandler.removeCallbacks(handoffTimeoutTask)
        mainHandler.postDelayed(handoffTimeoutTask, HANDOFF_TIMEOUT_MS)
    }

    fun isHandoffActiveFor(owner: Owner): Boolean =
        isOwner(owner) && handoffOwner === owner && SystemClock.elapsedRealtime() <= handoffDeadlineMs

    fun peekHandoffSnapshot(mediaKey: String?): Bitmap? {
        if (mediaKey.isNullOrBlank()) return null
        val snap = handoffSnapshot ?: return null
        return if (!snap.isRecycled && handoffSnapshotKey == mediaKey) snap else null
    }

    fun consumeHandoffSnapshot(mediaKey: String?): Bitmap? {
        val snap = peekHandoffSnapshot(mediaKey) ?: return null
        handoffSnapshot = null
        handoffSnapshotKey = null
        return snap
    }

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

    fun canAdoptCurrentStream(mediaKey: String?, candidateUrls: List<String> = emptyList()): Boolean =
        activeSlot?.matches(mediaKey, candidateUrls) == true ||
            warmSlot?.matches(mediaKey, candidateUrls) == true

    fun adoptCurrentStream(
        owner: Owner,
        mediaKey: String?,
        candidateUrls: List<String> = emptyList(),
        resumeAt: Long = 0L,
        seekIfDiffMs: Long = 2_500L,
    ): Boolean {
        if (!isOwner(owner)) return false
        if (activeSlot?.matches(mediaKey, candidateUrls) == true) {
            if (!mediaKey.isNullOrBlank()) activeSlot?.mediaKey = mediaKey
            seekIfNeeded(activeSlot!!.player, resumeAt, seekIfDiffMs)
            return true
        }
        if (warmSlot?.matches(mediaKey, candidateUrls) == true) {
            promoteWarmSlot(mediaKey, resumeAt, seekIfDiffMs)
            return true
        }
        return false
    }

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
        if (warmSlot?.matches(mediaKey, listOf(url)) == true) {
            promoteWarmSlot(mediaKey, resumeAt, seekIfDiffMs = 1_500L)
            activeSlot?.player?.setPlaybackSpeed(playbackSpeed)
            return true // Warm HIT
        }
        val slot = ensureActiveSlot()
        slot.isFirstFrameRendered = false
        slot.hasError = false
        slot.mediaKey = mediaKey
        slot.streamUrl = url
        slot.player.apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            volume = 1f
            setPlaybackSpeed(playbackSpeed)
            setMediaItem(mediaItem, resumeAt.coerceAtLeast(0L))
            prepare()
        }
        return false
    }

    fun preheatNext(owner: Owner, mediaItem: MediaItem?, url: String?, mediaKey: String?, resumeAt: Long = 0L) {
        if (!isOwner(owner) || mediaItem == null || url.isNullOrBlank()) return
        if (activeSlot?.matches(mediaKey, listOf(url)) == true) return
        val warm = ensureWarmSlot()
        if (warm.matches(mediaKey, listOf(url))) return
        warm.isFirstFrameRendered = false
        warm.hasError = false
        warm.mediaKey = mediaKey
        warm.streamUrl = url
        warm.player.apply {
            playWhenReady = false
            volume = 0f
            setAudioAttributes(AudioAttributes.DEFAULT, false)
            setMediaItem(mediaItem, resumeAt.coerceAtLeast(0L))
            prepare()
        }
    }

    private fun promoteWarmSlot(mediaKey: String?, resumeAt: Long, seekIfDiffMs: Long) {
        val oldActive = activeSlot ?: return
        val nextActive = warmSlot ?: return
        val listener = currentListener
        val view = attachedView

        listener?.let { oldActive.player.removeListener(it) }
        if (view != null && view.player === oldActive.player) view.player = null
        oldActive.player.apply {
            playWhenReady = false
            pause()
            volume = 0f
            setAudioAttributes(AudioAttributes.DEFAULT, false)
        }

        activeSlot = nextActive
        warmSlot = oldActive

        if (!mediaKey.isNullOrBlank()) nextActive.mediaKey = mediaKey
        nextActive.player.setAudioAttributes(AudioAttributes.DEFAULT, true)
        nextActive.player.volume = 1f
        listener?.let { nextActive.player.addListener(it) }
        if (view != null) view.player = nextActive.player
        seekIfNeeded(nextActive.player, resumeAt, seekIfDiffMs)
    }

    fun pause(owner: Owner) {
        if (!isOwner(owner) || isHandoffActiveFor(owner)) return
        activeSlot?.player?.let { it.playWhenReady = false; it.pause() }
    }

    fun releaseOwner(owner: Owner, clearMedia: Boolean = false) {
        if (!isOwner(owner)) return // Late onDestroy of old Activity -> NO-OP
        val inHandoff = isHandoffActiveFor(owner)
        val slot = activeSlot ?: return
        val player = slot.player
        attachedView?.let { if (it.player === player) it.player = null }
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
            slot.mediaKey = null; slot.streamUrl = null
            slot.isFirstFrameRendered = false; slot.hasError = false
        }
        currentOwner = null
    }

    private fun seekIfNeeded(player: ExoPlayer, resumeAt: Long, thresholdMs: Long) {
        if (resumeAt <= 0L) return
        if (abs(player.currentPosition.coerceAtLeast(0L) - resumeAt) >= thresholdMs) {
            val dur = player.duration.coerceAtLeast(0L)
            player.seekTo(if (dur > 0L) resumeAt.coerceIn(0L, dur) else resumeAt)
        }
    }

    private fun captureAttachedFrame(): Bitmap? = runCatching {
        val tv = attachedView?.videoSurfaceView as? TextureView ?: return null
        if (!tv.isAvailable || tv.width <= 0 || tv.height <= 0) return null
        tv.getBitmap((tv.width / 2).coerceAtLeast(1), (tv.height / 2).coerceAtLeast(1))
    }.getOrNull()

    private fun clearHandoffInternal(keepSnapshot: Boolean) {
        mainHandler.removeCallbacks(handoffTimeoutTask)
        handoffOwner = null
        handoffDeadlineMs = 0L
        if (!keepSnapshot) {
            handoffSnapshot = null
            handoffSnapshotKey = null
        }
    }
}
```

---

### 5.3 Vertical Pager Controller (`PlaybackPagerController` Core Methods)

Key patterns to implement inside the `ViewPager2` host:

```kotlin
// 1. ViewPager2 setup (pre-inflate adjacent TextureView & keep ViewHolder cache)
viewPager.offscreenPageLimit = 1
(viewPager.getChildAt(0) as? RecyclerView)?.apply {
    overScrollMode = RecyclerView.OVER_SCROLL_NEVER
    setItemViewCacheSize(2)
}

// 2. Scroll callback: NEVER clear warmSlot on DRAGGING; switch early on SETTLING
override fun onPageScrollStateChanged(state: Int) {
    scrollState = state
    if (state != ViewPager2.SCROLL_STATE_DRAGGING) {
        scheduleSelection() // promotes warmSlot while page settles into viewport
    }
    syncPlay()
}

// 3. In-place episode hydration (NO notifyDataSetChanged -> zero surface detach!)
fun hydrateAroundActive(allPages: List<Page>, newActiveIndex: Int) {
    if (allPages.isEmpty() || newActiveIndex !in allPages.indices) return
    val currentKey = items.getOrNull(active)?.mediaKey
    val targetKey = allPages[newActiveIndex].mediaKey
    if (active < 0 || currentKey == null || currentKey != targetKey) {
        replace(allPages, newActiveIndex)
        return
    }
    val oldActive = active
    val leading = allPages.subList(0, newActiveIndex)
    val trailing = allPages.subList(newActiveIndex + 1, allPages.size)
    // Remove stale trailing/leading items if any, then insert around the live ViewHolder
    items = allPages
    active = newActiveIndex
    if (leading.isNotEmpty()) adapter.notifyItemRangeInserted(0, leading.size)
    if (trailing.isNotEmpty()) adapter.notifyItemRangeInserted(newActiveIndex + 1, trailing.size)
    viewPager.setCurrentItem(newActiveIndex, false)
    // Now that neighbors exist, preheat Ep(newActiveIndex + 1)
    if (rendered) schedulePreheatAfterFirstFrame()
}

// 4. Safe surface reveal after adopting a live stream (no black flash & no stuck snapshot)
fun revealLiveSurfaceSafely(holder: SurfaceHolder, fallbackDelayMs: Long = 120L) {
    val tv = holder.playerView.videoSurfaceView as? TextureView
    val baselineTs = tv?.surfaceTexture?.timestamp ?: 0L
    val deadline = SystemClock.uptimeMillis() + fallbackDelayMs
    val checker = object : Runnable {
        override fun run() {
            val nowTs = tv?.surfaceTexture?.timestamp ?: 0L
            if ((nowTs != 0L && nowTs != baselineTs) || SystemClock.uptimeMillis() >= deadline) {
                holder.poster.isVisible = false
                onFirstFrame()
            } else {
                holder.poster.postOnAnimation(this)
            }
        }
    }
    holder.poster.postOnAnimation(checker)
}

// 5. Frozen last-frame handoff on ownership revocation (prevents outgoing page flashing static cover)
override fun onOwnershipRevoked() {
    target?.let { holder ->
        val tv = holder.playerView.videoSurfaceView as? TextureView
        if (tv != null && tv.isAvailable && tv.width > 0 && tv.height > 0) {
            holder.poster.setImageBitmap(tv.getBitmap(tv.width / 2, tv.height / 2))
        }
        holder.poster.isVisible = true
        holder.playIcon.isVisible = false
    }
    target = null
    rendered = false
    onPlaying(false)
}

// 6. Explicit resume helper (for outside-tap dismissal of non-pausing bottom sheets)
fun resumeIfPaused() {
    if (failed || active == -1 || released) return
    val ended = SharedPlayerPool.playbackState(this) == Player.STATE_ENDED
    if (!userPaused && !ended) return
    if (ended) SharedPlayerPool.seekTo(this, 0L)
    userPaused = false
    target?.playIcon?.isVisible = false
    syncPlay()
}
```

---

### 5.4 Disk Cache & Sequential Window Preloader (`MediaDiskCache.kt`)

```kotlin
@OptIn(UnstableApi::class)
object MediaDiskCache {
    private const val MAX_CACHE_BYTES = 150L * 1024L * 1024L
    private const val MP4_PRELOAD_BYTES = 1024L * 1024L
    private const val HLS_PRELOAD_BUDGET_BYTES = 1024L * 1024L
    private const val HLS_MAX_SEGMENTS = 2

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var cache: SimpleCache? = null
    @Volatile private var preloadJob: Job? = null
    private val completedUrls = ConcurrentHashMap.newKeySet<String>()

    fun getOrCreateCache(context: Context): SimpleCache? = cache ?: synchronized(lock) {
        cache ?: runCatching {
            val app = context.applicationContext
            SimpleCache(
                File(app.cacheDir, "video_cache").apply { mkdirs() },
                LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES),
                StandaloneDatabaseProvider(app),
            ).also { cache = it }
        }.getOrNull()
    }

    fun createDataSourceFactory(context: Context): DataSource.Factory {
        val app = context.applicationContext
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(12_000)
        val upstream = DefaultDataSource.Factory(app, http)
        val simpleCache = getOrCreateCache(app) ?: return upstream
        return CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun createMediaSourceFactory(context: Context): MediaSource.Factory =
        DefaultMediaSourceFactory(createDataSourceFactory(context))

    fun updateDiskPreloadWindow(context: Context, urls: List<String>) {
        val window = urls.map(String::trim).filter(String::isNotBlank).distinct().take(3)
        preloadJob?.cancel()
        if (window.isEmpty()) return
        val simpleCache = getOrCreateCache(context) ?: return
        val factory = createDataSourceFactory(context) as? CacheDataSource.Factory ?: return

        preloadJob = scope.launch {
            for (url in window) {
                currentCoroutineContext().ensureActive()
                if (url in completedUrls) continue
                runCatching {
                    val ds = factory.createDataSource()
                    if (url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)) {
                        // Fetch master/media playlist via CacheDataSource, then CacheWriter
                        // EXT-X-MAP init segment + first 2 media segments up to HLS_PRELOAD_BUDGET_BYTES
                        preloadHlsHead(simpleCache, ds, url, HLS_MAX_SEGMENTS, HLS_PRELOAD_BUDGET_BYTES)
                    } else {
                        if (simpleCache.getCachedBytes(url, 0L, MP4_PRELOAD_BYTES) < MP4_PRELOAD_BYTES * 3 / 4) {
                            val spec = DataSpec.Builder().setUri(Uri.parse(url)).setPosition(0L).setLength(MP4_PRELOAD_BYTES).build()
                            CacheWriter(ds, spec, ByteArray(32 * 1024), null).cache()
                        }
                    }
                    completedUrls.add(url)
                }.onFailure { if (it is CancellationException) throw it }
            }
        }
    }
}
```

---

### 5.5 Fast-Startup Stream Ranking (`StreamSelector.kt`)

```kotlin
data class VideoStream(
    val primaryUrl: String?,
    val backupUrl: String?,
    val resolution: String?, // e.g. "540p", "720p", "1080p"
    val width: Int?,
    val height: Int?,
    val bitrate: Int?,
)

fun List<VideoStream>.rankForPlayback(manualQuality: String?): List<String> {
    fun VideoStream.shortSide(): Int? =
        resolution?.lowercase()?.removeSuffix("p")?.toIntOrNull()
            ?: listOfNotNull(width, height).filter { it > 0 }.minOrNull()

    fun VideoStream.autoTier(): Int = when (shortSide() ?: -1) {
        in 480..600 -> 0 // 540P / 480P fast-startup sweet spot
        in 601..760 -> 1 // 720P
        in 320..479 -> 2 // 360P
        in 761..Int.MAX_VALUE -> 3 // 1080P+ fallback
        else -> 4
    }

    val comparator = if (manualQuality != null) {
        compareByDescending<VideoStream> { it.shortSide()?.toString() == manualQuality }
            .thenByDescending { it.height ?: 0 }
            .thenByDescending { it.bitrate ?: 0 }
    } else {
        compareBy<VideoStream> { it.autoTier() }
            .thenBy { abs((it.shortSide() ?: 540) - 540) }
            .thenBy { it.bitrate?.takeIf { b -> b > 0 } ?: Int.MAX_VALUE }
    }

    return sortedWith(comparator)
        .flatMap { listOfNotNull(it.primaryUrl, it.backupUrl) }
        .map(String::trim)
        .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
        .distinct()
}
```

---

### 5.6 Process-Global Playback Observer Gate (`PlaybackObserverGate.kt`)

Required whenever multiple Activities/Fragments drive a **single process-global side effect** (watch-time timer, analytics heartbeat, progress ring, etc.):

```kotlin
class PlaybackObserverGate(
    private val onStartGlobal: () -> Unit,
    private val onPauseGlobal: () -> Unit,
) {
    fun update(active: Boolean) {
        if (active) {
            activeOwners.add(this)
            onStartGlobal() // idempotent start/resume
        } else {
            val removed = activeOwners.remove(this)
            if (removed && activeOwners.isEmpty()) {
                onPauseGlobal() // ONLY pause when NO screen owns active playback
            }
        }
    }

    companion object {
        private val activeOwners: MutableSet<PlaybackObserverGate> =
            Collections.newSetFromMap(IdentityHashMap())
    }
}
```

---

### 5.7 Activity Focus Grace & Non-Pausing BottomSheet Pattern

```kotlin
// Inside DetailScreen / FeedScreen:
private fun isPlaybackAllowedNow(): Boolean {
    if (!isActivityResumed) return false
    if (blockingModalDialogCount > 0) return false
    return hasWindowFocus() || awaitingWindowFocus || nonPausingSheetOpen
}

override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) awaitingWindowFocus = false
    syncPlaybackAllowance()
    syncExternalObservers() // level-sync! Do not rely on ExoPlayer onIsPlayingChanged edge
}

// Non-pausing BottomSheetDialog (episodes / speed / quality):
// Distinguish tapping the exposed video area (touch_outside) vs close button / Back
var dismissedByTouchOutside = false
dialog.create()
dialog.findViewById<View>(com.google.android.material.R.id.touch_outside)?.setOnClickListener {
    dismissedByTouchOutside = true
    dialog.cancel()
}
dialog.setOnDismissListener {
    nonPausingSheetOpen = false
    if (dismissedByTouchOutside) {
        awaitingWindowFocus = true // bridge ~16-50ms focus return after sheet closes
    }
    syncPlaybackAllowance()
    if (dismissedByTouchOutside) {
        pager.resumeIfPaused() // if user had paused video before opening sheet, resume now
    }
}
```

---

## 6. Verification & Edge-Case Matrix

| Scenario | Expected Behavior |
| :--- | :--- |
| Tap Detail within `500ms` of entering Feed | Video continues on 1-item placeholder while episode list loads; `hydrateAroundActive` inserts neighbors with zero interruption. |
| Watch Ep 1 → Ep 4 in Detail, then press Back | Feed updates badge to `Ep.4` synchronously from memory progress map and adopts live Ep 4 stream with `0ms` pause. |
| Fast fling 3+ items in Feed | `N+1` promotes from `warmSlot`; `N+2`/`N+3` hit `SimpleCache` disk preload (`1MB` MP4 or first 2 HLS segments). |
| Swipe down to `N+1`, then immediately swipe back up to `N` | Old `activeSlot` (page `N`) was demoted to `warmSlot`, so swiping back up also promotes instantaneously. |
| Press Home / switch bottom tab / lock screen | `beginHandoff` was not called → `onPause` immediately pauses playback; zero background audio leak. |
| Low-end SoC restricting hardware decoders to 1 instance | `warmSlot` error sets `slot.hasError = true`; playback cleanly degrades to single-slot `activeSlot` + `SimpleCache` without crashing. |

---

## 7. Pitfalls & Bug Postmortems (Production Lessons — Do Not Repeat)

> **For AI Agents**: Every bug below occurred during real device testing of this global shared-player architecture. Review this checklist before editing playback, Activity lifecycle, external observers, page-switch callbacks, or overlays.

### Quick Regression Table

| Bug ID | Symptom | Root Cause | Prevention Rule |
| :--- | :--- | :--- | :--- |
| **BUG-01** | Seamless Feed → Detail handoff plays video smoothly, yet external playback timers freeze for seconds & seekbar resets to `0`. | Shared player stays `isPlaying=true` (no fresh `onIsPlayingChanged(true)`), outgoing `onPause()` kills global timer, and episode bind resets seekbar to `(0, 0)`. | Use `PlaybackObserverGate` owner set (`INV-11`), explicitly level-sync in `onResume`/`onWindowFocusChanged`, and bind live `position/duration` on adopt & episode render. |
| **BUG-02** | Entering Detail from Feed triggers switch-only side effects (e.g., switch gate / frequency cap / switch analytics) immediately on landing. | Initial `hydrateAroundActive` / `replace` fires `onPageSelected(start)` on the landing episode, which ran the same handler as real episode switches. | Guard `!hasSelectedFirstEpisode` as initial landing (not a switch), and apply a monotonic entry grace window (`SystemClock.elapsedRealtime()`) for switch-gated actions (`INV-12`). |
| **BUG-03** | Swiping to next item still cold-starts despite `warmSlot` preheat running. | `onPageScrollStateChanged(SCROLL_STATE_DRAGGING)` cleared pending preload right before promotion. | Never clear `warmSlot` or disk preload on `DRAGGING`; promote on `SETTLING` (`INV-04`). |
| **BUG-04** | Returning from Detail to Feed pauses video ~300–500ms after returning. | Android runs `Detail.onPause → Feed.onResume → Detail.onStop → Detail.onDestroy`; late `Detail.onDestroy` released the shared player. | Guard every `pause`/`detachView`/`releaseOwner` with `isOwner(owner)` (`INV-05`). |
| **BUG-05** | Brief 1–2 frame audio/video hiccup immediately on seamless entry or return. | `onResume()` runs before `onWindowFocusChanged(true)`, so focus-gated `syncPlay()` paused the adopted stream. | Set `awaitingWindowFocus = true` during seamless adopt; clear in `onWindowFocusChanged(true)` and `onPause()` (`INV-09`). |
| **BUG-06** | Opening half-screen bottom sheets paused video, OR tapping the exposed video area to dismiss didn't resume a paused video. | `BottomSheetDialog` steals window focus while open and delays focus return (~16–50ms) on dismiss; `touch_outside` was not separated from close button. | Track `nonPausingSheetOpen` below modal dialog checks; intercept `touch_outside` → set `awaitingWindowFocus = true` + call `resumeIfPaused()` (`INV-13`). |
| **BUG-07** | Showing a lightweight floating prompt/bar paused background feed video. | Implementing lightweight prompts as a `DialogFragment` triggered modal-pause lifecycle hooks and/or stole window focus. | Embed non-intrusive bars directly in Activity root layout (no separate Window), or explicitly whitelist them from pause-dialog hooks and set `FLAG_NOT_FOCUSABLE \| FLAG_NOT_TOUCH_MODAL`. |

---

### Detailed Postmortems

#### BUG-01: External Playback Timers Freeze & Seekbar Flashes Zero on Seamless Handoff
- **Cause**:
  1. Single-Activity players always transition `isPlaying: false → true`, firing `onIsPlayingChanged(true)`. A pause-free shared player is **already `isPlaying = true`** during the new Activity's `onCreate`/`initUI()`, when `isResumed` and `hasWindowFocus()` are still `false`. Later in `onResume()` / `onWindowFocusChanged(true)`, `ExoPlayer` emits no new edge callback.
  2. Outgoing Activity/Fragment's `onPause()` directly paused a process-global playback timer after the incoming Activity had already started playing.
  3. Initial UI hid HUD/progress elements until async metadata loaded, and episode binding hardcoded `seekbar(0, 0)`.
- **Fix**: Wrap global playback side effects in `PlaybackObserverGate` (`IdentityHashMap` active-owner set), level-sync observers on `onResume` / `onWindowFocusChanged` / `adoptImmediately`, and immediately render live `player.position` & `player.duration` whenever `canAdoptCurrentStream()` is true.

#### BUG-02: Initial Landing Callback Misclassified as a User Episode Switch
- **Cause**: When Detail opens on a resumed episode (e.g., Ep 3 or Ep 5), hydrating the full episode list triggers `onPageSelected(start)` / `onItemSelected(start)`. Passing that first callback through the episode-switch handler fires switch-gated logic on page entry before the user has ever swiped.
- **Fix**: Explicitly separate `!hasSelectedFirstEpisode` (initial landing: sync UI & state only) from subsequent real switches, and optionally guard rapid post-entry switches with a monotonic `SystemClock.elapsedRealtime()` grace window (e.g., `15_000 ms`).

#### BUG-03: Clearing Preload on `ViewPager2.SCROLL_STATE_DRAGGING`
- **Cause**: Clearing `warmSlot` or cancelling disk preload on `DRAGGING` tears down the pre-decoded next item the exact moment the user begins swiping to it.
- **Fix**: Never touch `warmSlot` during `DRAGGING`; promote on `SETTLING` and schedule the next preheat only after `onRenderedFirstFrame()` (`INV-03`, `INV-04`).

#### BUG-04: Outgoing `onDestroy()` Stopping the Incoming Activity's Player
- **Cause**: Activity destruction of `Detail` completes *after* `Feed.onResume()`. Without ownership validation, `Detail.onDestroy()` pauses or detaches `Feed`'s live player.
- **Fix**: Enforce strict `isOwner(owner)` checks in `SharedPlayerPool` (`INV-05`) and trigger `beginHandoff()` inside `onPause()` when `isFinishing` is true (including system Back / gesture back).

#### BUG-05: `onResume()` Preceding `onWindowFocusChanged(true)`
- **Cause**: Focus-gated playback (`hasWindowFocus()`) evaluates `false` during `onResume()`, pausing an adopted stream for 1–2 frames until focus arrives.
- **Fix**: Use a transient `awaitingWindowFocus` grace flag enabled only on seamless adopt and cleared on `onWindowFocusChanged(true)` and `onPause()` (`INV-09`).

#### BUG-06: Non-Pausing BottomSheet Focus Steal & Tap-Video-to-Resume
- **Cause**: `BottomSheetDialog` owns a separate Window, causing `Activity.onWindowFocusChanged(false)` while visible and a 16–50ms focus-return delay on dismissal. Without intercepting `touch_outside`, tapping the exposed video area only closes the sheet and leaves a previously paused video paused.
- **Fix**: Include `nonPausingSheetOpen` in `isPlaybackAllowedNow()` (still overridden by real modal pause dialogs), wire `com.google.android.material.R.id.touch_outside` to flag `dismissedByTouchOutside = true`, bridge focus return with `awaitingWindowFocus = true`, and invoke `resumeIfPaused()`.

#### BUG-07: Lightweight Prompts Implemented as `DialogFragment`
- **Cause**: Any `DialogFragment` can trigger global pause-dialog `FragmentLifecycleCallbacks` and steal window focus, unexpectedly pausing background video.
- **Fix**: Render lightweight prompts (e.g., bottom resume bars, inline banners) as ordinary Views inside the Activity's root layout; if a `DialogFragment` is unavoidable, whitelist it from pause-dialog hooks and configure `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL` with no dim behind.
