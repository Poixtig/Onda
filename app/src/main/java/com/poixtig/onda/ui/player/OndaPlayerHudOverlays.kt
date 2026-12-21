package com.poixtig.onda.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.poixtig.onda.data.api.BiliSteinChoice
import com.poixtig.onda.data.api.BiliVideoCard
import com.poixtig.onda.data.api.BiliStreamOption
import com.poixtig.onda.data.prefs.OndaSettings
import com.poixtig.onda.player.OndaPlayerHost
import com.poixtig.onda.player.OndaPlayerState
import com.poixtig.onda.ui.components.tvOsGlassSurface
import com.poixtig.onda.ui.theme.LocalOndaPalette
import kotlinx.coroutines.delay

@Composable
internal fun BoxScope.OndaPlayerBottomSeekBar(
    ui: OndaPlayerUiState,
    curCard: BiliVideoCard?,
    durationMs: Long,
) {
    val p = LocalOndaPalette.current
    AnimatedVisibility(
        visible = ui.seekBarVisible && !ui.pausedBarVisible && !ui.menuDrawerOpen && !ui.detailSheetOpen,
        enter = fadeIn(tween(160, easing = FastOutSlowInEasing)) + slideInVertically(tween(160, easing = FastOutSlowInEasing)) { it / 4 },
        exit = fadeOut(tween(120, easing = FastOutSlowInEasing)) + slideOutVertically(tween(120, easing = FastOutSlowInEasing)) { it / 4 },
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
    ) {
        val dur = durationMs.coerceAtLeast(1L)
        val dispMs = if (ui.seekPreviewMs >= 0L) ui.seekPreviewMs else ui.currentPosMs
        val playRatio = (dispMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
        val bufRatio = (ui.bufferedPosMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
        Column(
            Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE00A0B0E))))
                .padding(horizontal = 32.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(ui.displayTitleWithPart, color = Color(0xFFE4E7ED), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                Text("${formatTime(dispMs)} / ${formatTime(dur)}", color = Color(0xFFE4E7ED), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            BoxWithConstraints(Modifier.fillMaxWidth().height(12.dp), contentAlignment = Alignment.CenterStart) {
                val trackPx = constraints.maxWidth.toFloat()
                Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x40FFFFFF))) {
                    Box(
                        Modifier.fillMaxSize()
                            .graphicsLayer {
                                scaleX = bufRatio
                                transformOrigin = TransformOrigin(0f, 0.5f)
                            }
                            .background(Color(0x66FFFFFF))
                    )
                    Box(
                        Modifier.fillMaxSize()
                            .graphicsLayer {
                                scaleX = playRatio
                                transformOrigin = TransformOrigin(0f, 0.5f)
                            }
                            .background(p.pink)
                    )
                }
                Box(
                    Modifier.size(12.dp)
                        .graphicsLayer {
                            translationX = (playRatio * trackPx - size.width / 2f).coerceIn(0f, (trackPx - size.width).coerceAtLeast(0f))
                        }
                        .background(Color(0xFFE4E7ED), CircleShape)
                        .border(2.5.dp, p.pink, CircleShape)
                )
            }
        }
    }
}

@Composable
internal fun BoxScope.OndaLiveWaterfallOverlay(
    ui: OndaPlayerUiState,
    curCard: BiliVideoCard?,
    settings: OndaSettings,
) {
    val showLiveWaterfall = curCard?.isLive == true && settings.danmakuEnabled && settings.liveDanmakuWaterfall &&
        ui.liveDanmakuList.isNotEmpty() && !ui.menuDrawerOpen && !ui.detailSheetOpen
    AnimatedVisibility(
        visible = showLiveWaterfall,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(150)),
        modifier = Modifier.align(Alignment.BottomStart)
            .padding(start = 28.dp, bottom = if (ui.pausedBarVisible) 132.dp else 28.dp)
            .widthIn(max = 420.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
            val totalCnt = ui.liveDanmakuList.size
            ui.liveDanmakuList.forEachIndexed { idx, dm ->
                val alpha = if (idx == 0 && totalCnt >= 5) 0.55f else if (idx == 1 && totalCnt >= 6) 0.78f else 0.96f
                Row(
                    Modifier
                        .background(Color(0x880B0E14), RoundedCornerShape(10.dp))
                        .border(0.6.dp, Color(0x22FFFFFF), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (dm.user.isNotBlank()) {
                        Text(
                            "${dm.user}：",
                            color = Color(0xFF7CE8FF).copy(alpha = alpha),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 120.dp),
                        )
                    }
                    Text(dm.text, color = Color(0xFFE4E7ED).copy(alpha = alpha), fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private val SubtitleTextShadow = Shadow(Color(0xE6000000), Offset(0f, 1.5f), 5f)

@Composable
internal fun BoxScope.OndaSubtitleOverlay(
    ui: OndaPlayerUiState,
    curCard: BiliVideoCard?,
    settings: OndaSettings,
) {
    val subText = ui.activeSubtitleText
    if (settings.subtitleEnabled && !subText.isNullOrBlank() && curCard?.isLive != true &&
        !ui.menuDrawerOpen && !ui.detailSheetOpen && !ui.commentDrawerOpen) {
        val subPadBottom = if (ui.pausedBarVisible) 142.dp else if (ui.seekBarVisible) 112.dp else 28.dp
        Box(
            Modifier.align(Alignment.BottomCenter)
                .padding(start = 64.dp, end = 64.dp, bottom = subPadBottom)
                .background(Color(0x88000000), RoundedCornerShape(8.dp))
                .padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Text(
                subText,
                color = Color(0xFFE4E7ED),
                fontSize = (20f * settings.subtitleSizeScale).sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = (26f * settings.subtitleSizeScale).sp,
                style = TextStyle(shadow = SubtitleTextShadow),
            )
        }
    }
}

@Composable
internal fun BoxScope.OndaCloudResumePrompt(ui: OndaPlayerUiState) {
    val p = LocalOndaPalette.current
    AnimatedVisibility(
        visible = ui.restartPromptVisible && !ui.menuDrawerOpen && !ui.pausedBarVisible && !ui.commentDrawerOpen && !ui.detailSheetOpen,
        enter = fadeIn() + slideInHorizontally { -it / 2 },
        exit = fadeOut() + slideOutHorizontally { -it / 2 },
        modifier = Modifier.align(Alignment.BottomStart).padding(start = 28.dp, bottom = 32.dp),
    ) {
        Row(
            Modifier.tvOsGlassSurface(RoundedCornerShape(999.dp), dark = true).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(8.dp).background(p.pink, CircleShape))
            Text("已续播至 ${formatTime(ui.restartPromptFromMs)}", color = Color(0xCCFFFFFF), fontSize = 13.sp)
            Text("· 按确认键从头播放", color = Color(0xFFE4E7ED), fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun BoxScope.OndaPlayerStatsHud(
    ui: OndaPlayerUiState,
    curCard: BiliVideoCard?,
    curStream: BiliStreamOption?,
    settings: OndaSettings,
    playerHost: OndaPlayerHost,
    playerState: OndaPlayerState,
) {
    if (settings.showPlayerStats && !ui.pausedBarVisible && !ui.menuDrawerOpen && !ui.detailSheetOpen && !ui.commentDrawerOpen) {
        val latestStream by rememberUpdatedState(curStream)
        val latestPlayerState by rememberUpdatedState(playerState)
        val latestSpeed by rememberUpdatedState(settings.playbackSpeed)
        var statsTxt by remember { mutableStateOf("") }
        LaunchedEffect(curCard?.bvid, curCard?.liveRoomId, settings.showPlayerStats) {
            while (true) {
                val bps = playerHost.sampleRealtimeSpeed()
                val spd = when {
                    bps >= 1_048_576L -> String.format(java.util.Locale.US, "%.1f MB/s", bps / 1_048_576.0)
                    bps >= 1024L -> "${bps / 1024L} KB/s"
                    else -> "0 KB/s"
                }
                val host = playerHost.currentHost().ifBlank { "-" }
                val buf = String.format(java.util.Locale.US, "%.1fs", playerHost.bufferedAheadSec())
                val qLbl = latestStream?.displayLabel ?: "-"
                val psNow = latestPlayerState
                statsTxt = "${psNow.videoWidth}×${psNow.videoHeight} · $qLbl · ${latestSpeed}x\nCDN: $host\n网速: $spd · 缓冲: $buf"
                delay(1_000L)
            }
        }
        if (statsTxt.isNotBlank()) {
            val topPad = if (ui.showTitleBanner) 108.dp else 24.dp
            Box(
                Modifier.align(Alignment.TopStart)
                    .padding(start = 24.dp, top = topPad)
                    .background(Color(0xAA0B0E14), RoundedCornerShape(10.dp))
                    .border(0.8.dp, Color(0x28FFFFFF), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(statsTxt, color = Color(0xDD7CE8FF), fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
internal fun OndaSteinChoiceOverlay(
    ui: OndaPlayerUiState,
    onSelectChoice: (BiliSteinChoice) -> Unit,
) {
    val p = LocalOndaPalette.current
    val steinEdge = ui.steinEdgeInfo
    if (ui.steinChoiceOverlayOpen && steinEdge != null && steinEdge.choices.isNotEmpty()) {
        Box(
            Modifier.fillMaxSize()
                .background(Color(0x9E090B10))
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_BACK) {
                        ui.steinChoiceOverlayOpen = false
                        runCatching { ui.rootFocus.requestFocus() }
                        true
                    } else false
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(min = 420.dp, max = 660.dp)
                    .tvOsGlassSurface(RoundedCornerShape(24.dp), dark = true)
                    .padding(26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.background(p.pink, RoundedCornerShape(999.dp)).padding(horizontal = 10.dp, vertical = 3.dp)) {
                        Text("互动剧情分支", color = Color(0xFFE4E7ED), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Text("${ui.steinCountdownSec}s 后自动选择默认分支", color = Color(0xBBFFFFFF), fontSize = 12.sp)
                }
                if (steinEdge.questionTitle.isNotBlank() || steinEdge.title.isNotBlank()) {
                    Text(
                        steinEdge.questionTitle.ifBlank { steinEdge.title },
                        color = Color(0xFFE4E7ED),
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Column(
                    Modifier.fillMaxWidth().focusProperties { left = FocusRequester.Cancel; right = FocusRequester.Cancel },
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    steinEdge.choices.forEachIndexed { idx, choice ->
                        var cf by remember { mutableStateOf(false) }
                        Row(
                            Modifier.fillMaxWidth()
                                .let { if (idx == 0) it.focusRequester(ui.steinFirstFocus) else it }
                                .background(if (cf) p.pink else Color(0x28FFFFFF), RoundedCornerShape(14.dp))
                                .border(if (cf) 2.dp else 1.dp, if (cf) Color(0xFFE4E7ED) else Color(0x33FFFFFF), RoundedCornerShape(14.dp))
                                .onFocusChanged { cf = it.isFocused }
                                .focusable()
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 &&
                                        (ev.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
                                            ev.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_ENTER)) {
                                        onSelectChoice(choice)
                                        true
                                    } else false
                                }
                                .padding(horizontal = 18.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(choice.option, color = Color(0xFFE4E7ED), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            if (choice.isDefault) {
                                Text("默认", color = if (cf) Color(0xFFE4E7ED) else p.pink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}
