---
title: Android Short-Drama Seamless Playback & Preload Technical Specification
id: own-drama-seamless-playback-spec
version: 1.1
status: implemented
platform: Android (Kotlin + Media3 ExoPlayer 1.5.1 + ViewPager2)
benchmark_reference: FreeReels / DramaWave (TXVodPlayer dual-slot cache + RenderBindingOwnership)
scope:
  - Cross-Activity pause-free playback handoff (ForYou <-> PlayDetail)
  - Vertical feed instant switching (Dual ExoPlayer warm pool + windowed disk preload)
  - Anti-black-screen & anti-poster-flash surface transition
  - Shared-player side-effect isolation (reward progress, switch ads, non-pausing sheets)
  - Real bug postmortems & regression guardrails
---

# Android Short-Drama Seamless Playback & Preload Spec

> **AI-Reading Guide**: This document defines the architecture, state invariants, exact tuning constants, lifecycle sequences, porting contracts, and **real bug postmortems (Section 8)** for seamless short-drama video playback on Android Media3 (`ExoPlayer 1.5.1`). Sections **2 (Invariants)**, **4 (Sequences)**, **6 (Porting Blueprint)**, and **8 (Pitfalls & Bug Postmortems)** are normative contracts for implementation or migration into other projects.

---

## 1. Problem Statement & Core Conclusion

1. **Multi-Activity is NOT the bottleneck**: Smooth handoff between ForYou (`MainActivity` + `OwnForYouFragment`) and PlayDetail (`OwnDramaPlayActivity`) does **not** require a single-Activity architecture.
2. **Root causes of stutter in naive implementations**:
   - Calling `pause()` in `onPause()` or before `startActivity()`/`finish()` breaks audio/video continuity.
   - Waiting for `detail` API / Room DB IO before attaching a `PlayerView` blocks playback during Activity creation/return.
   - Using a single `ExoPlayer` instance forces `MediaCodec` teardown + re-initialization (`150–450ms`) on every vertical swipe.
   - Clearing preload queues during `ViewPager2.SCROLL_STATE_DRAGGING` reduces preload hit rate to `~0%`.
   - Waiting for `SCROLL_STATE_IDLE` wastes the `200–350ms` fling/settling window.
   - Defaulting to highest resolution (`1080P`) and default `DefaultLoadControl` (`2500ms` startup buffer) delays first frame.
   - Activity `onResume()` fires `1–2` frames before `onWindowFocusChanged(true)`, causing focus-gated `syncPlay()` to briefly pause adopted streams.

---

## 2. Hard Invariants (DO / DO NOT Rules)

Any refactor, bugfix, or migration to another project **MUST** preserve these invariants:

| ID | Invariant | Why |
| :--- | :--- | :--- |
| **INV-01** | **Decouple player lifecycle from UI lifecycle.** Keep `ExoPlayer` instances inside a process-scoped singleton (`SharedOwnPlayer`) using `applicationContext`. | Allows cross-Activity reuse without recreating decoders or dropping buffers. |
| **INV-02** | **Dual-slot player pool (`activeSlot` + `warmSlot`).** Only `activeSlot` holds `handleAudioFocus = true` and `volume = 1f`. `warmSlot` MUST use `playWhenReady = false`, `volume = 0f`, `handleAudioFocus = false`. | Eliminates `MediaCodec` cold-start on swipe while preventing audio focus conflicts or background sound leaks. |
| **INV-03** | **Preheat strictly AFTER first frame (`preheat_after_first_frame`).** Never initialize `warmSlot` or start disk preload before the active video renders its first frame. | Prevents decoder/bandwidth contention with the active video's first frame. |
| **INV-04** | **NEVER clear `warmSlot` on `ViewPager2` drag/scroll.** Only update/replace `warmSlot` when `active` page changes and renders. | Clearing preload in `onPageScrollStateChanged(DRAGGING)` destroys the preloaded next item right before promotion. |
| **INV-05** | **Ownership token isolation.** `releaseOwner(oldOwner)` and `pause(oldOwner)` MUST verify `isOwner(oldOwner)` (monotonic ownership). | Android lifecycle order on Back is `B.onPause → A.onResume → B.onStop → B.onDestroy`. Late `B.onDestroy` must be a strict NO-OP after `A` acquires ownership. |
| **INV-06** | **Explicit bounded handoff window (`2000ms`).** `beginHandoff()` suppresses `pause()` during cross-Activity navigation AND schedules a `2000ms` auto-pause safety timeout. | Guarantees zero pause during real handoff and zero background audio leak if navigation is cancelled or user hits Home. |
| **INV-07** | **Hot-swap surfaces via `TextureView` + `PlayerView.switchTargetView`.** Do not use `SurfaceView` in vertical `ViewPager2` or cross-Activity handoff; do not null out `oldView.player` before `switchTargetView`. | Avoids `SurfaceView` z-order black holes and surface teardown flicker. |
| **INV-08** | **In-place episode hydration (`hydrateAroundActive`).** When `PlayDetail` opens immediately with a 1-item adopted placeholder and full episodes arrive later, insert leading/trailing items with `notifyItemRangeInserted`, NEVER `notifyDataSetChanged()`. | Preserves the live `ViewHolder` and `TextureView` without detaching or re-preparing the player. |
| **INV-09** | **Window-focus grace flag on `onResume()`.** When adopting a live handoff stream in `onResume()`, allow playback while `awaitingWindowFocus == true` until `onWindowFocusChanged(true)` arrives (clear on `onPause()`). | Prevents a 1–2 frame pause caused by `onResume()` preceding `onWindowFocusChanged(true)`. |
| **INV-10** | **Confirm new surface frame before hiding snapshot.** Display captured `TextureView` frame bitmap on `poster` until `onRenderedFirstFrame()` OR `SurfaceTexture.timestamp` advances (with `120ms` max fallback). | Prevents both black flash and static-poster jump. |
| **INV-11** | **Reference-count global playback side-effects (rewards/timers) & resync on lifecycle edges.** Never let an outgoing page's `onPause()` pause a process-global timer if the incoming page already owns playback; never rely solely on `onIsPlayingChanged(false -> true)` after adopting an already-playing stream. | Because the shared player never pauses during handoff, `ExoPlayer` will NOT re-emit `onIsPlayingChanged(true)`, and outgoing `onPause()` races with incoming `onResume()`. |
| **INV-12** | **Separate initial landing episode from episode switches for ad triggers.** First `showEpisode(start)` / `onItemSelected` on page entry is NOT a switch and MUST NEVER fire switch ads; enforce a `15s` entry grace window (`SystemClock.elapsedRealtime()`) for switch ads. | Resuming an odd episode `>= unlockIndex` from ForYou otherwise pops an interstitial ad immediately upon entering PlayDetail. |
| **INV-13** | **Coordinate non-pausing BottomSheets with focus gating and `touch_outside` resume.** Allow playback while `nonPausingSheetOpen == true` (still blocked when `pauseDialogCount > 0`); when dismissing via `touch_outside` (video area tap), set `awaitingEnterWindowFocus = true` before calling `resumeIfPaused()`. | `BottomSheetDialog` steals window focus while open and takes ~16–50ms to return focus to the Activity on dismiss. |

---

## 3. Codebase Module Map (SphereM Reference Implementation)

| File | Responsibility | Key Public / Internal APIs |
| :--- | :--- | :--- |
| `playback/SharedOwnPlayer.kt` | Global dual-instance `ExoPlayer` pool (`activeSlot` + `warmSlot`), tuned `DefaultLoadControl`, ownership tokens, 2s pause-free handoff window, frame snapshot store, `PlayerView.switchTargetView`. | `acquire`, `releaseOwner`, `beginHandoff`, `isHandoffActiveFor`, `cancelHandoff`, `attachView`, `detachView`, `canAdoptCurrentStream`, `adoptCurrentStream`, `prepareOrPromoteStream`, `preheatNext`, `peekHandoffSnapshot`, `consumeHandoffSnapshot` |
| `playback/OwnPlaybackPager.kt` | Vertical `ViewPager2` host (`offscreenPageLimit = 1`), early selection on `SCROLL_STATE_SETTLING`, post-first-frame preheat scheduler, frozen-frame cover handoff, `adoptImmediately`, `hydrateAroundActive`. | `replace`, `hydrateAroundActive`, `append`, `updateStreams`, `adoptImmediately`, `prepareHandoff`, `setAllowed`, `suspendPlayback`, `release` |
| `playback/OwnMediaCache.kt` | `150MB` LRU `SimpleCache` singleton + single-coroutine sequential disk preloader supporting progressive MP4 (`1MB`) and HLS (master/media `.m3u8` + `EXT-X-MAP` init + first 2 segments capped at `1MB`). | `createDataSourceFactory`, `createMediaSourceFactory`, `updateDiskPreloadWindow`, `cancelDiskPreload`, `clearCache` |
| `playback/OwnStreamChoices.kt` | Stream ranking & URL deduplication. Auto mode (`quality == null`) prefers `540P/480P` fast startup; manual mode prioritizes exact selected `qualityKey`. | `List<EpisodeStream>.playbackChoices(quality)`, `EpisodeStream.qualityKey` |
| `playback/OwnWatchRewards.kt` | Process-scoped active-owner set (`IdentityHashMap`) guarding global `HelperRewardShow` play/pause so outgoing `onPause()` cannot stop incoming page's reward progress. | `update(active)` |
| `dialogs/CommonDialogs.kt` | Non-pausing half-screen `BottomSheetDialog`s (episode selector, speed, quality) with top-right close button and `onDismiss(fromTouchOutside)` distinction. | `showOwnIndexSelectorDialog`, `showOwnOptionBottomSheet` |
| `fragment/OwnForYouFragment.kt` | ForYou feed controller: `beginHandoff` on same-episode detail launch, `300ms` detail metadata warm-up, synchronous `0ms` stream adoption on detail return via `SharedOwnPlayer.activeMediaKey` + `OwnLibrary.latestProgress`. | `openEpisode`, `syncCurrentCardAfterDetailReturn`, `syncPlay` |
| `activity/OwnDramaPlayActivity.kt` | PlayDetail controller: immediate `0ms` placeholder adoption in `initUI()` if `SharedOwnPlayer.canAdoptCurrentStream(expectedMediaKey)`, in-place episode hydration on `loadDetail()`, pause-free return handoff on exit (pauses only when showing back-recommend dialog or switching to another drama). | `initUI`, `loadDetail`, `onBackActioned`, `prepareSeamlessReturnToForYou` |
| `data/own/OwnLibrary.kt` | Synchronous in-memory latest progress map (`latestMemoryProgress`) + async Room persistence. | `saveProgress`, `latestProgress` |
| `data/own/OwnPreloadCache.kt` | In-memory TTL cache for ForYou page 1 (`3min`) and drama episode details (`5min`). | `preloadForYouIfEmpty`, `getOrFetchDetail` |
| `res/layout/item_own_playback_surface.xml` | Item layout with `PlayerView` (`app:surface_type="texture_view"`), `poster` overlay (`ImageView`), and `play_icon`. | `player_view`, `poster`, `play_icon` |

---

## 4. Architecture & Sequence Flows

### 4.1 High-Level Component Topology

```mermaid
flowchart LR
    FY["OwnForYouFragment (MainActivity)"] -->|Owner A| PagerA["OwnPlaybackPager (VP2 offscreen=1)"]
    DT["OwnDramaPlayActivity"] -->|Owner B| PagerB["OwnPlaybackPager (VP2 offscreen=1)"]

    PagerA --> Shared["SharedOwnPlayer (Singleton)"]
    PagerB --> Shared

    subgraph Pool["Dual ExoPlayer Pool"]
        Active["activeSlot (AudioFocus=true, vol=1)"]
        Warm["warmSlot (AudioFocus=false, vol=0, autoPlay=false)"]
        Active <-->|"Swap on swipe HIT"| Warm
    end

    Shared --> Pool
    Pool --> Cache["OwnMediaCache (150MB SimpleCache)"]
    PagerA -->|"Window: active+1..+3"| DiskPre["Background Disk Preloader (MP4 1MB / HLS 2 segs)"]
    PagerB -->|"Window: active+1..+3"| DiskPre
    DiskPre --> Cache
```

### 4.2 Flow A: Vertical Swipe in ForYou (Zero-Delay Switch)

```mermaid
sequenceDiagram
    participant User
    participant VP2 as ViewPager2 (offscreen=1)
    participant Pager as OwnPlaybackPager
    participant Pool as SharedOwnPlayer
    participant Disk as OwnMediaCache

    Note over Pager,Pool: Page N renders first frame
    Pool-->>Pager: onRenderedFirstFrame()
    Pager->>Pager: Hide poster & schedulePreheatAfterFirstFrame()
    Pager->>Pool: preheatNext(Page N+1 -> warmSlot, playWhenReady=false)
    Pager->>Disk: updateDiskPreloadWindow([N+1, N+2, N+3])

    User->>VP2: Flick up (DRAGGING -> onPageSelected(N+1) -> SETTLING)
    Note over Pager: Do NOT clear warmSlot on DRAGGING
    VP2->>Pager: onPageSelected(N+1) during SETTLING
    Pager->>Pool: adoptCurrentStream / prepareOrPromoteStream(N+1)
    Pool->>Pool: Swap warmSlot <-> activeSlot (old N becomes warmSlot)
    Pager->>Pool: attachView(offscreen TextureView N+1) & playWhenReady=true
    Note over User,VP2: Video N+1 plays live while settling into viewport
```

### 4.3 Flow B: ForYou → PlayDetail (0ms Pause-Free Handoff + In-Place Hydration)

```mermaid
sequenceDiagram
    participant FY as OwnForYouFragment
    participant Pool as SharedOwnPlayer
    participant DT as OwnDramaPlayActivity
    participant PagerDT as Detail OwnPlaybackPager

    FY->>Pool: beginHandoff(key="drama_ep", capture 1/2-scale TextureView Bitmap)
    FY->>DT: startActivity(id, episode, position, cover)
    FY->>FY: onPause() -> isHandoffActiveFor(FY)==true -> SKIP pause()

    DT->>Pool: canAdoptCurrentStream("drama_ep") == true
    DT->>DT: Show handoffSnapshot on ownInitialPoster (no spinner)
    DT->>PagerDT: setAllowed(true) + replace([placeholder("drama_ep")], 0)
    PagerDT->>Pool: acquire(PagerDT) [token++, FY.onOwnershipRevoked()]
    PagerDT->>Pool: attachView() -> PlayerView.switchTargetView(fyView, dtView)
    Pool-->>PagerDT: onRenderedFirstFrame / SurfaceTexture.timestamp changed
    PagerDT->>DT: onFirstFrame -> hide ownInitialPoster

    Note over DT: Async loadDetail() returns full [Ep 1..80]
    DT->>PagerDT: hydrateAroundActive(allPages, startIndex)
    PagerDT->>PagerDT: notifyItemRangeInserted(before & after) without detaching ViewHolder
    PagerDT->>Pool: preheatNext(Ep start+1 -> warmSlot)
```

### 4.4 Flow C: PlayDetail → Return to ForYou (0ms Pause-Free Return + Token Guard)

```mermaid
sequenceDiagram
    participant DT as OwnDramaPlayActivity
    participant Lib as OwnLibrary (In-Memory)
    participant Pool as SharedOwnPlayer
    participant FY as OwnForYouFragment

    DT->>Lib: saveProgress(card, currentEp, pos, dur) [sync map write]
    DT->>Pool: beginHandoff(key="drama_currentEp", capture snapshot)
    DT->>DT: finish() -> onPause() skips pause() because handoff active

    FY->>FY: onResume() [before onWindowFocusChanged(true)]
    FY->>Pool: Check activeMediaKey starts with "${card.id}_"
    FY->>Lib: latestProgress(card.id) [0ms sync read]
    FY->>FY: Update episode label + set awaitingReturnWindowFocus=true
    FY->>Pool: adoptImmediately() -> acquire(FY) [token++] + switchTargetView(dtView, fyView)
    Note over FY,Pool: Audio & video continue uninterrupted

    DT->>DT: onDestroy() -> releaseOwner(PagerDT)
    Pool->>Pool: isOwner(PagerDT) == false -> NO-OP (cannot pause or detach FY)
```

---

## 5. Exact Tuning Constants & Parameters

| Parameter | Value | Location | Rationale |
| :--- | :--- | :--- | :--- |
| `minBufferMs` | `12_000 ms` | `SharedOwnPlayer.createLoadControl` | Balances memory and rebuffer resilience for 1–2 min episodes. |
| `maxBufferMs` | `30_000 ms` | `SharedOwnPlayer.createLoadControl` | Caps memory footprint across 2 concurrent `ExoPlayer` instances. |
| `bufferForPlaybackMs` | `500 ms` | `SharedOwnPlayer.createLoadControl` | Cuts initial playback gate from ExoPlayer default `2500ms` to `500ms`. |
| `bufferForPlaybackAfterRebufferMs` | `1_200 ms` | `SharedOwnPlayer.createLoadControl` | Cuts stall recovery from `5000ms` to `1200ms`. |
| `prioritizeTimeOverSizeThresholds` | `true` | `SharedOwnPlayer.createLoadControl` | Ensures time-based startup trigger works predictably across bitrates. |
| `HANDOFF_TIMEOUT_MS` | `2_000 ms` | `SharedOwnPlayer` | Safety auto-pause if target Activity never acquires ownership. |
| `offscreenPageLimit` | `1` | `OwnPlaybackPager.init` | Pre-inflates adjacent `ViewHolder` & `TextureView` for settling-phase attach. |
| `itemViewCacheSize` | `2` | `OwnPlaybackPager.init` | Avoids ViewHolder re-bind on back-and-forth vertical swipes. |
| `MAX_CACHE_BYTES` | `150 MB` | `OwnMediaCache` | LRU disk cache for multi-episode & multi-drama reuse. |
| `MP4_PRELOAD_BYTES` | `1 MB` | `OwnMediaCache` | Pre-caches MP4 moov + opening ~3–5s into `SimpleCache`. |
| `HLS_PRELOAD_BUDGET_BYTES` | `1 MB` | `OwnMediaCache` | Pre-caches master/media `.m3u8` + `EXT-X-MAP` + first `2` segments. |
| `Disk Preload Window` | `active + 1..3` | `OwnPlaybackPager.syncPreload` | 3-item lookahead sequential single-coroutine queue. |
| `Auto Resolution Priority` | `480–600p (540p) > 601–760p (720p) > 320–479p (360p) > 760p+` | `OwnStreamChoices` | Fast first frame; within same tier prefers lower bitrate. |
| `Snapshot Downscale` | `width / 2 × height / 2` | `SharedOwnPlayer` / `OwnPlaybackPager` | `< 3ms` capture latency on main thread, 75% less bitmap memory. |
| `Surface Reveal Timeout` | `120 ms` | `OwnPlaybackPager.revealLiveSurfaceSafely` | Ensures snapshot never gets stuck if player is paused on adopt. |
| `Detail Metadata Preheat Delay` | `300 ms` | `OwnForYouFragment` | Avoids competing with first frame while ensuring detail cache hits before tap. |

---

## 6. Minimal Porting Blueprint (For Other Android Projects)

To replicate this exact behavior in any Media3-based Android short-drama app:

```kotlin
// 1. Key identity contract (must be identical between Feed & Detail)
fun mediaKey(dramaId: String, episodeNumber: Int): String = "${dramaId}_${episodeNumber}"

// 2. Dual-slot manager contract
interface SeamlessPlayerPool {
    fun acquire(owner: Owner, listener: Player.Listener): Long
    fun beginHandoff(owner: Owner, targetMediaKey: String?)
    fun isHandoffActiveFor(owner: Owner): Boolean
    fun attachView(owner: Owner, view: PlayerView) // uses PlayerView.switchTargetView
    fun canAdoptCurrentStream(mediaKey: String?, candidateUrls: List<String> = emptyList()): Boolean
    fun adoptCurrentStream(owner: Owner, mediaKey: String?, candidateUrls: List<String> = emptyList(), resumeAt: Long = 0L): Boolean
    fun prepareOrPromoteStream(owner: Owner, mediaItem: MediaItem, url: String, mediaKey: String?, resumeAt: Long, playbackSpeed: Float): Boolean
    fun preheatNext(owner: Owner, mediaItem: MediaItem?, url: String?, mediaKey: String?, resumeAt: Long = 0L): Boolean
    fun releaseOwner(owner: Owner, clearMedia: Boolean = false) // NO-OP if !isOwner(owner)
}

// 3. Required UI hooks
// - Feed -> Detail (same episode):
//     pager.prepareHandoff(mediaKey) -> startActivity(...)
// - Detail initUI():
//     if (pool.canAdoptCurrentStream(expectedKey)) {
//         showHandoffSnapshot()
//         pager.setAllowed(true)
//         pager.replace(listOf(placeholderPage(expectedKey)), 0, resumePos)
//     }
//     // when full episode list arrives:
//     pager.hydrateAroundActive(allPages, startIndex, fallbackPos)
// - Detail -> Feed (back exit, not switching to another drama):
//     saveMemoryProgressSync() -> pager.prepareHandoff(currentKey) -> finish()
// - Feed onResume() after Detail return:
//     if (pool.activeMediaKey?.startsWith("${dramaId}_") == true) {
//         awaitingReturnWindowFocus = !root.hasWindowFocus()
//         pager.adoptImmediately(index, pool.activeMediaKey!!)
//     }
```

---

## 7. Verification & Diagnostics Checklist

### 7.1 Logcat Signals to Verify Correct Behavior
Filter Logcat for `SharedOwnPlayer`, `OwnPreload`, and `OwnMediaCache`:
- **ForYou → Detail handoff**:
  1. `SharedOwnPlayer beginHandoff owner=for_you#... key=<id>_<ep> hasSnap=true`
  2. `SharedOwnPlayer acquire token=<N> -> detail#... (from for_you#...)`
  3. `SharedOwnPlayer seamless adopt active key=<id>_<ep> pos=<ms>` (no re-prepare)
- **ForYou vertical swipe (warm hit)**:
  1. After page N first frame: `SharedOwnPlayer preheat warm key=<next_id>_<ep> pos=<ms>`
  2. On flick to page N+1: `SharedOwnPlayer seamless promote warm -> active key=<next_id>_<ep> state=3` (`STATE_READY`)
- **Detail → ForYou return**:
  1. `SharedOwnPlayer beginHandoff owner=detail#... key=<id>_<new_ep> hasSnap=true`
  2. `SharedOwnPlayer acquire token=<N+1> -> for_you#... (from detail#...)`
  3. `SharedOwnPlayer seamless adopt active key=<id>_<new_ep>`
  4. Late `Detail.onDestroy`: no `SharedOwnPlayer release` pause triggered (ownership already transferred).

### 7.2 Mandatory Edge-Case Matrix
| Case | Expected Behavior |
| :--- | :--- |
| Tap Detail within `500ms` of entering ForYou | Video keeps playing on placeholder page while `detail` API loads; full episode list hydrates in-place with zero interruption. |
| Watch Ep 1 → Ep 4 in Detail, then press Back | ForYou immediately updates episode badge to `Ep.4` and continues playing Ep 4 with zero pause or re-buffer. |
| Back-recommend dialog appears in Detail | Video pauses while dialog is visible; tapping **Exit** resumes smoothly back in ForYou; tapping **Recommended Drama** opens new drama without stale handoff. |
| Fast fling 3+ dramas in ForYou | `N+1` hits `warmSlot`; `N+2`/`N+3` hit `SimpleCache` disk preload (`1MB` MP4 or first 2 HLS segments). |
| Swipe down to `N+1`, then immediately swipe back up to `N` | Old `activeSlot` (page `N`) was demoted to `warmSlot`, so swiping back up also promotes instantaneously. |
| Press Home / switch bottom tab / lock screen | `beginHandoff` was NOT called → `onPause` immediately pauses playback; zero background audio leak. |
| Open Detail from Home / History / Search | Cold start path runs normally with `540P` auto choice + `500ms` startup buffer + Ep `N+1` warm preheat. |
| Manual quality switch (e.g., `360P` / `720P` / `1080P`) | `allowAdopt = false` forces clean stream switch at current position; `OwnPlaybackRoutingTest` verifies stream ordering. |

### 7.3 Known Device Caveat
- On ultra-low-end SoCs that restrict simultaneous hardware video decoders to 1 instance, `warmSlot` may throw a codec initialization error (`MediaCodec` resource exhaustion). `SharedOwnPlayer` isolates `warmSlot` errors (`slot.hasError = true`) so playback automatically degrades to single-instance `activeSlot` + `SimpleCache` disk preload without crashing or interrupting the active stream.

---

## 8. Pitfalls & Bug Postmortems (Lessons Learned — Do Not Repeat)

> **For AI Agents**: Every bug below actually occurred in production/dev testing after merging into a process-global shared player (`SharedOwnPlayer`). Before modifying playback, Activity lifecycle, reward timers, episode ads, or bottom sheets, verify your change does **not** reintroduce any of **BUG-01** through **BUG-07**.

### Quick Regression Matrix

| Bug ID | Symptom | Root Cause (One-Line) | Guardrail / Fix Location |
| :--- | :--- | :--- | :--- |
| **BUG-01** | ForYou → Detail video plays smoothly, but reward progress freezes for seconds & seekbar resets to `0`. | Shared player stays `isPlaying=true` (no new `onIsPlayingChanged(true)` callback), outgoing `ForYou.onPause()` stops global `HelperRewardShow`, and `renderEpisode()` hardcoded `seekbar(0, 0)`. | `OwnWatchRewards.kt` (`activeOwners` set), `OwnDramaPlayActivity.syncRewardCounting()`, `renderEpisode()` live position |
| **BUG-02** | Entering Detail from ForYou immediately pops a switch interstitial ad (`dlmsf_switch_int`) with no swipe or dialog. | Initial landing `showEpisode(start)` / `onItemSelected` entered switch-ad logic when landing on an odd episode `>= unlockIndex`. | `OwnDramaPlayActivity.handleEpisodeSelection()` & `PangleDramaPlayActivity.onItemSelected()` (`!hasSelectedFirstEpisode` skip + `15s` enter grace) |
| **BUG-03** | Swiping to next ForYou drama still cold-starts despite `warmSlot` preheat running. | `onPageScrollStateChanged(SCROLL_STATE_DRAGGING)` cleared pending preload right before promotion. | `OwnPlaybackPager.kt` (never clear preload on `DRAGGING`; promote on `SETTLING`) |
| **BUG-04** | Returning from Detail to ForYou pauses video ~300ms later. | Android lifecycle order `Detail.onPause → ForYou.onResume → Detail.onStop → Detail.onDestroy` caused late `Detail.onDestroy` to pause/release the shared player. | `SharedOwnPlayer.kt` monotonic ownership check `isOwner(owner)` on every `pause`/`detach`/`releaseOwner` |
| **BUG-05** | Brief 1–2 frame audio/video pause immediately after seamless Activity entry/return. | `onResume()` runs before `onWindowFocusChanged(true)`, so focus-gated `syncPlay()` paused the adopted stream until focus arrived. | `OwnDramaPlayActivity.awaitingEnterWindowFocus` & `OwnForYouFragment.awaitingReturnWindowFocus` |
| **BUG-06** | Video paused while opening half-screen sheet (episodes/speed/quality), OR tapping video area to close sheet didn't resume a paused video. | `BottomSheetDialog` steals window focus while open and delays focus return (~16–50ms) on dismiss; `touch_outside` was indistinguishable from close button. | `CommonDialogs.kt` (`touch_outside` → `onDismiss(fromTouchOutside)`), `OwnPlaybackPager.resumeIfPaused()`, `OwnDramaPlayActivity.exitHalfScreenSheet()` |
| **BUG-07** | Showing a non-intrusive bottom bar ("Continue Watching") paused ForYou video. | `DialogFragment` triggered `FragmentLifecycleCallbacks` (`HelperRewardShow.isPauseFragment`) and/or stole window focus. | Embed compact bar in Activity layout (no window focus steal) + exclude non-pausing fragments in `HelperRewardShow.isPauseFragment()` |

---

### Detailed Postmortems

#### BUG-01: Reward Progress Freezes & Seekbar Flashes Zero on ForYou → Detail Handoff
- **Observed behavior**: After merging into `SharedOwnPlayer`, tapping a drama in ForYou transitioned seamlessly to `OwnDramaPlayActivity`, but the circular reward progress stayed frozen for several seconds, reward badge was hidden until `loadDetail()` returned, and the seekbar momentarily reset to `0`.
- **Why it happened (3 compounding causes)**:
  1. **Edge-triggered callback assumption**: In a single-Activity-owned player, starting playback always transitions `isPlaying: false → true`, firing `onIsPlayingChanged(true)`. With a shared pause-free player, `isPlaying` is **already `true`** during `OwnDramaPlayActivity.initUI()`. At that moment `getActivityState()` and `hasWindowFocus()` are still `false`, so `onPlaybackChanged(true)` evaluated the guard as `false`. When `onResume()` and `onWindowFocusChanged(true)` fired later, `ExoPlayer` did not re-emit `onIsPlayingChanged(true)`.
  2. **Global singleton pause race**: `OwnForYouFragment.onPause()` unconditionally called `HelperRewardShow.pauseMoneyProgress()`, stopping the process-wide reward coroutine even though `OwnDramaPlayActivity` was actively playing.
  3. **Stale UI reset**: `OwnDramaPlayActivity.initUI()` hid `layoutPriceProgress`/`tvTipsNum` until `loadDetail()` completed, and `renderEpisode()` hardcoded `binding.seekbar.renderPlaybackSeek(0, 0)`.
- **Mandatory prevention rules**:
  - Any process-global side effect driven by playback (reward timers, watch-time meters) **MUST** use an owner set (`OwnWatchRewards.activeOwners`), only pausing the global job when `activeOwners.isEmpty()`.
  - Every lifecycle/focus transition (`onResume`, `onWindowFocusChanged`, `adoptImmediately`) **MUST** explicitly level-sync (`syncRewardCounting()`) using current `playback.isPlaying`, never waiting for an `ExoPlayer` edge event.
  - On seamless adopt (`canSeamlessAdoptNow == true`), immediately show playback HUD/reward views and bind live `playback.position` / `playback.duration` (never hardcode `(0, 0)`).

#### BUG-02: Unexpected Switch Interstitial Ad Immediately on Entering PlayDetail
- **Observed behavior**: Entering `OwnDramaPlayActivity` (or `PangleDramaPlayActivity`) from ForYou immediately showed `dlmsf_switch_int` without the user switching episodes or opening any dialog.
- **Why it happened**:
  - ForYou resumes a drama's last watched episode (via `ForYouWatchHelper`), which can already be an odd episode `>= unlockIndex` (e.g., Ep 3, 5, 7).
  - When `loadDetail()` hydrated the episode list (`hydrateAroundActive` + `showEpisode(start)` or `replace` → `onPage(start)`), `handleEpisodeSelection(episode)` ran with `hasSelectedFirstEpisode == false` and evaluated the switch-ad rule (`episode >= unlockIndex && episode % 2 == 1`), misidentifying initial landing as an episode switch.
- **Mandatory prevention rules**:
  - Treat `!hasSelectedFirstEpisode` strictly as **initial landing**: mark `hasSelectedFirstEpisode = true`, record parity/timestamp, silently unlock the landing episode, and `return` before any switch-ad or `ad_chance` logic.
  - Enforce `ENTER_PAGE_SWITCH_AD_GRACE_MS = 15_000L` (measured via monotonic `SystemClock.elapsedRealtime() - pageEnteredAtMs`) so real episode switches within the first 15s of entering PlayDetail also skip switch interstitial ads (and do not accumulate `isForceShowAd` debt). Explicit clicks on locked future episodes inside the episode selector remain governed by the ad-unlock flow.

#### BUG-03: Clearing Preload on `ViewPager2` `DRAGGING`
- **Observed behavior**: Even with `warmSlot` preheating implemented, vertical swiping in ForYou still showed a cold-start delay.
- **Why it happened**: `onPageScrollStateChanged(SCROLL_STATE_DRAGGING)` called `clearPendingPreload()`, wiping out the pre-decoded next video the instant the user's finger touched the screen.
- **Mandatory prevention rules**:
  - Never clear `warmSlot` or disk preload on `DRAGGING` (`INV-04`).
  - Switch/promote on `SCROLL_STATE_SETTLING` once `onPageSelected` fires, and schedule the next preheat only after the newly active page renders its first frame (`INV-03`).

#### BUG-04: Late `onDestroy()` of Outgoing Activity Killing Incoming Activity's Playback
- **Observed behavior**: Pressing Back from `OwnDramaPlayActivity` to `OwnForYouFragment` initially resumed seamlessly, then froze/paused ~300–500ms later.
- **Why it happened**: Android calls `Detail.onDestroy()` **after** `ForYou.onResume()`. Without ownership validation, `Detail.onDestroy()` released/paused the shared player after ForYou had already adopted it.
- **Mandatory prevention rules**:
  - Every mutating call on `SharedOwnPlayer` (`pause`, `detachView`, `clearPendingPreload`, `releaseOwner`) MUST check `isOwner(owner)` and immediately no-op if ownership has moved (`INV-05`).
  - On system Back / gesture finish (`isFinishing`), trigger `prepareSeamlessReturnToForYou()` inside `onPause()` if not already prepared (unless explicitly switching to another drama).

#### BUG-05: `onResume()` vs `onWindowFocusChanged(true)` 1–2 Frame Pause Glitch
- **Observed behavior**: Seamless handoff between ForYou and PlayDetail still had a micro-stutter / audio hiccup right at Activity entry or return.
- **Why it happened**: `onResume()` executes before `onWindowFocusChanged(true)`. Because playback allowance checked `hasWindowFocus()`, `syncPlay()` paused the live stream for 1–2 frames until window focus arrived.
- **Mandatory prevention rules**:
  - Set `awaitingEnterWindowFocus = true` (Detail) / `awaitingReturnWindowFocus = true` (ForYou) whenever seamlessly adopting a live handoff stream; clear the flag in `onWindowFocusChanged(true)` and unconditionally in `onPause()` (`INV-09`).

#### BUG-06: Half-Screen Non-Pausing Sheets (Episodes / Speed / Quality) Focus & Tap-to-Resume
- **Observed behavior**:
  1. Opening the episode/speed/quality `BottomSheetDialog` caused `Activity.onWindowFocusChanged(false)`, pausing video playback even though the top 50%–70% of the screen was meant to keep playing.
  2. When the user manually paused the video (`userPaused = true`), opened the sheet, and tapped the visible video playback area (`touch_outside`) to close the sheet, the sheet closed without resuming playback.
- **Mandatory prevention rules**:
  - Maintain `nonPausingSheetOpen` in `isPlaybackAllowedNow()`, **strictly below** `if (!getActivityState()) return false` and `if (pauseDialogCount > 0) return false` so real pause dialogs (reward popups, ads) always win.
  - Attach a click listener to `BottomSheetDialog`'s `com.google.android.material.R.id.touch_outside` view to pass `fromTouchOutside = true` into `onDismiss(fromTouchOutside)`.
  - On `exitHalfScreenSheet(resumeIfPaused = fromTouchOutside)`, set `awaitingEnterWindowFocus = true` (bridging the ~16–50ms focus-return window after sheet dismissal), call `syncPlaybackAllowance()`, and call `OwnPlaybackPager.resumeIfPaused()`. Clicking the sheet's close icon (`iv_close`) or Back passes `fromTouchOutside = false` and preserves the prior play/pause state.

#### BUG-07: Non-Intrusive Overlay / Bottom Bar Pausing Video via `DialogFragment` Hook
- **Observed behavior**: Showing a lightweight "Continue Watching" prompt on app re-entry paused the ForYou video underneath.
- **Why it happened**: Global `FragmentLifecycleCallbacks` treated every `DialogFragment` as a pause-inducing modal (`HelperRewardShow.isPauseFragment`), and a focusable `DialogFragment` window also triggers `onWindowFocusChanged(false)`.
- **Mandatory prevention rules**:
  - Prefer embedding lightweight prompts directly into the Activity's root layout (e.g., `MainActivity` bottom bar above `bottom_nav`) with slide-up/down animation and auto-hide, avoiding a separate window altogether.
  - If a `DialogFragment` must remain non-pausing, exclude it explicitly in `HelperRewardShow.isPauseFragment()` and set `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL` without `FLAG_DIM_BEHIND`.
