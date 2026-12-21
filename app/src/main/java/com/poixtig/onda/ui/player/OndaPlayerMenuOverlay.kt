package com.poixtig.onda.ui.player
import com.poixtig.onda.data.api.*

import android.view.KeyEvent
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
import androidx.compose.foundation.layout.*
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.poixtig.onda.OndaApp
import com.poixtig.onda.data.api.BiliPageEpisode
import com.poixtig.onda.data.api.BiliPlayerExtras
import com.poixtig.onda.data.prefs.AspectMode
import com.poixtig.onda.data.prefs.CodecPref
import com.poixtig.onda.data.prefs.OndaSettings
import com.poixtig.onda.data.prefs.QualityPref
import com.poixtig.onda.data.prefs.UpBingeMode
import com.poixtig.onda.player.OndaPlayerHost
import com.poixtig.onda.player.OndaPlayerState
import com.poixtig.onda.ui.components.OndaFocusPill
import com.poixtig.onda.ui.components.tvOsGlassSurface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun BoxScope.OndaPlayerMenuOverlay(
    ui: OndaPlayerUiState,
    app: OndaApp,
    settings: OndaSettings,
    playerHost: OndaPlayerHost,
    playerState: OndaPlayerState,
    fromUpSpace: Boolean,
    scope: CoroutineScope,
    onOpenUpSpace: (Long, String, String) -> Unit,
    onExit: (OndaExitTarget) -> Unit
) {
    val curCard = ui.curCard
    val curStream = ui.curStream

    var activeSubPanel by remember(ui.menuDrawerOpen) { mutableStateOf("") } // "", "quality", "speed", "more", "episodes"
    var verticalPickerKey by remember(ui.menuDrawerOpen) { mutableStateOf("") } // "", "sleep", "aspect", "codec", "area", "ai"
    var lastSubPanel by remember { mutableStateOf("") }
    var lastVerticalKey by remember { mutableStateOf("") }
    if (activeSubPanel.isNotEmpty()) lastSubPanel = activeSubPanel
    if (verticalPickerKey.isNotEmpty()) lastVerticalKey = verticalPickerKey
    val aiSummaryJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    val subtitleFetchJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    DisposableEffect(Unit) {
        onDispose {
            aiSummaryJob[0]?.cancel()
            subtitleFetchJob[0]?.cancel()
        }
    }

    LaunchedEffect(ui.menuDrawerOpen, ui.menuTouchNonce, verticalPickerKey, activeSubPanel) {
        if (ui.menuDrawerOpen) {
            val timeoutMs = if (verticalPickerKey.isNotEmpty() || activeSubPanel.isNotEmpty()) 10_000L else 6_000L
            delay(timeoutMs)
            if (ui.menuDrawerOpen) {
                ui.menuDrawerOpen = false
                verticalPickerKey = ""
                activeSubPanel = ""
                runCatching { ui.rootFocus.requestFocus() }
            }
        }
    }

    val moreBtnFocus = remember { FocusRequester() }
    val subPanelFirstFocus = remember { FocusRequester() }
    val verticalPickerFocus = remember { FocusRequester() }
    val sleepFocus = remember { FocusRequester() }
    val aspectFocus = remember { FocusRequester() }
    val codecFocus = remember { FocusRequester() }
    val areaFocus = remember { FocusRequester() }
    val aiFocus = remember { FocusRequester() }
    var prevSubPanel by remember { mutableStateOf("") }
    var prevVerticalKey by remember { mutableStateOf("") }

    LaunchedEffect(activeSubPanel, verticalPickerKey, ui.menuDrawerOpen) {
        if (!ui.menuDrawerOpen) {
            prevSubPanel = ""
            prevVerticalKey = ""
            return@LaunchedEffect
        }
        if (verticalPickerKey.isNotEmpty()) {
            delay(60)
            runCatching { verticalPickerFocus.requestFocus() }
        } else if (prevVerticalKey.isNotEmpty() && activeSubPanel == "more") {
            val targetReq = when (prevVerticalKey) {
                "sleep" -> sleepFocus
                "aspect" -> aspectFocus
                "codec" -> codecFocus
                "area" -> areaFocus
                "ai" -> aiFocus
                else -> subPanelFirstFocus
            }
            delay(60)
            val ok = runCatching { targetReq.requestFocus(); true }.getOrDefault(false)
            if (!ok) runCatching { moreBtnFocus.requestFocus() }
        } else if (activeSubPanel.isNotEmpty() && prevSubPanel != activeSubPanel) {
            delay(50)
            runCatching { subPanelFirstFocus.requestFocus() }
        } else if (activeSubPanel.isEmpty() && prevSubPanel == "more") {
            delay(50)
            runCatching { moreBtnFocus.requestFocus() }
        } else if (activeSubPanel.isEmpty() && prevSubPanel.isNotEmpty()) {
            delay(50)
            runCatching { ui.drawerFirstFocus.requestFocus() }
        }
        prevSubPanel = activeSubPanel
        prevVerticalKey = verticalPickerKey
    }

    // Vertical Apple tvOS Frosted-Glass Drawer for 3+ choice items inside "更多"
    AnimatedVisibility(
        visible = ui.menuDrawerOpen && verticalPickerKey.isNotEmpty(),
        enter = fadeIn(tween(160, easing = FastOutSlowInEasing)) + slideInHorizontally(tween(160, easing = FastOutSlowInEasing)) { it / 6 },
        exit = fadeOut(tween(120, easing = FastOutSlowInEasing)) + slideOutHorizontally(tween(120, easing = FastOutSlowInEasing)) { it / 6 },
        modifier = Modifier
            .align(Alignment.CenterEnd)
            .width(300.dp)
            .padding(end = 26.dp, bottom = 120.dp)
    ) {
        val displayVerticalKey = verticalPickerKey.ifEmpty { lastVerticalKey }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF181B24), RoundedCornerShape(24.dp))
                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(24.dp))
                .padding(18.dp)
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyDown &&
                        (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BACK ||
                            ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT)
                    ) {
                        verticalPickerKey = ""
                        true
                    } else false
                },
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (displayVerticalKey) {
                "sleep" -> {
                    Text("定时休眠", color = Color(0xFFE4E7ED), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    val opts = listOf(0 to "关闭", -1 to "播完本集停播", 15 to "15 分钟后", 30 to "30 分钟后", 60 to "60 分钟后", 90 to "90 分钟后")
                    val focusIdx = opts.indexOfFirst { it.first == settings.sleepTimerMinutes }.takeIf { it >= 0 } ?: 0
                    opts.forEachIndexed { i, (mins, lbl) ->
                        val act = (settings.sleepTimerMinutes == mins)
                        OndaFocusPill(lbl, active = act, modifier = Modifier.fillMaxWidth().then(if (i == focusIdx) Modifier.focusRequester(verticalPickerFocus) else Modifier)) {
                            app.preferences.update { it.copy(sleepTimerMinutes = mins) }
                            ui.showToast("定时休眠：$lbl")
                            verticalPickerKey = ""
                        }
                    }
                }
                "aspect" -> {
                    Text("画面比例", color = Color(0xFFE4E7ED), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    val modes = AspectMode.entries
                    val focusIdx = modes.indexOf(settings.aspectMode).takeIf { it >= 0 } ?: 0
                    modes.forEachIndexed { i, mode ->
                        val act = (settings.aspectMode == mode)
                        OndaFocusPill(mode.label, active = act, modifier = Modifier.fillMaxWidth().then(if (i == focusIdx) Modifier.focusRequester(verticalPickerFocus) else Modifier)) {
                            app.preferences.update { it.copy(aspectMode = mode) }
                            ui.showToast("画面比例：${mode.label}")
                            verticalPickerKey = ""
                        }
                    }
                }
                "codec" -> {
                    Text("视频解码偏好", color = Color(0xFFE4E7ED), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    val cps = CodecPref.entries
                    val focusIdx = cps.indexOf(settings.effectiveCodecPref).takeIf { it >= 0 } ?: 0
                    cps.forEachIndexed { i, cp ->
                        val act = (settings.effectiveCodecPref == cp)
                        OndaFocusPill(cp.label, active = act, modifier = Modifier.fillMaxWidth().then(if (i == focusIdx) Modifier.focusRequester(verticalPickerFocus) else Modifier)) {
                            app.preferences.update { it.copy(codecPref = cp, forceH264 = (cp == CodecPref.AVC)) }
                            ui.showToast("解码已切换：${cp.label}")
                            verticalPickerKey = ""
                        }
                    }
                }
                "area" -> {
                    Text("弹幕占屏区域", color = Color(0xFFE4E7ED), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    val areas = listOf(0.25f to "1/4 屏 (顶部)", 0.50f to "半屏 (1/2)", 0.75f to "3/4 屏", 1.0f to "全屏 (100%)")
                    val focusIdx = areas.indexOfFirst { kotlin.math.abs(settings.danmakuAreaRatio - it.first) < 0.08f }.takeIf { it >= 0 } ?: 0
                    areas.forEachIndexed { i, (ratio, lbl) ->
                        val act = kotlin.math.abs(settings.danmakuAreaRatio - ratio) < 0.08f
                        OndaFocusPill(lbl, active = act, modifier = Modifier.fillMaxWidth().then(if (i == focusIdx) Modifier.focusRequester(verticalPickerFocus) else Modifier)) {
                            app.preferences.update { it.copy(danmakuAreaRatio = ratio) }
                            ui.showToast("弹幕占屏：$lbl")
                            verticalPickerKey = ""
                        }
                    }
                }
                "ai" -> {
                    Text("弹幕智能云屏蔽", color = Color(0xFFE4E7ED), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    val levels = listOf(0 to "关闭", 2 to "2 级 (宽松)", 4 to "4 级 (适中)", 6 to "6 级 (严格)", 8 to "8 级 (极严)", 10 to "10 级 (最高)")
                    val closest = levels.minByOrNull { kotlin.math.abs(it.first - settings.danmakuAiLevel) }?.first ?: 0
                    val focusIdx = levels.indexOfFirst { it.first == closest }.takeIf { it >= 0 } ?: 0
                    levels.forEachIndexed { i, (lv, lbl) ->
                        val act = (closest == lv)
                        OndaFocusPill(lbl, active = act, modifier = Modifier.fillMaxWidth().then(if (i == focusIdx) Modifier.focusRequester(verticalPickerFocus) else Modifier)) {
                            app.preferences.update { it.copy(danmakuAiLevel = lv) }
                            ui.showToast("云屏蔽：$lbl")
                            verticalPickerKey = ""
                        }
                    }
                }
            }
        }
    }

    AnimatedVisibility(
        visible = ui.menuDrawerOpen,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth(0.92f)
            .padding(bottom = 22.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyDown) {
                        val kc = ev.nativeKeyEvent.keyCode
                        if (kc == KeyEvent.KEYCODE_BACK || (kc == KeyEvent.KEYCODE_DPAD_DOWN && verticalPickerKey.isEmpty())) {
                            when {
                                verticalPickerKey.isNotEmpty() -> { verticalPickerKey = ""; true }
                                activeSubPanel.isNotEmpty() -> { activeSubPanel = ""; true }
                                else -> {
                                    ui.menuDrawerOpen = false
                                    scope.launch { delay(20); runCatching { ui.rootFocus.requestFocus() } }
                                    true
                                }
                            }
                        } else false
                    } else false
                },
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AnimatedVisibility(
                visible = activeSubPanel.isNotEmpty(),
                enter = fadeIn() + slideInVertically { it / 3 },
                exit = fadeOut() + slideOutVertically { it / 3 }
            ) {
                val displaySubPanel = activeSubPanel.ifEmpty { lastSubPanel }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF181B24), RoundedCornerShape(22.dp))
                        .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(22.dp))
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when (displaySubPanel) {
                        "quality" -> {
                            Text("选择画质清晰度", color = Color(0xCCFFFFFF), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            val targetFocusIdx = ui.activeStreamIdx.takeIf { it in ui.streams.indices && !ui.streams[it].isLocked } ?: 0
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                items(ui.streams.size) { idx ->
                                    val opt = ui.streams[idx]
                                    OndaFocusPill(
                                        label = opt.displayLabel,
                                        active = (!opt.isLocked && idx == ui.activeStreamIdx),
                                        badgeText = opt.lockTag,
                                        badgeColor = if (opt.lockTag == "大会员") com.poixtig.onda.ui.theme.LocalOndaPalette.current.accent else Color(0xFF00AEEC),
                                        modifier = if (idx == targetFocusIdx) Modifier.focusRequester(subPanelFirstFocus) else Modifier
                                    ) {
                                        if (opt.isLocked) {
                                            ui.showToast("${opt.displayLabel}需要 B 站${opt.lockTag}解锁，可在设置中扫码登录大会员账号")
                                        } else {
                                            ui.activeStreamIdx = idx
                                            ui.activeBackupIdx = 0
                                            ui.triedAltCodec = false
                                            ui.triedAacAudioFallback = false
                                            ui.triedDurlFallback = false
                                            ui.triedStreamRefresh = false
                                            if (curCard?.isLive == true) playerHost.playLiveStream(opt, 0)
                                            else playerHost.playStream(opt, playerHost.exoPlayer.currentPosition, settings.playbackSpeed)
                                            ui.showToast("当前清晰度：${opt.displayLabel}")
                                            activeSubPanel = ""
                                        }
                                    }
                                }
                            }
                        }
                        "speed" -> {
                            Text("播放倍速", color = Color(0xCCFFFFFF), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                            val focusIdx = speeds.indexOfFirst { kotlin.math.abs(settings.playbackSpeed - it) < 0.01f }.takeIf { it >= 0 } ?: 2
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                                items(speeds.size) { idx ->
                                    val sp = speeds[idx]
                                    OndaFocusPill(
                                        "${sp}x",
                                        active = (kotlin.math.abs(settings.playbackSpeed - sp) < 0.01f),
                                        modifier = if (idx == focusIdx) Modifier.focusRequester(subPanelFirstFocus) else Modifier
                                    ) {
                                        app.preferences.update { it.copy(playbackSpeed = sp) }
                                        playerHost.setSpeed(sp)
                                        ui.showToast("倍速：${sp}x")
                                        activeSubPanel = ""
                                    }
                                }
                            }
                        }
                        "episodes" -> {
                            val eps: List<BiliPageEpisode> = ui.detail?.pages.orEmpty()
                            val curEp = ui.activeEpIdx.coerceIn(0, (eps.size - 1).coerceAtLeast(0))
                            val epRowState = rememberLazyListState(initialFirstVisibleItemIndex = (curEp - 1).coerceAtLeast(0))
                            LaunchedEffect(curEp, eps.size) {
                                if (eps.isNotEmpty()) {
                                    runCatching { epRowState.scrollToItem((curEp - 1).coerceAtLeast(0)) }
                                    repeat(16) {
                                        delay(30)
                                        if (runCatching { subPanelFirstFocus.requestFocus(); true }.getOrDefault(false)) return@LaunchedEffect
                                    }
                                }
                            }
                            Text("分 P 选集 (当前 P${curEp + 1}/${eps.size})", color = Color(0xCCFFFFFF), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            LazyRow(state = epRowState, horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                                items(eps.size, key = { "ep_${eps[it].cid}_$it" }) { i ->
                                    val ep = eps[i]
                                    OndaFocusPill(
                                        "P${ep.page} ${ep.partTitle.take(14)}",
                                        active = (i == curEp),
                                        modifier = if (i == curEp) Modifier.focusRequester(subPanelFirstFocus) else Modifier
                                    ) {
                                        ui.activeEpIdx = i
                                        activeSubPanel = ""
                                        ui.menuDrawerOpen = false
                                        runCatching { ui.rootFocus.requestFocus() }
                                    }
                                }
                            }
                        }
                        "more" -> {
                            val upMid = ui.detail?.authorMid ?: curCard?.authorMid ?: 0L
                            val upName = ui.detail?.authorName ?: curCard?.authorName.orEmpty()
                            Text("更多播控与弹幕偏好（含多项选择的项目点击弹出竖向抽屉）", color = Color(0xCCFFFFFF), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                                if (curCard?.isLive != true) {
                                    item {
                                        OndaFocusPill("从头播放", modifier = Modifier.focusRequester(subPanelFirstFocus)) {
                                            verticalPickerKey = ""; activeSubPanel = ""; ui.menuDrawerOpen = false
                                            ui.restartPromptJob?.cancel(); ui.restartPromptVisible = false
                                            playerHost.seekTo(0L); ui.currentPosMs = 0L
                                            if (!playerState.isPlaying) playerHost.setPlaying(true)
                                            ui.showToast("已从头开始播放")
                                        }
                                    }
                                    item {
                                        OndaFocusPill("视频详情 / 简介") {
                                            verticalPickerKey = ""; activeSubPanel = ""; ui.menuDrawerOpen = false; ui.detailSheetOpen = true
                                        }
                                    }
                                }
                                if (upMid > 0L) {
                                    item {
                                        OndaFocusPill("UP 主：${upName.take(8)}", modifier = if (curCard?.isLive == true) Modifier.focusRequester(subPanelFirstFocus) else Modifier) {
                                            verticalPickerKey = ""; activeSubPanel = ""; ui.menuDrawerOpen = false
                                            onOpenUpSpace(upMid, upName, curCard?.bvid.orEmpty())
                                        }
                                    }
                                }
                                if (curCard?.isLive != true && curCard?.isPgc != true) {
                                    item {
                                        OndaFocusPill("AI 视频解读") {
                                            verticalPickerKey = ""; activeSubPanel = ""; ui.menuDrawerOpen = false; ui.aiSummaryOpen = true
                                            val cBvid = ui.detail?.bvid?.ifBlank { curCard?.bvid.orEmpty() } ?: curCard?.bvid.orEmpty()
                                            val cCid = ui.activeCid
                                            if (cCid <= 0L || cBvid.isBlank()) {
                                                ui.aiSummaryLoading = false
                                                ui.aiSummary = BiliAiSummary("", emptyList(), "视频信息仍在加载中，请稍后重试")
                                            } else if (ui.aiSummaryCid != cCid || ui.aiSummary == null) {
                                                aiSummaryJob[0]?.cancel()
                                                ui.aiSummaryLoading = true; ui.aiSummaryCid = cCid
                                                aiSummaryJob[0] = scope.launch {
                                                    val ck = app.preferences.settings.value.buildCookieHeader()
                                                    val sum = BiliPlayerExtras.fetchAiSummary(app.httpClient, cBvid, cCid, upMid, ck)
                                                    if (ui.activeCid == cCid) {
                                                        ui.aiSummary = sum
                                                        ui.aiSummaryLoading = false
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                item {
                                    val sleepLbl = when (settings.sleepTimerMinutes) { -1 -> "播完本集"; 0 -> "关"; else -> "${settings.sleepTimerMinutes}分" }
                                    OndaFocusPill("定时：$sleepLbl ▸", active = settings.sleepTimerMinutes != 0 || verticalPickerKey == "sleep", modifier = Modifier.focusRequester(sleepFocus)) {
                                        verticalPickerKey = if (verticalPickerKey == "sleep") "" else "sleep"
                                    }
                                }
                                item {
                                    OndaFocusPill("比例：${settings.aspectMode.label} ▸", active = verticalPickerKey == "aspect", modifier = Modifier.focusRequester(aspectFocus)) {
                                        verticalPickerKey = if (verticalPickerKey == "aspect") "" else "aspect"
                                    }
                                }
                                item {
                                    OndaFocusPill("解码：${settings.effectiveCodecPref.label} ▸", active = verticalPickerKey == "codec", modifier = Modifier.focusRequester(codecFocus)) {
                                        verticalPickerKey = if (verticalPickerKey == "codec") "" else "codec"
                                    }
                                }
                                if (ui.subtitleTracks.isNotEmpty()) {
                                    item {
                                        val curSubLabel = if (!settings.subtitleEnabled) "关" else ui.subtitleTrackLabel.ifBlank { "开" }
                                        OndaFocusPill("字幕：$curSubLabel", active = settings.subtitleEnabled) {
                                            if (!settings.subtitleEnabled) {
                                                ui.activeSubtitleIdx = 0
                                                val tr = ui.subtitleTracks[0]
                                                ui.subtitleTrackLabel = tr.lanDoc
                                                ui.subtitleCues = emptyList()
                                                app.preferences.update { it.copy(subtitleEnabled = true) }
                                                // OndaPlayerScreen's LaunchedEffect fetches cues when subtitleEnabled becomes true and subtitleCues is empty
                                            } else if (ui.activeSubtitleIdx + 1 < ui.subtitleTracks.size) {
                                                ui.activeSubtitleIdx++
                                                val tr = ui.subtitleTracks[ui.activeSubtitleIdx]
                                                ui.subtitleTrackLabel = tr.lanDoc
                                                subtitleFetchJob[0]?.cancel()
                                                val cidSnap = ui.activeCid
                                                val idxSnap = ui.activeSubtitleIdx
                                                subtitleFetchJob[0] = scope.launch {
                                                    val cues = BiliPlayerExtras.fetchSubtitleCues(app.httpClient, tr.url)
                                                    if (ui.activeCid == cidSnap && ui.activeSubtitleIdx == idxSnap) ui.subtitleCues = cues
                                                }
                                            } else {
                                                subtitleFetchJob[0]?.cancel()
                                                app.preferences.update { it.copy(subtitleEnabled = false) }
                                            }
                                        }
                                    }
                                }
                                item {
                                    OndaFocusPill("人像防挡：${if (settings.danmakuAntiBlock) "开" else "关"}", active = settings.danmakuAntiBlock) {
                                        app.preferences.update { it.copy(danmakuAntiBlock = !it.danmakuAntiBlock) }
                                    }
                                }
                                item {
                                    val areaLabel = when { settings.danmakuAreaRatio <= 0.30f -> "1/4屏"; settings.danmakuAreaRatio <= 0.55f -> "半屏"; settings.danmakuAreaRatio <= 0.80f -> "3/4屏"; else -> "全屏" }
                                    OndaFocusPill("弹幕占屏：$areaLabel ▸", active = verticalPickerKey == "area", modifier = Modifier.focusRequester(areaFocus)) {
                                        verticalPickerKey = if (verticalPickerKey == "area") "" else "area"
                                    }
                                }
                                item {
                                    val aiLabel = if (settings.danmakuAiLevel == 0) "关" else "${settings.danmakuAiLevel}级"
                                    OndaFocusPill("云屏蔽：$aiLabel ▸", active = settings.danmakuAiLevel > 0 || verticalPickerKey == "ai", modifier = Modifier.focusRequester(aiFocus)) {
                                        verticalPickerKey = if (verticalPickerKey == "ai") "" else "ai"
                                    }
                                }
                                item {
                                    if (fromUpSpace) {
                                        OndaFocusPill("连播：${settings.upBingeMode.shortLabel}", active = settings.upBingeMode != UpBingeMode.OFF) {
                                            val all = UpBingeMode.entries
                                            val next = all[(all.indexOf(settings.upBingeMode) + 1) % all.size]
                                            app.preferences.update { it.copy(upBingeMode = next) }
                                        }
                                    } else {
                                        OndaFocusPill("自动连播：${if (settings.autoPlayNext) "开" else "关"}", active = settings.autoPlayNext) {
                                            app.preferences.update { it.copy(autoPlayNext = !it.autoPlayNext) }
                                        }
                                    }
                                }
                                item {
                                    OndaFocusPill("极客浮窗：${if (settings.showPlayerStats) "开" else "关"}", active = settings.showPlayerStats) {
                                        app.preferences.update { it.copy(showPlayerStats = !it.showPlayerStats) }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Primary Apple tvOS Frosted Glass Single-Row Quick Control Dock
            Column(
                Modifier
                    .fillMaxWidth()
                    .tvOsGlassSurface(RoundedCornerShape(24.dp), dark = true)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        ui.displayTitleWithPart.ifBlank { "播放控制" },
                        color = Color(0xFFE4E7ED),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    val mbps = playerHost.estimatedBandwidthBps() / 1_000_000.0
                    val hintText = if (mbps > 0.1) String.format(java.util.Locale.US, "%.1f Mbps · 下键/返回收起", mbps) else "左右选功能 · 下键/返回收起"
                    Text(hintText, color = Color(0x99FFFFFF), fontSize = 12.sp, modifier = Modifier.padding(start = 12.dp))
                }

                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (curCard?.isLive == true) {
                        item {
                            OndaFocusPill(
                                if (settings.liveDanmakuWaterfall) "弹幕：瀑布流" else "弹幕：滚屏",
                                active = true,
                                modifier = Modifier.focusRequester(ui.drawerFirstFocus)
                            ) {
                                val nextWf = !settings.liveDanmakuWaterfall
                                app.preferences.update { it.copy(liveDanmakuWaterfall = nextWf) }
                                ui.showToast(if (nextWf) "已切换为瀑布流弹幕" else "已切换为滚动弹幕")
                            }
                        }
                        item {
                            val qLabel = curStream?.displayLabel ?: settings.qualityPref.label
                            OndaFocusPill("清晰度：$qLabel", active = activeSubPanel == "quality") {
                                verticalPickerKey = ""; activeSubPanel = if (activeSubPanel == "quality") "" else "quality"
                            }
                        }
                        item {
                            OndaFocusPill("刷新直播流") {
                                val roomId = curCard.liveRoomId
                                if (roomId > 0L) {
                                    ui.menuDrawerOpen = false
                                    ui.showToast("正在重新拉取直播流...")
                                    scope.launch {
                                        app.apiClient.fetchLivePlayBundle(roomId, settings.qualityPref)
                                            .onSuccess { fresh ->
                                                if (ui.curCard?.liveRoomId == roomId && fresh.isNotEmpty()) {
                                                    ui.streams = fresh
                                                    ui.activeStreamIdx = 0
                                                    ui.activeBackupIdx = 0
                                                    playerHost.playLiveStream(fresh[0], 0)
                                                }
                                            }
                                            .onFailure {
                                                ui.showToast("刷新失败：${it.message}")
                                                ui.streams.getOrNull(ui.activeStreamIdx)?.let { opt ->
                                                    playerHost.playLiveStream(opt, ui.activeBackupIdx)
                                                }
                                            }
                                    }
                                }
                            }
                        }
                        item {
                            OndaFocusPill("更多", active = activeSubPanel == "more", modifier = Modifier.focusRequester(moreBtnFocus)) {
                                verticalPickerKey = ""; activeSubPanel = if (activeSubPanel == "more") "" else "more"
                            }
                        }
                    } else {
                        item {
                            val rc2 = ui.detail?.replyCount ?: 0L
                            val cmLbl2 = if (rc2 >= 10_000L) String.format(java.util.Locale.US, "评论 %.1f万", rc2 / 10_000f) else if (rc2 > 0L) "评论 $rc2" else "评论"
                            OndaFocusPill(
                                cmLbl2,
                                active = true,
                                modifier = Modifier.focusRequester(ui.drawerFirstFocus)
                            ) {
                                verticalPickerKey = ""; activeSubPanel = ""
                                ui.menuDrawerOpen = false
                                ui.commentDrawerOpen = true
                            }
                        }
                        if (curCard?.isPgc != true && curCard?.bvid?.isNotBlank() == true) {
                            item {
                                OndaFocusPill("不感兴趣") {
                                    val bv = curCard.bvid
                                    app.preferences.update { st ->
                                        st.copy(dislikedBvids = (listOf(bv) + st.dislikedBvids).distinct().take(120))
                                    }
                                    verticalPickerKey = ""; activeSubPanel = ""
                                    ui.menuDrawerOpen = false
                                    val disSet = app.preferences.settings.value.dislikedBvids.toHashSet() + bv
                                    val nextPlayable = if (fromUpSpace && settings.upBingeMode == UpBingeMode.ASCENDING) {
                                        ((ui.currentIdx - 1) downTo 0).firstOrNull {
                                            val b = ui.queue[it].bvid; b.isBlank() || b !in disSet
                                        } ?: -1
                                    } else {
                                        findNextNonDislikedIndex(ui.queue, ui.currentIdx, disSet)
                                    }
                                    if (nextPlayable >= 0) {
                                        ui.showToast("已标记不感兴趣，已切换下一条")
                                        ui.activeEpIdx = 0
                                        ui.currentIdx = nextPlayable
                                    } else {
                                        ui.showToast("已标记不感兴趣")
                                        val cNow = ui.curCard
                                        onExit(OndaExitTarget(bv, cNow?.liveRoomId ?: 0L, cNow?.epId ?: 0L))
                                    }
                                }
                            }
                        }
                        if (!ui.detail?.ugcSeasonEpisodes.isNullOrEmpty()) {
                            item {
                                OndaFocusPill("合集 (${ui.detail?.ugcSeasonEpisodes?.size ?: 0})") {
                                    verticalPickerKey = ""; activeSubPanel = ""
                                    ui.menuDrawerOpen = false
                                    ui.collectionSheetOpen = true
                                }
                            }
                        }
                        if (curCard?.isPgc != true) {
                            item {
                                OndaFocusPill(if (ui.liked) "已赞" else "点赞", active = ui.liked) {
                                    val bvid = curCard?.bvid ?: return@OndaFocusPill
                                    val nextLike = !ui.liked
                                    scope.launch {
                                        app.apiClient.likeVideo(bvid, nextLike)
                                            .onSuccess {
                                                if (ui.curCard?.bvid == bvid) {
                                                    ui.liked = nextLike
                                                    if (nextLike) ui.disliked = false
                                                }
                                                if (nextLike) {
                                                    app.preferences.update { st -> st.copy(dislikedBvids = st.dislikedBvids.filter { it != bvid }) }
                                                }
                                                ui.showToast(if (nextLike) "已点赞" else "已取消点赞")
                                            }
                                            .onFailure { ui.showToast(it.message ?: "操作失败") }
                                    }
                                }
                            }
                            item {
                                OndaFocusPill(if (ui.disliked) "已踩" else "点踩", active = ui.disliked) {
                                    val bvid = curCard?.bvid ?: return@OndaFocusPill
                                    val nextDislike = !ui.disliked
                                    scope.launch {
                                        app.apiClient.dislikeVideo(bvid, nextDislike)
                                            .onSuccess {
                                                if (ui.curCard?.bvid == bvid) {
                                                    ui.disliked = nextDislike
                                                    if (nextDislike) ui.liked = false
                                                }
                                                app.preferences.update { st ->
                                                    st.copy(
                                                        dislikedBvids = if (nextDislike) {
                                                            (listOf(bvid) + st.dislikedBvids.filter { it != bvid }).take(120)
                                                        } else {
                                                            st.dislikedBvids.filter { it != bvid }
                                                        }
                                                    )
                                                }
                                                ui.showToast(if (nextDislike) "已点踩" else "已取消点踩")
                                            }
                                            .onFailure { ui.showToast(it.message ?: "点踩失败") }
                                    }
                                }
                            }
                            item {
                                OndaFocusPill(if (ui.coinCount > 0) "已投币" else "投币", active = ui.coinCount > 0) {
                                    verticalPickerKey = ""; activeSubPanel = ""; ui.menuDrawerOpen = false
                                    if (ui.coinCount >= 2) ui.showToast("该视频已投满 2 枚硬币") else ui.coinDialogOpen = true
                                }
                            }
                            item {
                                OndaFocusPill(if (ui.favoured) "已收藏" else "收藏", active = ui.favoured) {
                                    verticalPickerKey = ""; activeSubPanel = ""; ui.menuDrawerOpen = false; ui.favDialogOpen = true
                                }
                            }
                        }
                        item {
                            val qLabel = curStream?.displayLabel ?: settings.qualityPref.label
                            OndaFocusPill("画质：$qLabel", active = activeSubPanel == "quality") {
                                verticalPickerKey = ""; activeSubPanel = if (activeSubPanel == "quality") "" else "quality"
                            }
                        }
                        item {
                            OndaFocusPill("倍速 ${settings.playbackSpeed}x", active = activeSubPanel == "speed") {
                                verticalPickerKey = ""; activeSubPanel = if (activeSubPanel == "speed") "" else "speed"
                            }
                        }
                        item {
                            OndaFocusPill("弹幕：${if (settings.danmakuEnabled) "开" else "关"}", active = settings.danmakuEnabled) {
                                app.preferences.update { it.copy(danmakuEnabled = !it.danmakuEnabled) }
                            }
                        }
                        if ((ui.detail?.pages?.size ?: 0) > 1) {
                            item {
                                OndaFocusPill("选集 (${ui.detail?.pages?.size})", active = activeSubPanel == "episodes") {
                                    verticalPickerKey = ""; activeSubPanel = if (activeSubPanel == "episodes") "" else "episodes"
                                }
                            }
                        }
                        item {
                            OndaFocusPill("更多", active = activeSubPanel == "more", modifier = Modifier.focusRequester(moreBtnFocus)) {
                                verticalPickerKey = ""; activeSubPanel = if (activeSubPanel == "more") "" else "more"
                            }
                        }
                    }
                }
            }
        }
    }
}
