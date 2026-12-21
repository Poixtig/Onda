package com.poixtig.onda.ui.player
import com.poixtig.onda.data.api.*

import android.view.KeyEvent
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type
import com.poixtig.onda.OndaApp
import com.poixtig.onda.data.prefs.OndaSettings
import com.poixtig.onda.data.prefs.UpBingeMode
import com.poixtig.onda.player.OndaPlayerHost
import com.poixtig.onda.player.OndaPlayerState
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Decoupled TV D-Pad & remote key router for [OndaPlayerScreen] (Scheme 1A):
 *  - Normal / PGC full-screen:
 *      - DOWN short -> immediately open bottom control / episodes / Up-Next bar WITHOUT pausing (5s auto-hide)
 *      - DOWN long (480ms) / CH- / MEDIA_NEXT -> switch to next video cleanly without mis-triggers
 *      - UP short -> immediately slide out right-side comment drawer WITHOUT pausing
 *      - UP long (480ms) / CH+ / MEDIA_PREVIOUS -> switch to previous video cleanly without mis-triggers
 *      - LEFT / RIGHT -> Unified Adaptive Linear Seek Engine (1s tap, >220ms linear ramp with 3 hard locks)
 *      - OK short -> toggle play/pause + show bottom bar (or restart from 0 when resume toast visible)
 *      - OK long  -> triple-like charge (一键三连)
 *      - MENU -> bottom-docked frosted glass settings bar
 *      - BACK -> strict single-layer dismiss + focus restore
 *  - Live room full-screen:
 *      - UP / DOWN / CH+ / CH- -> switch previous / next live room immediately
 */
internal fun advanceOnVideoEnded(
    ui: OndaPlayerUiState,
    settings: OndaSettings,
    fromUpSpace: Boolean
) {
    val canAutoAdvance = if (fromUpSpace) settings.upBingeMode != UpBingeMode.OFF else settings.autoPlayNext
    if (!canAutoAdvance) return

    // Priority 1: Next part (分P) of the current multi-part video
    val pages = ui.detail?.pages.orEmpty()
    if (pages.size > 1 && ui.activeEpIdx + 1 < pages.size) {
        val nextEp = ui.activeEpIdx + 1
        ui.activeEpIdx = nextEp
        val partTitle = pages[nextEp].partTitle.trim()
        val suffix = if (partTitle.isNotBlank()) " · ${partTitle.take(16)}" else ""
        ui.showToast("自动连播 P${nextEp + 1}/${pages.size}$suffix")
        return
    }

    // Priority 2: Next episode in the same UGC collection (合集) when not in UP space binge mode
    if (!fromUpSpace) {
        val ugcEps = ui.detail?.ugcSeasonEpisodes.orEmpty()
        val curBvid = ui.curCard?.bvid.orEmpty()
        if (ugcEps.size > 1 && curBvid.isNotBlank()) {
            val ugcIdx = ugcEps.indexOfFirst { it.bvid == curBvid }
            if (ugcIdx >= 0 && ugcIdx + 1 < ugcEps.size) {
                val nextCard = ugcEps[ugcIdx + 1]
                if (ui.queue.getOrNull(ui.currentIdx + 1)?.bvid != nextCard.bvid) {
                    ui.queue = ugcEps
                    ui.activeEpIdx = 0
                    ui.currentIdx = ugcIdx + 1
                    ui.showToast("连播合集下一集：${nextCard.title.take(18)}")
                    return
                }
            }
        }
    }

    // Priority 3: Advance in playback queue (always reset activeEpIdx to 0 for the new video)
    if (fromUpSpace) {
        when (settings.upBingeMode) {
            UpBingeMode.ASCENDING -> {
                if (ui.currentIdx > 0) {
                    ui.activeEpIdx = 0
                    ui.currentIdx--
                    ui.showToast("正序连播：下一条更新（剩余 ${ui.currentIdx} 条）")
                } else {
                    ui.showToast("已追完该 UP 主全部最新更新")
                }
            }
            UpBingeMode.DESCENDING -> {
                if (ui.currentIdx + 1 < ui.queue.size) {
                    ui.activeEpIdx = 0
                    ui.currentIdx++
                } else {
                    ui.showToast("已是已加载的最早投稿")
                }
            }
            UpBingeMode.OFF -> Unit
        }
    } else if (ui.currentIdx + 1 < ui.queue.size) {
        ui.activeEpIdx = 0
        ui.currentIdx++
    }
}

internal fun switchVideoByDirection(
    next: Boolean,
    ui: OndaPlayerUiState,
    settings: OndaSettings,
    fromUpSpace: Boolean
) {
    if (ui.curCard?.isLive == true) {
        if (next) {
            if (ui.currentIdx + 1 < ui.queue.size) {
                ui.activeEpIdx = 0
                ui.currentIdx++
            } else {
                ui.showToast("已是最后一台直播")
            }
        } else {
            if (ui.currentIdx > 0) {
                ui.activeEpIdx = 0
                ui.currentIdx--
            } else {
                ui.showToast("已是第一台直播")
            }
        }
        return
    }
    // Step through multi-part (分P) episodes of the current video first
    val pages = ui.detail?.pages.orEmpty()
    if (pages.size > 1) {
        if (next && ui.activeEpIdx + 1 < pages.size) {
            ui.activeEpIdx++
            val partTitle = pages[ui.activeEpIdx].partTitle.trim()
            val suffix = if (partTitle.isNotBlank()) " · ${partTitle.take(16)}" else ""
            ui.showToast("切换至 P${ui.activeEpIdx + 1}/${pages.size}$suffix")
            return
        } else if (!next && ui.activeEpIdx > 0) {
            ui.activeEpIdx--
            val partTitle = pages[ui.activeEpIdx].partTitle.trim()
            val suffix = if (partTitle.isNotBlank()) " · ${partTitle.take(16)}" else ""
            ui.showToast("切换至 P${ui.activeEpIdx + 1}/${pages.size}$suffix")
            return
        }
    }
    val moveForwardInQueue = if (fromUpSpace && settings.upBingeMode == UpBingeMode.ASCENDING) !next else next
    if (moveForwardInQueue) {
        if (ui.currentIdx + 1 < ui.queue.size) {
            ui.activeEpIdx = 0
            ui.currentIdx++
        } else {
            ui.showToast(if (fromUpSpace) "已是已加载的最早投稿" else "正在加载更多推荐...")
        }
    } else {
        if (ui.currentIdx > 0) {
            ui.activeEpIdx = 0
            ui.currentIdx--
        } else {
            ui.showToast(if (fromUpSpace && settings.upBingeMode == UpBingeMode.ASCENDING) "已是该 UP 主最新一条" else "已是第一条视频")
        }
    }
}

internal fun handleOndaPlayerKeyEvent(
    ev: ComposeKeyEvent,
    ui: OndaPlayerUiState,
    app: OndaApp,
    settings: OndaSettings,
    playerHost: OndaPlayerHost,
    playerState: OndaPlayerState,
    fromUpSpace: Boolean,
    scope: CoroutineScope
): Boolean {
    val code = ev.nativeKeyEvent.keyCode

    // Touch-nonce refresh so interacting with bottom bar or menu resets auto-hide timer
    if (ev.type == KeyEventType.KeyDown) {
        if (ui.pausedBarVisible && playerState.isPlaying) ui.pauseBarTouchNonce++
        if (ui.menuDrawerOpen) ui.menuTouchNonce++
    }

    // Strict single-layer BACK handling on KeyDown + focus restore (covers all 10 overlays)
    if (code == KeyEvent.KEYCODE_BACK && ev.type == KeyEventType.KeyDown) {
        when {
            ui.coinDialogOpen -> { ui.coinDialogOpen = false; return true }
            ui.favDialogOpen -> { ui.favDialogOpen = false; return true }
            ui.steinChoiceOverlayOpen -> {
                ui.steinChoiceOverlayOpen = false
                scope.launch { withFrameNanos { }; runCatching { ui.rootFocus.requestFocus() } }
                return true
            }
            ui.pagePickerOpen -> {
                ui.pagePickerOpen = false
                scope.launch { withFrameNanos { }; runCatching { ui.rootFocus.requestFocus() } }
                return true
            }
            ui.collectionSheetOpen -> {
                ui.collectionSheetOpen = false
                scope.launch { withFrameNanos { }; runCatching { ui.rootFocus.requestFocus() } }
                return true
            }
            ui.chapterSheetOpen -> {
                ui.chapterSheetOpen = false
                scope.launch { withFrameNanos { }; runCatching { ui.rootFocus.requestFocus() } }
                return true
            }
            ui.aiSummaryOpen -> {
                ui.aiSummaryOpen = false
                scope.launch { withFrameNanos { }; runCatching { ui.rootFocus.requestFocus() } }
                return true
            }
            ui.commentDrawerOpen -> return false // handled by OndaCommentDrawer itself
            ui.detailSheetOpen -> {
                ui.detailSheetOpen = false
                scope.launch { withFrameNanos { }; runCatching { ui.rootFocus.requestFocus() } }
                return true
            }
            ui.menuDrawerOpen -> return false // handled by OndaPlayerMenuOverlay for layered sub-panel dismiss
            ui.pausedBarVisible -> {
                ui.pausedBarVisible = false
                if (!playerState.isPlaying) playerHost.setPlaying(true)
                scope.launch { withFrameNanos { }; runCatching { ui.rootFocus.requestFocus() } }
                return true
            }
        }
    }

    // Standard Media Play/Pause key (Bluetooth remote / HDMI-CEC)
    if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0) {
        ui.cancelSeekPreview(playerHost)
        val playing = playerHost.togglePlayPause()
        ui.currentPosMs = playerHost.exoPlayer.currentPosition.coerceAtLeast(0L)
        ui.bufferedPosMs = playerHost.exoPlayer.bufferedPosition.coerceAtLeast(0L)
        ui.pausedBarVisible = !playing
        return true
    }

    // OK / ENTER: short press = pause/play (or restart on resume prompt); long press = triple-like charge
    if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
        if (ui.hasAnyOverlayOpen()) {
            if (ev.type == KeyEventType.KeyUp) ui.okDownOnRoot = false
            return false
        }
        if (ev.type == KeyEventType.KeyDown) {
            ui.cancelPendingUdTap()
            if (ev.nativeKeyEvent.repeatCount == 0) {
                ui.okDownOnRoot = true
                ui.okConsumedAsLongPress = false
                ui.okHoldJob?.cancel()
                ui.okHoldJob = scope.launch {
                    delay(260L)
                    ui.okConsumedAsLongPress = true
                    val cardSnap = ui.curCard
                    val bvid = cardSnap?.bvid
                    if (bvid.isNullOrBlank() || cardSnap.isPgc || cardSnap.isLive) {
                        ui.tripleChargeProgress = -1f
                        ui.showToast("当前内容暂不支持一键三连")
                        return@launch
                    }
                    val steps = 20
                    for (i in 1..steps) {
                        ui.tripleChargeProgress = i.toFloat() / steps.toFloat()
                        delay(45L)
                    }
                    if (ui.curCard?.bvid != bvid) {
                        ui.tripleChargeProgress = -1f
                        return@launch
                    }
                    ui.tripleBurst = true
                    ui.tripleChargeProgress = 1f
                    try {
                        app.apiClient.tripleVideo(bvid)
                            .onSuccess {
                                if (ui.curCard?.bvid == bvid) {
                                    ui.liked = true
                                    ui.coinCount = 2
                                    ui.favoured = true
                                }
                                ui.showToast(it)
                            }
                            .onFailure { ui.showToast(it.message ?: "一键三连失败") }
                        delay(950L)
                    } finally {
                        ui.tripleBurst = false
                        ui.tripleChargeProgress = -1f
                    }
                }
            }
            return true
        } else if (ev.type == KeyEventType.KeyUp) {
            if (!ui.okDownOnRoot) return false
            ui.okDownOnRoot = false
            if (!ui.tripleBurst) {
                ui.okHoldJob?.cancel()
                ui.okHoldJob = null
                if (ui.tripleChargeProgress >= 0f) {
                    ui.tripleChargeProgress = -1f
                    ui.showToast("松手已取消一键三连")
                } else if (!ui.okConsumedAsLongPress) {
                    if (ui.restartPromptVisible) {
                        ui.restartPromptJob?.cancel()
                        ui.restartPromptVisible = false
                        playerHost.seekTo(0L)
                        ui.currentPosMs = 0L
                        if (!playerState.isPlaying) playerHost.setPlaying(true)
                        ui.showToast("已从头开始播放")
                    } else {
                        val playing = playerHost.togglePlayPause()
                        ui.currentPosMs = playerHost.exoPlayer.currentPosition.coerceAtLeast(0L)
                        ui.bufferedPosMs = playerHost.exoPlayer.bufferedPosition.coerceAtLeast(0L)
                        ui.pausedBarVisible = !playing
                    }
                }
            }
            return true
        }
    }

    // Dedicated Channel / Media Next-Previous keys (zero mis-trigger)
    if (code == KeyEvent.KEYCODE_CHANNEL_DOWN || code == KeyEvent.KEYCODE_MEDIA_NEXT ||
        code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS
    ) {
        if (ui.hasAnyOverlayOpen()) {
            ui.cancelPendingUdTap()
            return false
        }
        if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0) {
            ui.cancelPendingUdTap()
            ui.cancelSeekPreview(playerHost)
            val next = (code == KeyEvent.KEYCODE_CHANNEL_DOWN || code == KeyEvent.KEYCODE_MEDIA_NEXT)
            switchVideoByDirection(next = next, ui = ui, settings = settings, fromUpSpace = fromUpSpace)
        }
        return true
    }

    // Scheme 1A + Long-Press (480ms): Full-screen UP / DOWN
    // Short tap opens overlays immediately on KeyUp (0ms delay); long press switches prev/next video cleanly.
    if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
        if (ui.hasAnyOverlayOpen()) {
            ui.cancelPendingUdTap()
            return false
        }
        val isLive = ui.curCard?.isLive == true
        if (isLive) {
            if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0) {
                ui.cancelPendingUdTap()
                switchVideoByDirection(
                    next = (code == KeyEvent.KEYCODE_DPAD_DOWN),
                    ui = ui,
                    settings = settings,
                    fromUpSpace = fromUpSpace
                )
            }
            return true
        }
        if (ev.type == KeyEventType.KeyDown) {
            if (ev.nativeKeyEvent.repeatCount == 0) {
                ui.cancelPendingUdTap()
                ui.udDownKeyCode = code
                ui.udConsumedAsLongPress = false
                ui.udHoldJob = scope.launch {
                    delay(480L)
                    ui.udConsumedAsLongPress = true
                    ui.udDownKeyCode = 0
                    ui.udHoldJob = null
                    if (ui.hasAnyOverlayOpen() || ui.curCard?.isLive == true) return@launch
                    ui.cancelSeekPreview(playerHost)
                    switchVideoByDirection(
                        next = (code == KeyEvent.KEYCODE_DPAD_DOWN),
                        ui = ui,
                        settings = settings,
                        fromUpSpace = fromUpSpace
                    )
                }
            }
            return true
        } else if (ev.type == KeyEventType.KeyUp) {
            if (ui.udDownKeyCode != code) return false
            val consumed = ui.udConsumedAsLongPress
            ui.cancelPendingUdTap()
            if (!consumed && !ui.hasAnyOverlayOpen()) {
                ui.cancelSeekPreview(playerHost)
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    ui.currentPosMs = playerHost.exoPlayer.currentPosition.coerceAtLeast(0L)
                    ui.bufferedPosMs = playerHost.exoPlayer.bufferedPosition.coerceAtLeast(0L)
                    ui.pauseBarTouchNonce++
                    ui.pausedBarVisible = true
                } else {
                    ui.commentDrawerOpen = true
                }
            }
            return true
        }
        return true
    }

    // MENU key -> toggle bottom-docked settings dock (mutually exclusive with all other overlays)
    if (code == KeyEvent.KEYCODE_MENU && ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0) {
        ui.cancelPendingUdTap()
        ui.cancelSeekPreview(playerHost)
        val opening = !ui.menuDrawerOpen
        ui.menuDrawerOpen = opening
        if (opening) {
            ui.pausedBarVisible = false
            ui.detailSheetOpen = false
            ui.commentDrawerOpen = false
            ui.pagePickerOpen = false
            ui.collectionSheetOpen = false
            ui.chapterSheetOpen = false
            ui.aiSummaryOpen = false
            ui.coinDialogOpen = false
            ui.favDialogOpen = false
            ui.steinChoiceOverlayOpen = false
        } else {
            scope.launch { withFrameNanos { }; runCatching { ui.rootFocus.requestFocus() } }
        }
        return true
    }

    // Adaptive Linear Seek Engine on LEFT / RIGHT (full-screen non-live only)
    if (code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_LEFT) {
        if (ui.hasAnyOverlayOpen()) return false
        if (ui.curCard?.isLive == true) return false
        val forward = (code == KeyEvent.KEYCODE_DPAD_RIGHT)
        return when (ev.type) {
            KeyEventType.KeyDown -> {
                ui.cancelPendingUdTap()
                if (ev.nativeKeyEvent.repeatCount == 0) {
                    ui.onSeekKeyDown(forward, playerHost)
                }
                true
            }
            KeyEventType.KeyUp -> {
                ui.onSeekKeyUp(forward, playerHost)
                true
            }
            else -> false
        }
    }

    return false
}
