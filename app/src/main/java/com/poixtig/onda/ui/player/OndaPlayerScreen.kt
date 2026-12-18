package com.poixtig.onda.ui.player
import com.poixtig.onda.data.api.*

import android.graphics.Bitmap
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.poixtig.onda.OndaApp
import com.poixtig.onda.data.api.BiliPlayerExtras
import com.poixtig.onda.data.api.BiliVideoCard
import com.poixtig.onda.data.prefs.AspectMode
import com.poixtig.onda.data.prefs.UpBingeMode
import com.poixtig.onda.player.BiliDanmakuRepo
import com.poixtig.onda.player.BiliLiveDanmakuClient
import com.poixtig.onda.player.BiliWebMaskRepo
import com.poixtig.onda.player.BiliWebMaskSession
import com.poixtig.onda.player.OndaCdnHealthTracker
import com.poixtig.onda.player.OndaDanmakuView
import com.poixtig.onda.player.OndaPlayerHost
import com.poixtig.onda.ui.components.OndaSeekCenterBadge
import com.poixtig.onda.ui.components.OndaTripleChargeOverlay
import com.poixtig.onda.ui.components.OndaPlayerBufferLoader
import com.poixtig.onda.ui.components.formatPubDate
import com.poixtig.onda.ui.theme.LocalOndaPalette
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaPlayerScreen(
    app: OndaApp,
    initialQueue: List<BiliVideoCard>,
    initialIndex: Int,
    fromUpSpace: Boolean = false,
    isBackgrounded: Boolean = false,
    onOpenUpSpace: (Long, String, String) -> Unit,
    onExit: (OndaExitTarget) -> Unit
) {
    val ctx = LocalContext.current
    val p = LocalOndaPalette.current
    val scope = rememberCoroutineScope()
    val settings by app.preferences.settings.collectAsState()

    val ui = remember { OndaPlayerUiState(initialQueue, initialIndex, scope) }

    val liveDanmakuEnabledRef = remember { arrayOf(true, true) } // [0]=enabled, [1]=waterfall
    liveDanmakuEnabledRef[0] = settings.danmakuEnabled
    liveDanmakuEnabledRef[1] = settings.liveDanmakuWaterfall
    val liveDanmakuClient = remember {
        BiliLiveDanmakuClient(
            httpClient = app.httpClient,
            scope = scope,
            cookieProvider = { app.preferences.settings.value.buildCookieHeader() },
            uidProvider = { app.preferences.settings.value.dedeUserId.toLongOrNull() ?: 0L },
            buvidProvider = { app.preferences.settings.value.buvid3 },
            onMessage = { msg ->
                if (!liveDanmakuEnabledRef[0]) return@BiliLiveDanmakuClient
                if (liveDanmakuEnabledRef[1]) {
                    scope.launch { ui.liveDanmakuList = (ui.liveDanmakuList + msg).takeLast(6) }
                } else {
                    scope.launch { ui.danmakuViewRef?.enqueueLiveText(msg.text, msg.colorRgb) }
                }
            }
        )
    }
    DisposableEffect(Unit) { onDispose { liveDanmakuClient.stop() } }

    val hostRef = remember { arrayOfNulls<OndaPlayerHost>(1) }
    val playerHost = remember {
        OndaPlayerHost(
            context = ctx,
            httpClient = app.mediaHttpClient,
            onVideoEnded = {
                val edge = ui.steinEdgeInfo
                if (ui.isInteractiveVideo && edge != null && !edge.isLeaf && edge.choices.isNotEmpty()) {
                    ui.steinCountdownSec = 8
                    ui.steinChoiceOverlayOpen = true
                    return@OndaPlayerHost
                }
                val finishedAid = ui.detail?.aid ?: ui.curCard?.aid ?: 0L
                val finishedCid = ui.activeCid.takeIf { it > 0L } ?: ui.detail?.cid ?: 0L
                if (finishedAid > 0L && finishedCid > 0L && ui.curCard?.isLive != true) {
                    scope.launch { app.apiClient.reportHeartbeat(finishedAid, finishedCid, -1L) }
                }
                val stNow = app.preferences.settings.value
                if (stNow.sleepTimerMinutes == -1) {
                    app.preferences.update { it.copy(sleepTimerMinutes = 0) }
                    ui.showToast("已播完本集，自动停止连播")
                } else {
                    advanceOnVideoEnded(ui = ui, settings = stNow, fromUpSpace = fromUpSpace)
                }
            },
            onErrorFallback = errCb@{ err ->
                val host = hostRef[0]
                if (host == null || !host.isAppForeground || isBackgrounded) return@errCb
                val curOpt = ui.curStream
                val isDecodeErr = OndaCdnHealthTracker.isDecodeError(err)
                val isExpiredHttp = !isDecodeErr && OndaCdnHealthTracker.isExpiredHttpError(err)
                val maxBackupErr = if (curOpt != null) (OndaCdnHealthTracker.distinctHostCount(listOf(curOpt.videoUrl) + curOpt.backupVideoUrls) - 1).coerceIn(0, 2) else 0
                val canTryBackupCdn = curOpt != null && ui.activeBackupIdx < maxBackupErr
                val cCardRefresh = ui.curCard
                if (isExpiredHttp && !ui.triedStreamRefresh && cCardRefresh != null && cCardRefresh.bvid.isNotBlank() && !cCardRefresh.isLive) {
                    ui.triedStreamRefresh = true
                    val resumeAt = host.exoPlayer.currentPosition.coerceAtLeast(0L)
                    val targetCid = ui.detail?.pages?.getOrNull(ui.activeEpIdx)?.cid ?: ui.detail?.cid ?: cCardRefresh.cid
                    if (targetCid > 0L) {
                        ui.showToast("播放链接已过期，正在无感刷新...")
                        val reqBvid = cCardRefresh.bvid
                        scope.launch {
                            val fresh = if (cCardRefresh.isPgc && cCardRefresh.epId > 0L) {
                                app.apiClient.fetchPgcPlayBundle(cCardRefresh.epId, targetCid, settings.qualityPref, settings.effectiveCodecPref)
                            } else {
                                app.apiClient.fetchPlayBundle(reqBvid, targetCid, settings.qualityPref, settings.effectiveCodecPref, fetchResume = false)
                            }.getOrNull()
                            val curCid = ui.detail?.pages?.getOrNull(ui.activeEpIdx)?.cid ?: ui.detail?.cid ?: ui.curCard?.cid
                            if (ui.curCard?.bvid != reqBvid || curCid != targetCid || !host.isAppForeground || isBackgrounded) return@launch
                            if (fresh != null && fresh.streams.isNotEmpty()) {
                                ui.streams = fresh.streams
                                val nextIdx = host.pickBestStreamIndex(fresh.streams, settings.qualityPref)
                                ui.activeStreamIdx = nextIdx
                                ui.activeBackupIdx = 0
                                host.playStream(fresh.streams[nextIdx], resumeAt, settings.playbackSpeed, 0, useAltCodec = ui.triedAltCodec, forceStandardAudio = ui.triedAacAudioFallback)
                            } else if (curOpt != null && ui.activeBackupIdx < maxBackupErr) {
                                ui.activeBackupIdx++
                                host.playStream(curOpt, resumeAt, settings.playbackSpeed, ui.activeBackupIdx, useAltCodec = ui.triedAltCodec, forceStandardAudio = ui.triedAacAudioFallback)
                            }
                        }
                        return@errCb
                    }
                }
                if (!isDecodeErr && canTryBackupCdn && curOpt != null) {
                    ui.activeBackupIdx++
                    ui.showToast("切换健康备用线路重试中...")
                    if (ui.curCard?.isLive == true) host.playLiveStream(curOpt, ui.activeBackupIdx)
                    else host.playStream(curOpt, host.exoPlayer.currentPosition, settings.playbackSpeed, ui.activeBackupIdx, useAltCodec = ui.triedAltCodec, forceStandardAudio = ui.triedAacAudioFallback)
                } else if (curOpt != null && !ui.triedAltCodec && curOpt.altVideoUrl.isNotBlank()) {
                    ui.triedAltCodec = true
                    ui.activeBackupIdx = 0
                    ui.showToast("自动切换同画质兼容编码重试中...")
                    host.playStream(curOpt, host.exoPlayer.currentPosition, settings.playbackSpeed, 0, useAltCodec = true)
                } else if (curOpt != null && !ui.triedAacAudioFallback && ui.curCard?.isLive != true && curOpt.backupAudioUrls.isNotEmpty()) {
                    ui.triedAacAudioFallback = true
                    ui.showToast("切换标准 AAC 音轨保画质重试中...")
                    host.playStream(curOpt, host.exoPlayer.currentPosition, settings.playbackSpeed, 0, useAltCodec = ui.triedAltCodec, forceStandardAudio = true)
                } else if (canTryBackupCdn && curOpt != null) {
                    ui.activeBackupIdx++
                    ui.showToast("切换备用线路重试中...")
                    if (ui.curCard?.isLive == true) host.playLiveStream(curOpt, ui.activeBackupIdx)
                    else host.playStream(curOpt, host.exoPlayer.currentPosition, settings.playbackSpeed, ui.activeBackupIdx, useAltCodec = false, forceStandardAudio = ui.triedAacAudioFallback)
                } else if (ui.streams.indices.any { it > ui.activeStreamIdx && !ui.streams[it].isLocked }) {
                    val nextPlayable = ui.streams.indices.first { it > ui.activeStreamIdx && !ui.streams[it].isLocked }
                    ui.activeBackupIdx = 0
                    ui.triedAltCodec = false
                    ui.triedAacAudioFallback = false
                    ui.activeStreamIdx = nextPlayable
                    ui.showToast("自动降级至 ${ui.streams[ui.activeStreamIdx].displayLabel}")
                    if (ui.curCard?.isLive == true) host.playLiveStream(ui.streams[ui.activeStreamIdx], 0)
                    else host.playStream(ui.streams[ui.activeStreamIdx], host.exoPlayer.currentPosition, settings.playbackSpeed, 0, useAltCodec = false)
                } else if (!ui.triedDurlFallback) {
                    ui.triedDurlFallback = true
                    val cCard = ui.curCard
                    val cid = ui.detail?.pages?.getOrNull(ui.activeEpIdx)?.cid ?: ui.detail?.cid ?: cCard?.cid ?: 0L
                    if (cCard != null && cid > 0L) {
                        val reqBvid = cCard.bvid
                        scope.launch {
                            val durl = app.apiClient.fetchPlayDurlFallback(reqBvid, cid)
                            val curCid = ui.detail?.pages?.getOrNull(ui.activeEpIdx)?.cid ?: ui.detail?.cid ?: ui.curCard?.cid
                            if (ui.curCard?.bvid != reqBvid || curCid != cid || !host.isAppForeground || isBackgrounded) return@launch
                            if (durl != null) {
                                ui.showToast("已切换至兼容 MP4 线路")
                                host.playStream(durl, host.exoPlayer.currentPosition, settings.playbackSpeed, 0)
                            } else {
                                ui.showToast("播放失败，可按菜单键切换编码")
                            }
                        }
                    }
                } else {
                    ui.showToast("播放失败：$err")
                }
            }
        ).also { hostRef[0] = it }
    }
    val playerState by playerHost.state.collectAsState()

    // Sleep timer
    LaunchedEffect(settings.sleepTimerMinutes) {
        val mins = settings.sleepTimerMinutes
        if (mins > 0) {
            delay(mins * 60_000L)
            playerHost.setPlaying(false)
            app.preferences.update { it.copy(sleepTimerMinutes = 0) }
            ui.showToast("定时休眠时间到，已自动暂停")
        }
    }

    // Scheme 1A: bottom control bar auto-hides after 5s when video is playing
    LaunchedEffect(ui.pausedBarVisible, playerState.isPlaying, ui.pauseBarTouchNonce) {
        if (ui.pausedBarVisible && playerState.isPlaying) {
            delay(5_000L)
            if (ui.pausedBarVisible && playerState.isPlaying) {
                ui.pausedBarVisible = false
                runCatching { ui.rootFocus.requestFocus() }
            }
        }
    }

    // Activity lifecycle pause/resume
    var wasPlayingBeforeBg by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    var wasPlayingBeforeStop by remember { mutableStateOf(false) }
    var savedResumePosMs by remember { mutableLongStateOf(0L) }
    var bgStoppedAtMs by remember { mutableLongStateOf(0L) }
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP -> {
                    if (playerHost.isAppForeground) {
                        wasPlayingBeforeStop = playerHost.exoPlayer.playWhenReady || playerHost.state.value.isPlaying
                        val pos = runCatching { playerHost.exoPlayer.currentPosition }.getOrDefault(0L)
                        if (pos > 0L) savedResumePosMs = pos
                        bgStoppedAtMs = System.currentTimeMillis()
                    }
                    ui.cancelSeekPreview(playerHost)
                    playerHost.pauseForBackground()
                    runCatching { playerHost.exoPlayer.stop() }
                    liveDanmakuClient.stop()
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (!isBackgrounded) {
                        playerHost.resumeForeground()
                        val cNow = ui.curCard
                        val curOpt = ui.curStream
                        val shouldAutoPlay = wasPlayingBeforeStop && !ui.pausedBarVisible
                        wasPlayingBeforeStop = false
                        val awayMs = if (bgStoppedAtMs > 0L) System.currentTimeMillis() - bgStoppedAtMs else 0L
                        bgStoppedAtMs = 0L
                        val needsRecover = playerHost.exoPlayer.playbackState == Player.STATE_IDLE || playerHost.exoPlayer.playerError != null
                        if (cNow?.isLive == true && cNow.liveRoomId > 0L) {
                            liveDanmakuClient.start(cNow.liveRoomId)
                            if (curOpt != null && (needsRecover || shouldAutoPlay)) {
                                playerHost.playLiveStream(curOpt, ui.activeBackupIdx)
                            }
                        } else if (curOpt != null && !curOpt.isLocked && needsRecover) {
                            if (awayMs > 40 * 60_000L && cNow != null && cNow.bvid.isNotBlank()) {
                                scope.launch {
                                    val targetCid = ui.detail?.pages?.getOrNull(ui.activeEpIdx)?.cid ?: ui.detail?.cid ?: cNow.cid
                                    val fresh = if (cNow.isPgc && cNow.epId > 0L) {
                                        app.apiClient.fetchPgcPlayBundle(cNow.epId, targetCid, settings.qualityPref, settings.effectiveCodecPref)
                                    } else {
                                        app.apiClient.fetchPlayBundle(cNow.bvid, targetCid, settings.qualityPref, settings.effectiveCodecPref)
                                    }.getOrNull()
                                    if (fresh != null && fresh.streams.isNotEmpty() && playerHost.isAppForeground) {
                                        ui.streams = fresh.streams
                                        val nextIdx = playerHost.pickBestStreamIndex(fresh.streams, settings.qualityPref)
                                        ui.activeStreamIdx = nextIdx
                                        playerHost.playStream(fresh.streams[nextIdx], savedResumePosMs, settings.playbackSpeed, 0, autoPlay = shouldAutoPlay)
                                    } else if (playerHost.isAppForeground) {
                                        playerHost.playStream(curOpt, savedResumePosMs, settings.playbackSpeed, ui.activeBackupIdx, useAltCodec = ui.triedAltCodec, forceStandardAudio = ui.triedAacAudioFallback, autoPlay = shouldAutoPlay)
                                    }
                                }
                            } else {
                                playerHost.playStream(curOpt, savedResumePosMs, settings.playbackSpeed, ui.activeBackupIdx, useAltCodec = ui.triedAltCodec, forceStandardAudio = ui.triedAacAudioFallback, autoPlay = shouldAutoPlay)
                            }
                        } else if (shouldAutoPlay) {
                            playerHost.setPlaying(true)
                        }
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // First-Frame (3.2s fast-switch / 5.5s hard cap) + Mid-Playback (4.5s) Stall Watchdog
    LaunchedEffect(ui.currentIdx, ui.activeEpIdx, ui.activeStreamIdx, ui.activeBackupIdx, ui.triedAltCodec, playerState.isBuffering, playerState.firstFrameRendered, isBackgrounded) {
        val curOpt = ui.curStream
        val cNow = ui.curCard
        if (isBackgrounded || !playerHost.isAppForeground || curOpt == null || curOpt.isLocked) return@LaunchedEffect
        if (!playerState.isBuffering || !playerHost.exoPlayer.playWhenReady) return@LaunchedEffect

        val maxBackup = (OndaCdnHealthTracker.distinctHostCount(listOf(curOpt.videoUrl) + curOpt.backupVideoUrls) - 1).coerceIn(0, 2)
        if (!playerState.firstFrameRendered) {
            delay(3_200L)
            if (!playerHost.isAppForeground || isBackgrounded) return@LaunchedEffect
            if (playerHost.state.value.isBuffering && !playerHost.state.value.firstFrameRendered && playerHost.exoPlayer.playWhenReady) {
                val bufferedAhead = (playerHost.exoPlayer.bufferedPosition - playerHost.exoPlayer.currentPosition).coerceAtLeast(0L)
                if (bufferedAhead >= 1_200L) {
                    delay(2_300L)
                }
                if (playerHost.isAppForeground && !isBackgrounded && playerHost.state.value.isBuffering && !playerHost.state.value.firstFrameRendered && playerHost.exoPlayer.playWhenReady) {
                    playerHost.markCurrentHostStalled()
                    if (ui.activeBackupIdx < maxBackup) {
                        ui.activeBackupIdx++
                        ui.showToast("当前线路较慢，自动切换备用线路...")
                        if (cNow?.isLive == true) playerHost.playLiveStream(curOpt, ui.activeBackupIdx)
                        else playerHost.playStream(curOpt, playerHost.exoPlayer.currentPosition.coerceAtLeast(savedResumePosMs), settings.playbackSpeed, ui.activeBackupIdx, useAltCodec = ui.triedAltCodec, forceStandardAudio = ui.triedAacAudioFallback)
                    } else if (!ui.triedAltCodec && curOpt.altVideoUrl.isNotBlank() && cNow?.isLive != true) {
                        ui.triedAltCodec = true
                        ui.activeBackupIdx = 0
                        ui.showToast("当前线路缓慢，自动切换兼容编码...")
                        playerHost.playStream(curOpt, playerHost.exoPlayer.currentPosition.coerceAtLeast(savedResumePosMs), settings.playbackSpeed, 0, useAltCodec = true, forceStandardAudio = ui.triedAacAudioFallback)
                    }
                }
            }
        } else {
            delay(4_500L)
            if (playerHost.isAppForeground && !isBackgrounded && playerHost.state.value.isBuffering && playerHost.state.value.firstFrameRendered && playerHost.exoPlayer.playWhenReady) {
                val ahead = (playerHost.exoPlayer.bufferedPosition - playerHost.exoPlayer.currentPosition).coerceAtLeast(0L)
                if (ahead >= 2_500L && cNow?.isLive != true) {
                    val nudgePos = playerHost.exoPlayer.currentPosition + 50L
                    com.poixtig.onda.diag.OndaDiagnostics.log("Player", "Buffer livelock nudge ahead=${ahead}ms pos=$nudgePos")
                    playerHost.seekTo(nudgePos)
                    delay(1_200L)
                    if (!playerHost.state.value.isBuffering || !playerHost.isAppForeground || isBackgrounded) return@LaunchedEffect
                }
                playerHost.markCurrentHostStalled()
                if (ui.activeBackupIdx < maxBackup) {
                    ui.activeBackupIdx++
                    ui.showToast("当前节点卡顿，自动切换流畅线路...")
                    if (cNow?.isLive == true) playerHost.playLiveStream(curOpt, ui.activeBackupIdx)
                    else playerHost.playStream(curOpt, playerHost.exoPlayer.currentPosition.coerceAtLeast(0L), settings.playbackSpeed, ui.activeBackupIdx, useAltCodec = ui.triedAltCodec, forceStandardAudio = ui.triedAacAudioFallback)
                } else if (!ui.triedAltCodec && curOpt.altVideoUrl.isNotBlank() && cNow?.isLive != true) {
                    ui.triedAltCodec = true
                    ui.activeBackupIdx = 0
                    ui.showToast("当前节点持续卡顿，自动切换兼容编码...")
                    playerHost.playStream(curOpt, playerHost.exoPlayer.currentPosition.coerceAtLeast(0L), settings.playbackSpeed, 0, useAltCodec = true, forceStandardAudio = ui.triedAacAudioFallback)
                }
            }
        }
    }

    // Keep screen on while playing
    DisposableEffect(playerState.isPlaying, isBackgrounded) {
        val win = (ctx as? android.app.Activity)?.window
        if (playerState.isPlaying && !isBackgrounded) {
            win?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            win?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose { win?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    LaunchedEffect(isBackgrounded) {
        if (isBackgrounded) {
            wasPlayingBeforeBg = playerHost.exoPlayer.playWhenReady
            val pos = runCatching { playerHost.exoPlayer.currentPosition }.getOrDefault(0L)
            if (pos > 0L) savedResumePosMs = pos
            playerHost.pauseForBackground()
            delay(2_500L)
            if (isBackgrounded) {
                runCatching { playerHost.exoPlayer.stop() }
                runCatching { playerHost.exoPlayer.clearVideoSurface() }
            }
        } else {
            playerHost.resumeForeground()
            val curOpt = ui.curStream
            val needsRecover = playerHost.exoPlayer.playbackState == Player.STATE_IDLE || playerHost.exoPlayer.playerError != null
            if (needsRecover && curOpt != null && !curOpt.isLocked) {
                if (ui.curCard?.isLive == true) {
                    playerHost.playLiveStream(curOpt, ui.activeBackupIdx)
                } else {
                    playerHost.playStream(curOpt, savedResumePosMs, settings.playbackSpeed, ui.activeBackupIdx, useAltCodec = ui.triedAltCodec, forceStandardAudio = ui.triedAacAudioFallback, autoPlay = wasPlayingBeforeBg)
                }
            } else if (wasPlayingBeforeBg) {
                playerHost.exoPlayer.playWhenReady = true
            }
            delay(50)
            if (ui.pausedBarVisible) runCatching { ui.pauseFirstFocus.requestFocus() }
            else runCatching { ui.rootFocus.requestFocus() }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            liveDanmakuClient.stop()
            ui.webMaskSession?.clear()
            ui.webMaskSession = null
            playerHost.releaseSafely()
        }
    }

    // Auto-append recommendations near end of queue
    var autoAppendPage by remember { mutableIntStateOf(2) }
    var autoAppending by remember { mutableStateOf(false) }
    LaunchedEffect(ui.currentIdx, ui.queue.size) {
        val c = ui.curCard
        if (!autoAppending && c != null && !c.isLive && !c.isPgc && ui.detail?.ugcSeasonEpisodes.isNullOrEmpty() && ui.queue.size - ui.currentIdx <= 3) {
            autoAppending = true
            app.apiClient.fetchRecommend(autoAppendPage++).onSuccess { more ->
                val seen = ui.queue.map { it.bvid }.toHashSet()
                val fresh = more.filter { it.bvid.isNotBlank() && seen.add(it.bvid) }
                if (fresh.isNotEmpty()) ui.queue = ui.queue + fresh
            }
            autoAppending = false
        }
    }

    var allowResumeForInitialAlign by remember { mutableStateOf(false) }

    // Load video detail + playurl + danmaku + related videos
    LaunchedEffect(ui.currentIdx, ui.activeEpIdx, settings.effectiveCodecPref) {
        val card = ui.curCard ?: return@LaunchedEffect
        savedResumePosMs = 0L
        ui.activeCid = 0L
        val reuseEp = if (ui.detail?.bvid == card.bvid) ui.detail?.pages?.getOrNull(ui.activeEpIdx) else null
        ui.loadingHint = if (reuseEp != null && (ui.detail?.pages?.size ?: 0) > 1) {
            val pt = reuseEp.partTitle.trim()
            if (pt.isNotBlank()) "正在加载 P${reuseEp.page}：${pt.take(16)}" else "正在加载 P${reuseEp.page}..."
        } else {
            "正在加载：${card.title.take(18)}"
        }
        ui.pausedBarVisible = false
        ui.detailSheetOpen = false; ui.collectionSheetOpen = false; ui.pagePickerOpen = false
        ui.cancelSeekPreview(playerHost)
        ui.relatedVideos = emptyList()
        ui.liked = false; ui.coinCount = 0; ui.favoured = false
        ui.disliked = card.bvid.isNotBlank() && (card.bvid in app.preferences.settings.value.dislikedBvids)

        liveDanmakuClient.stop()
        ui.liveDanmakuList = emptyList()
        if (card.isLive && card.liveRoomId > 0L) {
            liveDanmakuClient.start(card.liveRoomId)
            ui.detail = null
            val liveStreams = app.apiClient.fetchLivePlayBundle(card.liveRoomId, settings.qualityPref)
                .onFailure { ui.loadingHint = "直播加载失败：${it.message}"; ui.showToast("直播加载失败：${it.message}") }
                .getOrNull() ?: return@LaunchedEffect
            ui.streams = liveStreams
            ui.activeStreamIdx = 0
            ui.activeBackupIdx = 0
            ui.loadingHint = null
            playerHost.playLiveStream(liveStreams[0], 0)
            ui.showTitleBanner = true
            scope.launch { delay(3_000L); ui.showTitleBanner = false }
            return@LaunchedEffect
        }
        val reuseDetail = !card.isPgc && card.bvid.isNotBlank() && ui.detail?.bvid == card.bvid
        val canParallelPlay = !card.isPgc && !reuseDetail && card.cid > 0L && ui.activeEpIdx == 0 && card.bvid.isNotBlank()
        val d: BiliVideoDetail?
        val preBundleResult: Result<BiliPlayBundle>?
        if (reuseDetail) {
            d = ui.detail
            preBundleResult = null
        } else if (canParallelPlay) {
            val pair = coroutineScope {
                val dDef = async { app.apiClient.fetchVideoDetail(card.bvid).getOrNull() }
                val bDef = async {
                    app.apiClient.fetchPlayBundle(card.bvid, card.cid, settings.qualityPref, settings.effectiveCodecPref)
                }
                dDef.await() to bDef.await()
            }
            d = pair.first
            preBundleResult = pair.second
        } else {
            d = if (card.isPgc) null else app.apiClient.fetchVideoDetail(card.bvid).getOrNull()
            preBundleResult = null
        }
        ui.detail = d
        if (d != null && d.dimWidth > 0 && d.dimHeight > 0) {
            playerHost.setInitialHintRatio(d.dimWidth, d.dimHeight, d.dimRotate)
        }
        // When opening a multi-part video from History at a specific cid (e.g. P3), align activeEpIdx before playback
        if (!reuseDetail && d != null && d.pages.size > 1 && card.cid > 0L && ui.activeEpIdx == 0) {
            val matchedEpIdx = d.pages.indexOfFirst { it.cid == card.cid }
            if (matchedEpIdx > 0) {
                allowResumeForInitialAlign = true
                ui.activeEpIdx = matchedEpIdx
                return@LaunchedEffect
            }
        }
        val shouldFetchResume = !reuseDetail || allowResumeForInitialAlign
        allowResumeForInitialAlign = false
        val targetCid = d?.pages?.getOrNull(ui.activeEpIdx)?.cid ?: d?.cid ?: card.cid
        if (targetCid <= 0L && !card.isPgc) {
            ui.loadingHint = "未获取到视频分P信息"
            return@LaunchedEffect
        }
        val bundle = when {
            preBundleResult != null && targetCid == card.cid -> preBundleResult
            card.isPgc && card.epId > 0L -> app.apiClient.fetchPgcPlayBundle(card.epId, targetCid, settings.qualityPref, settings.effectiveCodecPref)
            else -> app.apiClient.fetchPlayBundle(card.bvid, targetCid, settings.qualityPref, settings.effectiveCodecPref, fetchResume = shouldFetchResume)
        }
            .onFailure { ui.loadingHint = "解析失败：${it.message}"; ui.showToast("解析失败：${it.message}") }
            .getOrNull() ?: return@LaunchedEffect

        ui.streams = bundle.streams
        ui.opStartMs = bundle.opStartMs
        ui.opEndMs = bundle.opEndMs
        ui.edStartMs = bundle.edStartMs
        ui.skippedOpThisEp = false
        ui.skippedEdThisEp = false
        val pickedIdx = playerHost.pickBestStreamIndex(bundle.streams, settings.qualityPref)
        ui.activeStreamIdx = pickedIdx
        ui.activeBackupIdx = 0
        ui.triedAltCodec = false
        ui.triedDurlFallback = false
        ui.triedStreamRefresh = false
        ui.restartPromptJob?.cancel()
        ui.restartPromptVisible = false
        val epDurSec = d?.pages?.getOrNull(ui.activeEpIdx)?.durationSec?.takeIf { it > 0L } ?: card.durationSec
        val estDurMs = epDurSec * 1000L
        val effectiveResumeMs = if (shouldFetchResume) bundle.resumeMs else 0L
        val nearEnd = estDurMs > 25_000L && (effectiveResumeMs >= estDurMs - 20_000L || effectiveResumeMs.toFloat() / estDurMs.toFloat() >= 0.92f)
        val startMs = when {
            effectiveResumeMs <= 3_000L -> 0L
            nearEnd -> {
                ui.showToast("上次已接近播完，已从头播放")
                0L
            }
            else -> {
                ui.restartPromptFromMs = effectiveResumeMs
                ui.restartPromptVisible = true
                ui.restartPromptJob = scope.launch {
                    delay(5_000L)
                    ui.restartPromptVisible = false
                }
                effectiveResumeMs
            }
        }
        ui.loadingHint = null
        playerHost.playStream(bundle.streams[pickedIdx], startMs, settings.playbackSpeed)
        ui.showTitleBanner = true
        scope.launch { delay(2_800L); ui.showTitleBanner = false }

        ui.activeCid = targetCid
        ui.loadedDmSegs.clear()
        ui.inFlightDmSegs.clear()
        ui.commentPageCache.clear()
        ui.videoshotInfo = null
        ui.webMaskSession?.clear()
        ui.webMaskSession = null
        ui.hasWebMask = false
        ui.danmakuViewRef?.setMaskSession(null)
        ui.triedAacAudioFallback = false
        ui.chapters = emptyList()
        ui.chapterSheetOpen = false
        ui.subtitleTracks = emptyList()
        ui.activeSubtitleIdx = 0
        ui.subtitleCues = emptyList()
        ui.subtitleTrackLabel = ""
        ui.activeSubtitleText = null
        ui.onlineTotal = ""
        ui.sponsorSegments = emptyList()
        ui.skippedSponsorStarts.clear()
        ui.aiSummary = null
        ui.aiSummaryCid = 0L
        ui.aiSummaryOpen = false
        ui.isInteractiveVideo = (d?.isInteractive == true)
        ui.steinGraphVersion = 0L
        ui.steinEdgeInfo = null
        ui.steinChoiceOverlayOpen = false
        ui.steinSwitching = false

        // Wait for first frame (with bounded fallback) before launching non-critical network requests
        suspend fun awaitFirstFrame(timeoutMs: Long = 1_400L) {
            if (!playerHost.state.value.firstFrameRendered) {
                withTimeoutOrNull(timeoutMs) {
                    playerHost.state.first { it.firstFrameRendered }
                }
            }
        }

        if (!card.isLive) {
            liveDanmakuClient.stop()
            val eBvid = d?.bvid?.ifBlank { card.bvid } ?: card.bvid
            val eAid = d?.aid ?: card.aid
            scope.launch {
                awaitFirstFrame(1_200L)
                if (ui.activeCid != targetCid) return@launch
                val liveSet = app.preferences.settings.value
                val ck = liveSet.buildCookieHeader()
                val meta = BiliPlayerExtras.fetchPlayerV2Meta(app.httpClient, eBvid, eAid, targetCid, ck)
                if (ui.activeCid == targetCid) {
                    ui.chapters = meta.chapters
                    ui.subtitleTracks = meta.subtitles
                    ui.activeSubtitleIdx = 0
                    val firstSub = meta.subtitles.firstOrNull()
                    if (firstSub != null) {
                        ui.subtitleTrackLabel = firstSub.lanDoc
                        if (app.preferences.settings.value.subtitleEnabled) {
                            val cues = BiliPlayerExtras.fetchSubtitleCues(app.httpClient, firstSub.url)
                            if (ui.activeCid == targetCid) ui.subtitleCues = cues
                        }
                    }
                    if (meta.graphVersion > 0L) {
                        ui.isInteractiveVideo = true
                        ui.steinGraphVersion = meta.graphVersion
                        val edge = BiliPlayerExtras.fetchSteinEdgeInfo(app.httpClient, eBvid, meta.graphVersion, 0L, ck)
                        if (ui.activeCid == targetCid && edge != null) {
                            ui.steinEdgeInfo = edge
                        }
                    }
                }
            }
            scope.launch {
                awaitFirstFrame(1_500L)
                delay(150L)
                if (ui.activeCid != targetCid) return@launch
                val ck = app.preferences.settings.value.buildCookieHeader()
                val ot = BiliPlayerExtras.fetchOnlineTotal(app.httpClient, eBvid, targetCid, ck)
                if (ui.activeCid == targetCid && ot.isNotBlank()) ui.onlineTotal = ot
            }
            if (!card.isPgc && eBvid.isNotBlank()) {
                if (app.preferences.settings.value.sponsorBlockEnabled) {
                    scope.launch {
                        awaitFirstFrame(1_400L)
                        if (ui.activeCid != targetCid) return@launch
                        val segs = BiliPlayerExtras.fetchSponsorSegments(app.httpClient, eBvid)
                        if (ui.activeCid == targetCid) ui.sponsorSegments = segs
                    }
                }
                scope.launch {
                    awaitFirstFrame(1_600L)
                    delay(250L)
                    if (ui.activeCid != targetCid) return@launch
                    val ck = app.preferences.settings.value.buildCookieHeader()
                    val vs = BiliPlayerExtras.fetchVideoshot(app.httpClient, eBvid, targetCid, ck)
                    if (ui.activeCid == targetCid) ui.videoshotInfo = vs
                }
            }
        }

        val maskAid = d?.aid ?: card.aid
        val maskBvid = d?.bvid?.ifBlank { card.bvid } ?: card.bvid
        val isVerticalVideo = d != null && d.dimWidth > 0 && d.dimHeight > d.dimWidth
        if (!isVerticalVideo && (maskAid > 0L || maskBvid.isNotBlank()) && targetCid > 0L &&
            settings.danmakuEnabled && settings.danmakuAntiBlock
        ) {
            scope.launch {
                awaitFirstFrame(1_400L)
                delay(150L)
                if (ui.activeCid != targetCid) return@launch
                val ck = app.preferences.settings.value.buildCookieHeader()
                val mUrl = BiliWebMaskRepo.fetchMaskUrl(app.httpClient, maskAid, targetCid, ck, maskBvid)
                if (!mUrl.isNullOrBlank() && ui.activeCid == targetCid) {
                    val sess = BiliWebMaskSession(app.httpClient, mUrl)
                    if (sess.initIndex() && ui.activeCid == targetCid) {
                        sess.ensureSegmentFor(startMs)
                        ui.webMaskSession = sess
                        ui.hasWebMask = true
                        ui.danmakuViewRef?.setMaskSession(sess)
                    }
                }
            }
        }

        val initSeg = ((startMs / 360_000L).toInt() + 1).coerceAtLeast(1)
        if (settings.danmakuEnabled && ui.inFlightDmSegs.add(initSeg)) {
            scope.launch {
                try {
                    awaitFirstFrame(750L)
                    if (ui.activeCid != targetCid) return@launch
                    val liveSet = app.preferences.settings.value
                    val ck = liveSet.buildCookieHeader()
                    val segA = BiliDanmakuRepo.fetchSegment(app.httpClient, targetCid, initSeg, ck)
                    if (ui.activeCid == targetCid) {
                        ui.loadedDmSegs.add(initSeg)
                        val fA = BiliDanmakuRepo.applyFilters(segA, liveSet.danmakuDedupMerge, liveSet.danmakuBlockColor, liveSet.danmakuAiLevel)
                        ui.danmakuViewRef?.setTimeline(fA, startMs)
                    }
                } finally {
                    ui.inFlightDmSegs.remove(initSeg)
                }
            }
        }
        scope.launch {
            awaitFirstFrame(1_500L)
            delay(200L)
            if (ui.activeCid != targetCid) return@launch
            ui.relatedVideos = app.apiClient.fetchRelatedVideos(card.bvid).getOrDefault(emptyList())
        }
        if (!card.isPgc && card.bvid.isNotBlank()) {
            scope.launch {
                awaitFirstFrame(1_500L)
                delay(200L)
                if (ui.activeCid != targetCid) return@launch
                val rel = app.apiClient.fetchVideoRelation(card.bvid, d?.aid ?: card.aid)
                if (ui.activeCid == targetCid) {
                    ui.liked = rel.liked
                    ui.coinCount = rel.coinCount
                    ui.favoured = rel.favoured
                }
            }
            val prewarmAid = d?.aid ?: card.aid
            if (prewarmAid > 0L) {
                scope.launch {
                    awaitFirstFrame(1_600L)
                    delay(600L)
                    if (ui.activeCid != targetCid) return@launch
                    val cacheKey = prewarmAid to 3
                    if (ui.commentPageCache.containsKey(cacheKey)) return@launch
                    app.apiClient.fetchVideoCommentsCursor(prewarmAid, "", 3).onSuccess { pageData ->
                        if (ui.activeCid == targetCid) {
                            ui.commentPageCache[cacheKey] = pageData
                        }
                    }
                }
            }
        }
    }

    // Sync danmaku config
    LaunchedEffect(settings.danmakuEnabled, playerState.isPlaying, settings.danmakuOpacity, playerState.playbackSpeed, settings.danmakuAreaRatio, settings.danmakuAntiBlock) {
        ui.danmakuViewRef?.updateConfig(settings.danmakuEnabled, playerState.isPlaying, settings.danmakuOpacity, playerState.playbackSpeed, settings.danmakuAreaRatio, settings.danmakuAntiBlock)
    }

    // Lazy-load subtitle cues if user enables subtitles after playback started
    LaunchedEffect(settings.subtitleEnabled, ui.activeCid, ui.subtitleTracks) {
        if (settings.subtitleEnabled && ui.subtitleCues.isEmpty() && ui.subtitleTracks.isNotEmpty()) {
            val cidSnap = ui.activeCid
            val track = ui.subtitleTracks.getOrNull(ui.activeSubtitleIdx) ?: ui.subtitleTracks.firstOrNull() ?: return@LaunchedEffect
            val cues = BiliPlayerExtras.fetchSubtitleCues(app.httpClient, track.url)
            if (ui.activeCid == cidSnap) ui.subtitleCues = cues
        }
    }

    LaunchedEffect(ui.webMaskSession, settings.danmakuAntiBlock, settings.danmakuEnabled) {
        val sess = ui.webMaskSession ?: return@LaunchedEffect
        if (!settings.danmakuEnabled || !settings.danmakuAntiBlock) return@LaunchedEffect
        while (true) {
            sess.ensureSegmentFor(playerHost.exoPlayer.currentPosition.coerceAtLeast(0L))
            delay(1_500L)
        }
    }

    // 500ms playback heartbeat, OP/ED skip, SponsorBlock, subtitles & lazy danmaku segments
    LaunchedEffect(Unit) {
        var tick = 0
        while (isActive) {
            delay(500L)
            if (!playerHost.isAppForeground) continue
            val ps = playerHost.state.value
            val curSettings = app.preferences.settings.value
            val posNow = playerHost.exoPlayer.currentPosition.coerceAtLeast(0L)
            if (ui.pausedBarVisible || ui.seekBarVisible) {
                ui.currentPosMs = posNow
                ui.bufferedPosMs = playerHost.exoPlayer.bufferedPosition.coerceAtLeast(0L)
            }
            if (ps.isBuffering || ui.loadingHint != null) {
                playerHost.sampleRealtimeSpeed()
            }
            tick++
            if (curSettings.skipOpEd && ps.isPlaying) {
                if (!ui.skippedOpThisEp && ui.opEndMs > ui.opStartMs + 2_000L && posNow in ui.opStartMs until (ui.opEndMs - 1_500L)) {
                    ui.skippedOpThisEp = true
                    playerHost.seekTo(ui.opEndMs)
                    ui.showToast("已自动跳过片头")
                } else if (!ui.skippedEdThisEp && ui.edStartMs > 10_000L && posNow >= ui.edStartMs &&
                    (ui.activeEpIdx + 1 < (ui.detail?.pages?.size ?: 0) || ui.currentIdx + 1 < ui.queue.size)) {
                    ui.skippedEdThisEp = true
                    ui.showToast("已自动跳过片尾，即将连播下一集")
                    advanceOnVideoEnded(ui = ui, settings = curSettings, fromUpSpace = fromUpSpace)
                }
            }
            if (curSettings.subtitleEnabled && ui.subtitleCues.isNotEmpty()) {
                ui.activeSubtitleText = BiliPlayerExtras.findActiveCue(ui.subtitleCues, posNow)
            } else if (ui.activeSubtitleText != null) {
                ui.activeSubtitleText = null
            }
            if (curSettings.sponsorBlockEnabled && ps.isPlaying && ui.sponsorSegments.isNotEmpty()) {
                val hit = ui.sponsorSegments.firstOrNull { seg ->
                    posNow in seg.startMs until (seg.endMs - 1_200L) && ui.skippedSponsorStarts.add(seg.startMs)
                }
                if (hit != null) {
                    playerHost.seekTo(hit.endMs)
                    ui.showToast("空降助手：已跳过恰饭片段")
                }
            }
            val cidNow = ui.activeCid
            if (curSettings.danmakuEnabled && cidNow > 0L) {
                val curSeg = ((posNow / 360_000L).toInt() + 1).coerceAtLeast(1)
                val segPosMs = posNow % 360_000L
                val targets = if (segPosMs >= 270_000L) listOf(curSeg, curSeg + 1) else listOf(curSeg)
                for (sIdx in targets) {
                    if (!ui.loadedDmSegs.contains(sIdx) && ui.inFlightDmSegs.add(sIdx)) {
                        scope.launch {
                            try {
                                val ck = app.preferences.settings.value.buildCookieHeader()
                                val raw = BiliDanmakuRepo.fetchSegment(app.httpClient, cidNow, sIdx, ck)
                                if (ui.activeCid == cidNow) {
                                    ui.loadedDmSegs.add(sIdx)
                                    val liveSet = app.preferences.settings.value
                                    val flt = BiliDanmakuRepo.applyFilters(raw, liveSet.danmakuDedupMerge, liveSet.danmakuBlockColor, liveSet.danmakuAiLevel)
                                    ui.danmakuViewRef?.appendTimeline(flt)
                                }
                            } finally {
                                ui.inFlightDmSegs.remove(sIdx)
                            }
                        }
                    }
                }
            }
            if ((tick == 2 || tick % 15 == 0) && ps.isPlaying) {
                val d = ui.detail
                val cidToReport = ui.activeCid.takeIf { it > 0L } ?: d?.cid ?: 0L
                if (d != null && cidToReport > 0L && ui.loadingHint == null) {
                    scope.launch { app.apiClient.reportHeartbeat(d.aid, cidToReport, posNow / 1000L) }
                }
            }
        }
    }

    // Focus restoration whenever overlays toggle
    LaunchedEffect(ui.pausedBarVisible, ui.menuDrawerOpen, ui.detailSheetOpen, ui.commentDrawerOpen, ui.coinDialogOpen, ui.favDialogOpen, ui.collectionSheetOpen, ui.aiSummaryOpen, ui.pagePickerOpen, ui.chapterSheetOpen) {
        if (ui.coinDialogOpen || ui.favDialogOpen) return@LaunchedEffect
        delay(50)
        when {
            ui.detailSheetOpen -> runCatching { ui.detailFirstFocus.requestFocus() }
            ui.menuDrawerOpen -> runCatching { ui.drawerFirstFocus.requestFocus() }
            ui.pausedBarVisible -> runCatching { ui.pauseFirstFocus.requestFocus() }
            ui.collectionSheetOpen || ui.aiSummaryOpen || ui.pagePickerOpen || ui.chapterSheetOpen || ui.commentDrawerOpen -> Unit
            else -> runCatching { ui.rootFocus.requestFocus() }
        }
    }

    // Layered BACK handling + Double-press BACK confirmation to exit playback
    fun selectSteinChoice(choice: BiliSteinChoice) {
        val card = ui.curCard ?: return
        val bvid = ui.detail?.bvid?.ifBlank { card.bvid } ?: card.bvid
        val gv = ui.steinGraphVersion
        if (bvid.isBlank() || choice.cid <= 0L || ui.steinSwitching) return
        ui.steinSwitching = true
        ui.steinChoiceOverlayOpen = false
        ui.loadingHint = "正在切换剧情：${choice.option.take(14)}"
        scope.launch {
            val ck = app.preferences.settings.value.buildCookieHeader()
            val pair = coroutineScope {
                val bDef = async { app.apiClient.fetchPlayBundle(bvid, choice.cid, settings.qualityPref, settings.effectiveCodecPref) }
                val eDef = async { BiliPlayerExtras.fetchSteinEdgeInfo(app.httpClient, bvid, gv, choice.id, ck) }
                bDef.await() to eDef.await()
            }
            val bundle = pair.first.getOrNull()
            if (bundle == null || bundle.streams.isEmpty()) {
                ui.steinSwitching = false
                ui.loadingHint = null
                ui.showToast("切换分支失败，请重试")
                return@launch
            }
            ui.streams = bundle.streams
            val pIdx = playerHost.pickBestStreamIndex(bundle.streams, settings.qualityPref)
            ui.activeStreamIdx = pIdx
            ui.activeBackupIdx = 0
            ui.activeCid = choice.cid
            ui.steinEdgeInfo = pair.second
            ui.loadedDmSegs.clear()
            ui.inFlightDmSegs.clear()
            ui.loadingHint = null
            ui.steinSwitching = false
            playerHost.playStream(bundle.streams[pIdx], 0L, settings.playbackSpeed)
            ui.showToast("已选择：${choice.option}")
            runCatching { ui.rootFocus.requestFocus() }
            if (ui.inFlightDmSegs.add(1)) {
                try {
                    val seg1 = BiliDanmakuRepo.fetchSegment(app.httpClient, choice.cid, 1, ck)
                    if (ui.activeCid == choice.cid) {
                        ui.loadedDmSegs.add(1)
                        val f1 = BiliDanmakuRepo.applyFilters(seg1, settings.danmakuDedupMerge, settings.danmakuBlockColor, settings.danmakuAiLevel)
                        ui.danmakuViewRef?.setTimeline(f1, 0L)
                    }
                } finally {
                    ui.inFlightDmSegs.remove(1)
                }
            }
        }
    }

    LaunchedEffect(ui.steinChoiceOverlayOpen, ui.steinEdgeInfo) {
        if (!ui.steinChoiceOverlayOpen) return@LaunchedEffect
        delay(50)
        runCatching { ui.steinFirstFocus.requestFocus() }
        while (ui.steinChoiceOverlayOpen && ui.steinCountdownSec > 0) {
            delay(1_000L)
            if (ui.steinChoiceOverlayOpen) ui.steinCountdownSec--
        }
        if (ui.steinChoiceOverlayOpen) {
            val edge = ui.steinEdgeInfo
            val defChoice = edge?.choices?.firstOrNull { it.isDefault } ?: edge?.choices?.firstOrNull()
            if (defChoice != null) selectSteinChoice(defChoice)
        }
    }

    BackHandler(enabled = !isBackgrounded) {
        when {
            ui.steinChoiceOverlayOpen -> ui.steinChoiceOverlayOpen = false
            ui.coinDialogOpen -> ui.coinDialogOpen = false
            ui.favDialogOpen -> ui.favDialogOpen = false
            ui.commentDrawerOpen -> ui.commentDrawerOpen = false
            ui.detailSheetOpen -> ui.detailSheetOpen = false
            ui.menuDrawerOpen -> ui.menuDrawerOpen = false
            ui.pausedBarVisible -> {
                ui.pausedBarVisible = false
                if (!playerState.isPlaying) playerHost.togglePlayPause()
            }
            else -> {
                val now = System.currentTimeMillis()
                if (now - ui.lastBackPressMs <= 2_200L) {
                    val cNow = ui.curCard
                    onExit(OndaExitTarget(cNow?.bvid.orEmpty(), cNow?.liveRoomId ?: 0L, cNow?.epId ?: 0L))
                } else {
                    ui.lastBackPressMs = now
                    ui.showToast("再按一次返回键退出播放")
                }
            }
        }
    }

    val curCard = ui.curCard
    val curStream = ui.curStream

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(ui.rootFocus)
            .focusable()
            .onPreviewKeyEvent { ev ->
                handleOndaPlayerKeyEvent(
                    ev = ev,
                    ui = ui,
                    app = app,
                    settings = settings,
                    playerHost = playerHost,
                    playerState = playerState,
                    fromUpSpace = fromUpSpace,
                    scope = scope
                )
            }
    ) {
        // Aspect-ratio-aware Video SurfaceView
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            val containerRatio = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else (16f / 9f)
            val targetRatio = when (settings.aspectMode) {
                AspectMode.FIT -> playerState.videoAspectRatio
                AspectMode.R16_9 -> 16f / 9f
                AspectMode.R4_3 -> 4f / 3f
                AspectMode.FILL -> containerRatio
            }
            val surfaceMod = when {
                settings.aspectMode == AspectMode.FILL -> Modifier.fillMaxSize()
                targetRatio > containerRatio -> Modifier.fillMaxWidth().aspectRatio(targetRatio)
                else -> Modifier.fillMaxHeight().aspectRatio(targetRatio)
            }
            AndroidView(
                factory = { c -> SurfaceView(c).also { playerHost.attachSurface(it) } },
                modifier = surfaceMod
            )
        }

        // Anti-Black-Screen Cover Curtain: holds blurred/dimmed cover until first video frame renders (0ms in, 180ms out)
        val coverUrl = curCard?.coverUrl.orEmpty()
        AnimatedVisibility(
            visible = !playerState.firstFrameRendered && coverUrl.isNotBlank(),
            enter = fadeIn(tween(0)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize()
        ) {
            val coverReq = remember(coverUrl) {
                ImageRequest.Builder(ctx)
                    .data(coverUrl)
                    .size(960, 540)
                    .bitmapConfig(Bitmap.Config.RGB_565)
                    .crossfade(false)
                    .build()
            }
            Box(Modifier.fillMaxSize()) {
                AsyncImage(
                    model = coverReq,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(Modifier.fillMaxSize().background(Color(0x88000000)))
            }
        }

        // 60fps Danmaku overlay
        AndroidView(
            factory = { c -> OndaDanmakuView(c).also { it.bindPlayer(playerHost.exoPlayer); ui.danmakuViewRef = it } },
            modifier = Modifier.fillMaxSize()
        )

        // Brief top-left video title banner when switching videos
        AnimatedVisibility(
            visible = ui.showTitleBanner && !ui.pausedBarVisible && !ui.menuDrawerOpen && !ui.detailSheetOpen,
            enter = fadeIn() + slideInVertically { -it / 2 },
            exit = fadeOut() + slideOutVertically { -it / 2 },
            modifier = Modifier.align(Alignment.TopStart).padding(24.dp)
        ) {
            Column(
                Modifier.background(Color(0xB8121418), RoundedCornerShape(12.dp))
                    .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(curCard?.title.orEmpty(), color = Color(0xFFE4E7ED), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (ui.currentPartLabel.isNotBlank()) {
                    Text(ui.currentPartLabel, color = Color(0xF2FFFFFF), fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val pub = formatPubDate(ui.detail?.pubDate ?: curCard?.pubDate ?: 0L)
                val pubPart = if (pub.isNotBlank()) "  ·  发布于 $pub" else ""
                Text("UP · ${curCard?.authorName.orEmpty()}$pubPart  ·  ${curStream?.displayLabel ?: settings.qualityPref.label}", color = p.pink, fontSize = 12.sp)
            }
        }

        // Loading / buffering indicator
        AnimatedVisibility(
            visible = (ui.loadingHint != null || playerState.isBuffering) && ui.seekPreviewMs < 0L,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            val realBps = playerState.realtimeBytesPerSec
            val spd = when {
                realBps >= 1_048_576L -> "%.1f MB/s".format(realBps / 1_048_576.0)
                realBps >= 1_024L -> "${realBps / 1_024L} KB/s"
                else -> ""
            }
            OndaPlayerBufferLoader(label = ui.loadingHint ?: "正在缓冲...", speedText = spd)
        }

        // Top-right isolated clock capsule
        if (settings.showClockCapsule && !ui.menuDrawerOpen && !ui.detailSheetOpen && !ui.commentDrawerOpen) {
            OndaPlayerClockCapsule(
                modifier = Modifier.align(Alignment.TopEnd).padding(end = 28.dp, top = 22.dp)
            )
        }

        // Center adaptive seek HUD + Videoshot sprite preview
        AnimatedVisibility(
            visible = ui.seekPreviewMs >= 0L,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            val deltaSec = ((ui.seekPreviewMs - ui.seekOriginMs) / 1000L).toInt()
            val dur = playerState.durationMs.coerceAtLeast(1L)
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val vs = ui.videoshotInfo
                if (vs != null) {
                    OndaVideoshotPreviewBox(info = vs, posMs = ui.seekPreviewMs, durationMs = dur)
                }
                OndaSeekCenterBadge(
                    isForward = ui.seekIsForward,
                    deltaSec = deltaSec,
                    targetTimeText = formatTime(ui.seekPreviewMs),
                    totalTimeText = formatTime(playerState.durationMs),
                    ratio = (ui.seekPreviewMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                )
            }
        }

        // Long-press OK Triple-Like (一键三连) Charge HUD
        AnimatedVisibility(
            visible = ui.tripleChargeProgress >= 0f || ui.tripleBurst,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            OndaTripleChargeOverlay(progress = ui.tripleChargeProgress, burst = ui.tripleBurst)
        }

        OndaPlayerBottomSeekBar(ui = ui, curCard = curCard, durationMs = playerState.durationMs)
        OndaLiveWaterfallOverlay(ui = ui, curCard = curCard, settings = settings)
        OndaSubtitleOverlay(ui = ui, curCard = curCard, settings = settings)
        OndaCloudResumePrompt(ui = ui)

        // Decoupled Overlay Modules
        OndaPlayerPauseBar(ui, app, settings, playerHost, playerState, scope, onOpenUpSpace, onExit)
        OndaPlayerDetailSheet(ui, app, scope, onOpenUpSpace)
        OndaPlayerMenuOverlay(ui, app, settings, playerHost, playerState, fromUpSpace, scope, onOpenUpSpace, onExit)
        OndaPlayerSheetOverlays(ui, app, playerHost, isBackgrounded, scope)

        OndaPlayerStatsHud(ui = ui, curCard = curCard, curStream = curStream, settings = settings, playerHost = playerHost, playerState = playerState)
        OndaSteinChoiceOverlay(ui = ui, onSelectChoice = ::selectSteinChoice)

        // Toast
        ui.toastMsg?.let { m ->
            Box(
                Modifier.align(Alignment.TopCenter).padding(top = 24.dp)
                    .background(Color(0xDD121418), RoundedCornerShape(10.dp))
                    .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(10.dp))
                    .padding(horizontal = 18.dp, vertical = 8.dp)
            ) {
                Text(m, color = Color(0xFFE4E7ED), fontSize = 13.sp)
            }
        }
    }
}
