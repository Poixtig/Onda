package com.poixtig.onda.ui.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import com.poixtig.onda.data.api.BiliAiSummary
import com.poixtig.onda.data.api.BiliChapter
import com.poixtig.onda.data.api.BiliCommentPage
import com.poixtig.onda.data.api.BiliStreamOption
import com.poixtig.onda.data.api.BiliSubtitleCue
import com.poixtig.onda.data.api.BiliSubtitleTrack
import com.poixtig.onda.data.api.BiliVideoCard
import com.poixtig.onda.data.api.BiliVideoDetail
import com.poixtig.onda.data.api.BiliVideoshotInfo
import com.poixtig.onda.data.api.BiliSteinEdgeInfo
import com.poixtig.onda.data.api.SponsorSegment
import com.poixtig.onda.player.BiliLiveDanmakuMsg
import com.poixtig.onda.player.BiliWebMaskSession
import com.poixtig.onda.player.OndaDanmakuView
import com.poixtig.onda.player.OndaPlayerHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Decoupled reactive state holder for [OndaPlayerScreen],
 * including the Unified Adaptive Linear Seek Engine (with 3 hard locks).
 */
@Stable
class OndaPlayerUiState(
    initialQueue: List<BiliVideoCard>,
    initialIndex: Int,
    private val scope: CoroutineScope
) {
    val rootFocus = FocusRequester()
    val pauseFirstFocus = FocusRequester()
    val drawerFirstFocus = FocusRequester()
    val detailFirstFocus = FocusRequester()

    var queue by mutableStateOf(initialQueue)
    var currentIdx by mutableIntStateOf(initialIndex.coerceIn(0, (initialQueue.size - 1).coerceAtLeast(0)))
    var detail by mutableStateOf<BiliVideoDetail?>(null)
    var relatedVideos by mutableStateOf<List<BiliVideoCard>>(emptyList())
    var streams by mutableStateOf<List<BiliStreamOption>>(emptyList())
    var activeStreamIdx by mutableIntStateOf(0)
    var activeBackupIdx by mutableIntStateOf(0)
    var triedAltCodec by mutableStateOf(false)
    var triedDurlFallback by mutableStateOf(false)
    var triedStreamRefresh by mutableStateOf(false)
    var triedAacAudioFallback by mutableStateOf(false)
    var activeEpIdx by mutableIntStateOf(0)
    var loadingHint by mutableStateOf<String?>("正在解析视频...")
    var toastMsg by mutableStateOf<String?>(null)

    var pauseBarTouchNonce by mutableIntStateOf(0)
    var menuTouchNonce by mutableIntStateOf(0)
    var pausedBarVisible by mutableStateOf(false)
    var menuDrawerOpen by mutableStateOf(false)
    var detailSheetOpen by mutableStateOf(false)
    var collectionSheetOpen by mutableStateOf(false)
    var pagePickerOpen by mutableStateOf(false)
    var commentDrawerOpen by mutableStateOf(false)
    var coinDialogOpen by mutableStateOf(false)
    var favDialogOpen by mutableStateOf(false)
    var chapterSheetOpen by mutableStateOf(false)
    var aiSummaryOpen by mutableStateOf(false)

    var tripleBurst by mutableStateOf(false)
    var liked by mutableStateOf(false)
    var disliked by mutableStateOf(false)
    var coinCount by mutableIntStateOf(0)
    var favoured by mutableStateOf(false)

    var seekPreviewMs by mutableLongStateOf(-1L)
    var seekOriginMs by mutableLongStateOf(0L)
    var seekIsForward by mutableStateOf(true)
    var seekBarVisible by mutableStateOf(false)
    var currentPosMs by mutableLongStateOf(0L)
    var bufferedPosMs by mutableLongStateOf(0L)

    var showTitleBanner by mutableStateOf(false)
    var restartPromptVisible by mutableStateOf(false)
    var restartPromptFromMs by mutableLongStateOf(0L)
    var restartPromptJob: Job? = null

    var danmakuViewRef by mutableStateOf<OndaDanmakuView?>(null)
    var webMaskSession by mutableStateOf<BiliWebMaskSession?>(null)
    var hasWebMask by mutableStateOf(false)
    var lastBackPressMs by mutableLongStateOf(0L)

    var okHoldJob: Job? = null
    var tripleChargeProgress by mutableFloatStateOf(-1f)
    var okConsumedAsLongPress by mutableStateOf(false)
    var okDownOnRoot by mutableStateOf(false)
    var udHoldJob: Job? = null
    var udDownKeyCode: Int = 0
    var udConsumedAsLongPress: Boolean = false

    fun cancelPendingUdTap() {
        udHoldJob?.cancel()
        udHoldJob = null
        udDownKeyCode = 0
        udConsumedAsLongPress = false
    }

    var activeCid by mutableLongStateOf(0L)
    var isInteractiveVideo by mutableStateOf(false)
    var steinGraphVersion by mutableLongStateOf(0L)
    var steinEdgeInfo by mutableStateOf<BiliSteinEdgeInfo?>(null)
    var steinChoiceOverlayOpen by mutableStateOf(false)
    var steinCountdownSec by mutableIntStateOf(8)
    var steinSwitching by mutableStateOf(false)
    val steinFirstFocus = FocusRequester()
    var opStartMs by mutableLongStateOf(0L)
    var opEndMs by mutableLongStateOf(0L)
    var edStartMs by mutableLongStateOf(0L)
    var skippedOpThisEp by mutableStateOf(false)
    var skippedEdThisEp by mutableStateOf(false)

    var chapters by mutableStateOf<List<BiliChapter>>(emptyList())
    var subtitleTracks by mutableStateOf<List<BiliSubtitleTrack>>(emptyList())
    var activeSubtitleIdx by mutableIntStateOf(0)
    var subtitleCues by mutableStateOf<List<BiliSubtitleCue>>(emptyList())
    var subtitleTrackLabel by mutableStateOf("")
    var activeSubtitleText by mutableStateOf<String?>(null)
    var videoshotInfo by mutableStateOf<BiliVideoshotInfo?>(null)
    var onlineTotal by mutableStateOf("")
    var sponsorSegments by mutableStateOf<List<SponsorSegment>>(emptyList())
    val skippedSponsorStarts = mutableSetOf<Long>()
    var aiSummary by mutableStateOf<BiliAiSummary?>(null)
    var aiSummaryCid by mutableLongStateOf(0L)
    var aiSummaryLoading by mutableStateOf(false)
    val loadedDmSegs: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    val inFlightDmSegs: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    val commentPageCache: MutableMap<Pair<Long, Int>, BiliCommentPage> =
        java.util.Collections.synchronizedMap(LinkedHashMap())
    var liveDanmakuList by mutableStateOf<List<BiliLiveDanmakuMsg>>(emptyList())

    // --- Adaptive Linear Seek Engine internals ---
    private var toastJob: Job? = null
    private var seekHideJob: Job? = null
    private var seekHoldJob: Job? = null
    private var seekCommitJob: Job? = null
    private var seekHoldDir: Int = 0 // -1 rewind, +1 forward, 0 idle
    private var seekIsHolding: Boolean = false
    private var seekFloatMs: Double = -1.0

    val curCard: BiliVideoCard? get() = queue.getOrNull(currentIdx)

    val currentPartLabel: String
        get() {
            val pages = detail?.pages.orEmpty()
            if (pages.size <= 1) return ""
            val ep = pages.getOrNull(activeEpIdx) ?: return ""
            val pt = ep.partTitle.trim()
            return if (pt.isNotBlank()) "P${ep.page}/${pages.size} · $pt" else "P${ep.page}/${pages.size}"
        }

    val displayTitleWithPart: String
        get() {
            val base = curCard?.title.orEmpty()
            val part = currentPartLabel
            return when {
                part.isBlank() -> base
                base.isBlank() -> part
                else -> "$part  |  $base"
            }
        }
    val curStream: BiliStreamOption? get() = streams.getOrNull(activeStreamIdx)

    fun hasAnyOverlayOpen(): Boolean =
        menuDrawerOpen || pausedBarVisible || detailSheetOpen || commentDrawerOpen ||
            coinDialogOpen || favDialogOpen || collectionSheetOpen || aiSummaryOpen ||
            pagePickerOpen || chapterSheetOpen || steinChoiceOverlayOpen

    fun showToast(m: String) {
        toastJob?.cancel()
        toastMsg = m
        toastJob = scope.launch {
            delay(2_400L)
            if (toastMsg == m) toastMsg = null
        }
    }

    /**
     * Lock 1: Duration-tiered speed cap (seconds per real-time second):
     *   <= 60s       -> 4 s/s
     *   1 - 15 min   -> durSec / 8  (clamped 4..90 s/s)
     *   > 15 min     -> durSec / 10 (clamped 90..300 s/s)
     */
    private fun maxSeekRateSecPerSec(durationMs: Long): Double {
        val durSec = (durationMs / 1000.0).coerceAtLeast(1.0)
        return when {
            durSec <= 60.0 -> 4.0
            durSec <= 900.0 -> (durSec / 8.0).coerceIn(4.0, 90.0)
            else -> (durSec / 10.0).coerceIn(90.0, 300.0)
        }
    }

    /** Lock 2: Boundary clamp [0, durationMs - 1000ms] so holding right never triggers STATE_ENDED. */
    private fun clampSeekMs(rawMs: Long, durationMs: Long): Long {
        val maxSafe = (durationMs - 1_000L).coerceAtLeast(0L)
        return rawMs.coerceIn(0L, maxSafe)
    }

    /**
     * Triggered on initial KeyDown (repeatCount == 0) of LEFT / RIGHT:
     *  - Instant adaptive tap step (2s / 5s / 10s / 15s depending on duration)
     *  - Reversing direction resets hold ramp immediately (Lock 3)
     *  - Holding > 220ms engages smooth linear ramp from 1s/s -> maxCap over 2.5s
     */
    fun onSeekKeyDown(forward: Boolean, playerHost: OndaPlayerHost) {
        val dur = playerHost.state.value.durationMs.coerceAtLeast(playerHost.exoPlayer.duration.coerceAtLeast(0L))
        if (dur <= 0L) return
        val dir = if (forward) 1 else -1

        // Lock 3: Reverse direction instantly resets hold timer & cancels prior hold loop
        if (seekHoldDir != 0 && seekHoldDir != dir) {
            seekHoldJob?.cancel()
            seekHoldJob = null
            seekIsHolding = false
        }

        seekCommitJob?.cancel()
        seekHideJob?.cancel()
        seekHoldDir = dir
        seekIsForward = forward
        seekIsHolding = false

        val baseMs = if (seekPreviewMs >= 0L) {
            seekPreviewMs
        } else {
            val cur = playerHost.exoPlayer.currentPosition.coerceAtLeast(0L)
            seekOriginMs = cur
            cur
        }

        val tappedMs = clampSeekMs(baseMs + dir * shortSeekStepMs(dur), dur)
        playerHost.setScrubbingMode(true)
        seekFloatMs = tappedMs.toDouble()
        seekPreviewMs = tappedMs
        seekBarVisible = true

        seekHoldJob?.cancel()
        seekHoldJob = scope.launch {
            delay(220L)
            seekIsHolding = true
            val rampStartMs = System.nanoTime() / 1_000_000L
            var lastTickMs = rampStartMs
            val maxRate = maxSeekRateSecPerSec(dur)
            val tickMs = 50L
            val maxSafeDouble = (dur - 1_000L).coerceAtLeast(0L).toDouble()
            while (isActive && seekHoldDir == dir) {
                delay(tickMs)
                val nowMs = System.nanoTime() / 1_000_000L
                val dtMs = (nowMs - lastTickMs).coerceIn(1L, 250L)
                lastTickMs = nowMs
                val heldSec = (nowMs - rampStartMs) / 1000.0
                val rampFraction = (heldSec / 2.5).coerceIn(0.0, 1.0)
                val rateSecPerSec = 1.0 + (maxRate - 1.0) * rampFraction
                val deltaMs = rateSecPerSec * dtMs * dir
                val nextDouble = (seekFloatMs + deltaMs).coerceIn(0.0, maxSafeDouble)
                seekFloatMs = nextDouble
                seekPreviewMs = nextDouble.toLong()
            }
        }
    }

    /** Triggered on KeyUp of LEFT / RIGHT: immediately stops ramp & commits seek seamlessly. */
    fun onSeekKeyUp(forward: Boolean, playerHost: OndaPlayerHost) {
        val dir = if (forward) 1 else -1
        if (seekHoldDir != dir) return
        val wasHolding = seekIsHolding
        seekHoldJob?.cancel()
        seekHoldJob = null
        seekHoldDir = 0
        seekIsHolding = false

        val targetMs = seekPreviewMs
        if (targetMs < 0L) return

        // Quick tap gets a short 180ms coalesce window for consecutive taps; long-press commits immediately.
        seekCommitJob?.cancel()
        seekCommitJob = scope.launch {
            if (!wasHolding) delay(180L)
            commitSeekInternal(targetMs, playerHost)
        }
    }

    private fun commitSeekInternal(targetMs: Long, playerHost: OndaPlayerHost) {
        playerHost.setScrubbingMode(false)
        playerHost.seekTo(targetMs)
        currentPosMs = targetMs
        val ps = playerHost.state.value
        danmakuViewRef?.syncClock(targetMs, ps.isPlaying, ps.playbackSpeed)
        seekFloatMs = -1.0
        seekHideJob?.cancel()
        seekHideJob = scope.launch {
            delay(950L)
            seekPreviewMs = -1L
            seekBarVisible = false
        }
    }

    fun cancelSeekPreview(playerHost: OndaPlayerHost) {
        seekHoldJob?.cancel()
        seekCommitJob?.cancel()
        seekHideJob?.cancel()
        seekHoldDir = 0
        seekIsHolding = false
        seekFloatMs = -1.0
        seekPreviewMs = -1L
        seekBarVisible = false
        playerHost.setScrubbingMode(false)
    }

    companion object {
        fun shortSeekStepMs(durationMs: Long): Long = when {
            durationMs < 5L * 60_000L -> 2_000L
            durationMs < 30L * 60_000L -> 5_000L
            durationMs < 120L * 60_000L -> 10_000L
            else -> 15_000L
        }
    }
}
