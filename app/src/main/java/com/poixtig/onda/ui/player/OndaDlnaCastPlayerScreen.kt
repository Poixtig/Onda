package com.poixtig.onda.ui.player

import android.view.KeyEvent
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.poixtig.onda.OndaApp
import com.poixtig.onda.cast.OndaDlnaSnapshot
import com.poixtig.onda.player.OndaPlayerHost
import kotlinx.coroutines.delay
import java.util.Locale

class OndaDlnaPlayerController {
    @Volatile var host: OndaPlayerHost? = null
    @Volatile var activeUrl: String = ""
    @Volatile private var cachedPosMs: Long = 0L
    @Volatile private var cachedIsPlaying: Boolean = false
    @Volatile private var cachedIsBuffering: Boolean = false
    @Volatile private var cachedDurationMs: Long = 0L

    fun updateSnapshot(posMs: Long, isPlaying: Boolean, isBuffering: Boolean, durationMs: Long) {
        cachedPosMs = posMs.coerceAtLeast(0L)
        cachedIsPlaying = isPlaying
        cachedIsBuffering = isBuffering
        cachedDurationMs = durationMs.coerceAtLeast(0L)
    }

    fun clearSnapshot() {
        cachedPosMs = 0L
        cachedIsPlaying = false
        cachedIsBuffering = false
        cachedDurationMs = 0L
    }

    fun play() { host?.setPlaying(true) }
    fun pause() { host?.setPlaying(false) }
    fun seek(ms: Long) { host?.seekTo(ms) }
    fun snapshot(): OndaDlnaSnapshot {
        if (host == null) return OndaDlnaSnapshot(isActive = false)
        return OndaDlnaSnapshot(
            isActive = true,
            isPlaying = cachedIsPlaying,
            isBuffering = cachedIsBuffering,
            positionMs = cachedPosMs,
            durationMs = cachedDurationMs,
            currentUri = activeUrl
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaDlnaCastPlayerScreen(
    app: OndaApp,
    url: String,
    title: String,
    controller: OndaDlnaPlayerController,
    onExit: () -> Unit
) {
    val ctx = LocalContext.current
    val focusReq = remember { FocusRequester() }
    var hudVisible by remember { mutableStateOf(true) }
    var hudNonce by remember { mutableIntStateOf(0) }
    var curPosMs by remember { mutableLongStateOf(0L) }

    val host = remember {
        OndaPlayerHost(
            context = ctx.applicationContext,
            httpClient = app.mediaHttpClient,
            onVideoEnded = {},
            onErrorFallback = {}
        )
    }
    val pState by host.state.collectAsState()
    val latestPState by rememberUpdatedState(pState)
    val latestHudVisible by rememberUpdatedState(hudVisible)

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val wasPlayingBeforeStop = remember { booleanArrayOf(false) }
    DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    wasPlayingBeforeStop[0] = host.state.value.isPlaying
                    host.setPlaying(false)
                }
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    if (wasPlayingBeforeStop[0]) {
                        wasPlayingBeforeStop[0] = false
                        host.setPlaying(true)
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    DisposableEffect(pState.isPlaying) {
        val win = (ctx as? android.app.Activity)?.window
        if (pState.isPlaying) win?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else win?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { win?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    DisposableEffect(Unit) {
        controller.host = host
        onDispose {
            if (controller.host === host) {
                controller.host = null
                controller.activeUrl = ""
                controller.clearSnapshot()
            }
            host.releaseSafely()
        }
    }

    LaunchedEffect(url) {
        controller.activeUrl = url
        curPosMs = 0L
        host.playExternalUrl(url, 0L)
        hudVisible = true
        hudNonce++
        runCatching { focusReq.requestFocus() }
    }

    LaunchedEffect(hudNonce) {
        hudVisible = true
        delay(3_500L)
        if (latestPState.isPlaying) hudVisible = false
    }

    LaunchedEffect(host) {
        while (true) {
            val pos = runCatching { host.exoPlayer.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
            val st = host.state.value
            controller.updateSnapshot(pos, st.isPlaying, st.isBuffering, st.durationMs)
            if (latestHudVisible || !st.isPlaying) {
                curPosMs = pos
            }
            delay(500L)
        }
    }

    BackHandler(enabled = true) { onExit() }

    val ratio = pState.videoAspectRatio.coerceIn(0.45f, 2.4f)
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focusReq)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown) {
                    when (ev.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                            host.togglePlayPause()
                            hudNonce++
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            val d = pState.durationMs.coerceAtLeast(0L)
                            val livePos = runCatching { host.exoPlayer.currentPosition.coerceAtLeast(0L) }.getOrDefault(curPosMs)
                            val maxSafe = if (d > 1_000L) d - 1_000L else d
                            val target = (livePos + 10_000L).let { if (d > 0L) it.coerceAtMost(maxSafe) else it }
                            host.seekTo(target)
                            curPosMs = target
                            controller.updateSnapshot(target, pState.isPlaying, pState.isBuffering, d)
                            hudNonce++
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            val livePos = runCatching { host.exoPlayer.currentPosition.coerceAtLeast(0L) }.getOrDefault(curPosMs)
                            val target = (livePos - 10_000L).coerceAtLeast(0L)
                            host.seekTo(target)
                            curPosMs = target
                            controller.updateSnapshot(target, pState.isPlaying, pState.isBuffering, pState.durationMs)
                            hudNonce++
                            true
                        }
                        else -> false
                    }
                } else false
            }
    ) {
        val surfaceMod = if (ratio < 16f / 9f) {
            Modifier.align(Alignment.Center).fillMaxHeight().aspectRatio(ratio)
        } else {
            Modifier.align(Alignment.Center).fillMaxWidth().aspectRatio(ratio)
        }
        AndroidView(
            factory = { c -> SurfaceView(c).also { host.attachSurface(it) } },
            modifier = surfaceMod
        )

        if (hudVisible || !pState.isPlaying || pState.isBuffering || pState.errorMsg != null) {
            Row(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 36.dp, top = 28.dp)
                    .background(Color(0xCC12161E), RoundedCornerShape(10.dp))
                    .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(Modifier.size(7.dp).background(Color(0xFF34D399), CircleShape))
                Text(
                    "原生投屏中 · ${title.ifBlank { "Onda" }} · 按返回退出",
                    color = Color(0xFFE4E7ED),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (pState.durationMs > 0L) {
                val frac = (curPosMs.toFloat() / pState.durationMs.toFloat()).coerceIn(0f, 1f)
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 42.dp, vertical = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(if (pState.isPlaying) "播放中" else "已暂停", color = Color(0xFFE4E7ED), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("${fmtDlnaTime(curPosMs)} / ${fmtDlnaTime(pState.durationMs)}", color = Color(0xFFE4E7ED), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Box(Modifier.fillMaxWidth().height(5.dp).background(Color(0x44FFFFFF), RoundedCornerShape(3.dp))) {
                        Box(
                            Modifier.fillMaxSize()
                                .graphicsLayer {
                                    scaleX = frac
                                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
                                }
                                .background(com.poixtig.onda.ui.theme.LocalOndaPalette.current.accent, RoundedCornerShape(3.dp))
                        )
                    }
                }
            }
        }

        if (pState.errorMsg != null) {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .background(Color(0xDD12161E), RoundedCornerShape(12.dp))
                    .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(12.dp))
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Text("投屏流播放失败：${pState.errorMsg}", color = Color(0xFFE4E7ED), fontSize = 13.sp)
            }
        }
    }
}

private fun fmtDlnaTime(ms: Long): String {
    val s = (ms.coerceAtLeast(0L) / 1000L)
    val h = s / 3600L
    val m = (s % 3600L) / 60L
    val sec = s % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
    else String.format(Locale.US, "%02d:%02d", m, sec)
}
