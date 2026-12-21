package com.poixtig.onda.ui.player
import com.poixtig.onda.data.api.*

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.poixtig.onda.OndaApp
import com.poixtig.onda.player.OndaPlayerHost
import com.poixtig.onda.ui.components.OndaFocusPill
import com.poixtig.onda.ui.components.OndaInlineWaveLoader
import com.poixtig.onda.ui.theme.LocalOndaPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun OndaPlayerSheetOverlays(
    ui: OndaPlayerUiState,
    app: OndaApp,
    playerHost: OndaPlayerHost,
    isBackgrounded: Boolean,
    scope: CoroutineScope
) {
    val ctx = LocalContext.current
    val p = LocalOndaPalette.current
    val curCard = ui.curCard

    if (ui.coinDialogOpen) {
        val aidNow = ui.detail?.aid ?: curCard?.aid ?: 0L
        OndaCoinDialog(
            currentCoins = ui.coinCount,
            onConfirm = { mult, selLike ->
                ui.coinDialogOpen = false
                if (aidNow <= 0L) { ui.showToast("无法获取视频信息"); return@OndaCoinDialog }
                scope.launch {
                    app.apiClient.coinVideo(aidNow, mult, selLike)
                        .onSuccess { msg ->
                            val curAid = ui.detail?.aid ?: ui.curCard?.aid ?: 0L
                            if (curAid == aidNow) {
                                ui.coinCount = (ui.coinCount + mult).coerceAtMost(2)
                                if (selLike) ui.liked = true
                            }
                            ui.showToast(msg)
                        }
                        .onFailure { ui.showToast(it.message ?: "投币失败") }
                }
            },
            onDismiss = { ui.coinDialogOpen = false }
        )
    }

    if (ui.favDialogOpen) {
        val aidNow = ui.detail?.aid ?: curCard?.aid ?: 0L
        OndaFavPickerDialog(
            app = app,
            aid = aidNow,
            onSaved = { isFavNow, msg ->
                ui.favDialogOpen = false
                val curAid = ui.detail?.aid ?: ui.curCard?.aid ?: 0L
                if (curAid == aidNow) ui.favoured = isFavNow
                ui.showToast(msg)
            },
            onDismiss = { ui.favDialogOpen = false }
        )
    }

    if (ui.pagePickerOpen && (ui.detail?.pages?.size ?: 0) > 1) {
        val pages = ui.detail!!.pages
        val curPageIdx = ui.activeEpIdx.coerceIn(0, pages.lastIndex)
        val pageListState = rememberLazyListState(initialFirstVisibleItemIndex = (curPageIdx - 2).coerceAtLeast(0))
        val pgFocus = remember(curPageIdx) { FocusRequester() }
        LaunchedEffect(ui.pagePickerOpen, curPageIdx) {
            runCatching { pageListState.scrollToItem((curPageIdx - 2).coerceAtLeast(0)) }
            repeat(16) {
                delay(30)
                if (runCatching { pgFocus.requestFocus(); true }.getOrDefault(false)) return@LaunchedEffect
            }
        }
        BackHandler(enabled = !isBackgrounded) { ui.pagePickerOpen = false; runCatching { ui.rootFocus.requestFocus() } }
        Box(Modifier.fillMaxSize().background(Color(0xCC0A0C12)), contentAlignment = Alignment.Center) {
            Column(
                Modifier.fillMaxWidth(0.72f).fillMaxHeight(0.74f)
                    .background(Color(0xF5141720), RoundedCornerShape(18.dp))
                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(18.dp))
                    .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("分P选集 (当前 P${curPageIdx + 1}/${pages.size})", color = Color(0xFFE4E7ED), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    OndaFocusPill("关闭") { ui.pagePickerOpen = false; runCatching { ui.rootFocus.requestFocus() } }
                }
                LazyColumn(state = pageListState, verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    items(pages.size, key = { "page_${pages[it].cid}_$it" }) { pIdx ->
                        val pg = pages[pIdx]
                        val isCur = (pIdx == curPageIdx)
                        var f by remember { mutableStateOf(false) }
                        Row(
                            (if (isCur) Modifier.focusRequester(pgFocus) else Modifier)
                                .fillMaxWidth()
                                .background(if (f) p.pink else if (isCur) p.accent.copy(alpha = 0.20f) else Color(0xFF1C202B), RoundedCornerShape(10.dp))
                                .border(1.dp, if (f) Color(0xFFE4E7ED) else if (isCur) p.pink else Color(0x22FFFFFF), RoundedCornerShape(10.dp))
                                .onFocusChanged { f = it.isFocused }
                                .focusable()
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                                        ui.activeEpIdx = pIdx
                                        ui.pagePickerOpen = false
                                        runCatching { ui.rootFocus.requestFocus() }
                                        true
                                    } else false
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "P${pg.page}  ${pg.partTitle.ifBlank { "第 ${pg.page} 集" }}",
                                color = Color(0xFFE4E7ED), fontSize = 13.5.sp, fontWeight = if (isCur || f) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                            )
                            Text(
                                if (isCur) "播放中" else formatTime(pg.durationSec * 1000L),
                                color = if (f) Color(0xFFE4E7ED) else if (isCur) p.pink else Color(0xAAFFFFFF),
                                fontSize = 12.sp, fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }

    AnimatedVisibility(
        visible = ui.collectionSheetOpen && ui.detail?.ugcSeasonEpisodes?.isNotEmpty() == true,
        enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.92f, animationSpec = spring(0.84f, 440f)),
        exit = fadeOut(tween(130)) + scaleOut(targetScale = 0.94f, animationSpec = tween(130)),
        modifier = Modifier.fillMaxSize()
    ) {
        val eps = ui.detail?.ugcSeasonEpisodes.orEmpty()
        if (eps.isEmpty()) return@AnimatedVisibility
        val colTitle = ui.detail?.ugcSeasonTitle.orEmpty().ifBlank { "视频合集" }
        val curBvidNow = ui.curCard?.bvid.orEmpty()
        val curEpIdx = eps.indexOfFirst { it.bvid == curBvidNow }.coerceAtLeast(0)
        val colListState = rememberLazyListState(initialFirstVisibleItemIndex = (curEpIdx - 1).coerceAtLeast(0))
        val colFocus = remember(curEpIdx) { FocusRequester() }
        LaunchedEffect(ui.collectionSheetOpen, curEpIdx) {
            runCatching { colListState.scrollToItem((curEpIdx - 1).coerceAtLeast(0)) }
            repeat(16) {
                delay(30)
                if (runCatching { colFocus.requestFocus(); true }.getOrDefault(false)) return@LaunchedEffect
            }
        }
        BackHandler(enabled = !isBackgrounded) { ui.collectionSheetOpen = false; runCatching { ui.rootFocus.requestFocus() } }
        Box(Modifier.fillMaxSize().background(Color(0xCC0A0C12)), contentAlignment = Alignment.Center) {
            Column(
                Modifier.fillMaxWidth(0.76f).fillMaxHeight(0.80f)
                    .background(Color(0xF5141720), RoundedCornerShape(18.dp))
                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(18.dp))
                    .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("合集 · $colTitle (${curEpIdx + 1}/${eps.size})", color = Color(0xFFE4E7ED), fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    OndaFocusPill("关闭") { ui.collectionSheetOpen = false; runCatching { ui.rootFocus.requestFocus() } }
                }
                LazyColumn(
                    state = colListState,
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(eps.size, key = { "col_${eps[it].bvid}_${eps[it].cid}_$it" }) { eIdx ->
                        val epCard = eps[eIdx]
                        val isCur = epCard.bvid == curBvidNow
                        var f by remember { mutableStateOf(false) }
                        val thumbReq = remember(epCard.coverUrl) {
                            ImageRequest.Builder(ctx)
                                .data(epCard.coverUrl)
                                .size(240, 136)
                                .bitmapConfig(Bitmap.Config.RGB_565)
                                .crossfade(false)
                                .build()
                        }
                        Row(
                            (if (eIdx == curEpIdx) Modifier.focusRequester(colFocus) else Modifier)
                                .fillMaxWidth()
                                .background(if (f) p.pink else if (isCur) p.accent.copy(alpha = 0.20f) else Color(0xFF1C202B), RoundedCornerShape(11.dp))
                                .border(1.2.dp, if (f) Color(0xFFE4E7ED) else if (isCur) p.pink else Color(0x22FFFFFF), RoundedCornerShape(11.dp))
                                .onFocusChanged { f = it.isFocused }
                                .focusable()
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                                        ui.queue = eps
                                        ui.currentIdx = eIdx
                                        ui.activeEpIdx = 0
                                        ui.collectionSheetOpen = false
                                        true
                                    } else false
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.width(116.dp).height(65.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(Color(0xFF252A36))
                            ) {
                                if (epCard.coverUrl.isNotBlank()) {
                                    AsyncImage(
                                        model = thumbReq,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                if (epCard.durationSec > 0L) {
                                    Text(
                                        formatTime(epCard.durationSec * 1000L),
                                        color = Color(0xFFE4E7ED),
                                        fontSize = 12.sp,
                                        modifier = Modifier.align(Alignment.BottomEnd)
                                            .padding(4.dp)
                                            .background(Color(0xB8000000), RoundedCornerShape(4.dp))
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    )
                                }
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "${eIdx + 1}. ${epCard.title}",
                                    color = Color(0xFFE4E7ED),
                                    fontSize = 13.5.sp,
                                    lineHeight = 18.sp,
                                    fontWeight = if (isCur || f) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (epCard.viewCount > 0L) {
                                        val vText = if (epCard.viewCount >= 10_000L) String.format(java.util.Locale.US, "%.1f万播放", epCard.viewCount / 10_000.0) else "${epCard.viewCount}播放"
                                        Text(vText, color = if (f) Color(0xE6FFFFFF) else Color(0x99FFFFFF), fontSize = 12.sp)
                                    }
                                    if (isCur) {
                                        Text("播放中", color = if (f) Color(0xFFE4E7ED) else p.pink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    AnimatedVisibility(
        visible = ui.commentDrawerOpen,
        enter = fadeIn(tween(180)) + slideInHorizontally(animationSpec = spring(0.88f, 460f)) { it / 2 } + scaleIn(initialScale = 0.96f, animationSpec = spring(0.88f, 460f)),
        exit = fadeOut(tween(140)) + slideOutHorizontally(animationSpec = tween(150)) { it / 2 } + scaleOut(targetScale = 0.97f, animationSpec = tween(150)),
        modifier = Modifier.fillMaxSize()
    ) {
        val aidNow = ui.detail?.aid ?: curCard?.aid ?: 0L
        val bvidNow = ui.detail?.bvid?.ifBlank { curCard?.bvid.orEmpty() } ?: curCard?.bvid.orEmpty()
        OndaCommentDrawer(app = app, aid = aidNow, bvid = bvidNow, initialTotalCount = ui.detail?.replyCount ?: 0L, commentCache = ui.commentPageCache, onDismiss = {
            ui.commentDrawerOpen = false
            scope.launch { delay(30); runCatching { ui.rootFocus.requestFocus() } }
        })
    }

    if (ui.chapterSheetOpen && ui.chapters.isNotEmpty()) {
        val curSecNow = ui.currentPosMs / 1000L
        val curChIdx = ui.chapters.indexOfLast { curSecNow >= it.fromSec }.coerceAtLeast(0)
        val chListState = rememberLazyListState(initialFirstVisibleItemIndex = (curChIdx - 2).coerceAtLeast(0))
        val chFocus = remember(curChIdx) { FocusRequester() }
        LaunchedEffect(ui.chapterSheetOpen, curChIdx) {
            runCatching { chListState.scrollToItem((curChIdx - 2).coerceAtLeast(0)) }
            repeat(12) {
                delay(30)
                if (runCatching { chFocus.requestFocus(); true }.getOrDefault(false)) return@LaunchedEffect
            }
        }
        BackHandler(enabled = !isBackgrounded) { ui.chapterSheetOpen = false; runCatching { ui.rootFocus.requestFocus() } }
        Box(Modifier.fillMaxSize().background(Color(0xCC0A0C12)), contentAlignment = Alignment.Center) {
            Column(
                Modifier.fillMaxWidth(0.62f).fillMaxHeight(0.72f)
                    .background(Color(0xF5141720), RoundedCornerShape(18.dp))
                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(18.dp))
                    .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("视频章节看点 (${ui.chapters.size})", color = Color(0xFFE4E7ED), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    OndaFocusPill("关闭") { ui.chapterSheetOpen = false; runCatching { ui.rootFocus.requestFocus() } }
                }
                LazyColumn(state = chListState, verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    items(ui.chapters.size, key = { idx -> "ch_${ui.chapters[idx].fromSec}_$idx" }) { idx ->
                        val ch = ui.chapters[idx]
                        val isCur = idx == curChIdx
                        var f by remember { mutableStateOf(false) }
                        Row(
                            (if (isCur) Modifier.focusRequester(chFocus) else Modifier)
                                .fillMaxWidth()
                                .background(if (f) p.pink else if (isCur) p.accent.copy(alpha = 0.20f) else Color(0xFF1C202B), RoundedCornerShape(10.dp))
                                .border(1.dp, if (f) Color(0xFFE4E7ED) else if (isCur) p.pink else Color(0x22FFFFFF), RoundedCornerShape(10.dp))
                                .onFocusChanged { f = it.isFocused }
                                .focusable()
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                                        val targetMs = ch.fromSec * 1000L
                                        playerHost.seekTo(targetMs)
                                        ui.currentPosMs = targetMs
                                        playerHost.setPlaying(true)
                                        ui.danmakuViewRef?.syncClock(targetMs, true, playerHost.state.value.playbackSpeed)
                                        ui.chapterSheetOpen = false
                                        ui.showToast("已跳转至：${ch.title}")
                                        runCatching { ui.rootFocus.requestFocus() }
                                        true
                                    } else false
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(formatTime(ch.fromSec * 1000L), color = if (f) Color(0xFFE4E7ED) else Color(0xFF7CE8FF), fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                            Text(ch.title, color = Color(0xFFE4E7ED), fontSize = 14.sp, fontWeight = if (isCur || f) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }

    AnimatedVisibility(
        visible = ui.aiSummaryOpen,
        enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.92f, animationSpec = spring(0.84f, 440f)),
        exit = fadeOut(tween(130)) + scaleOut(targetScale = 0.94f, animationSpec = tween(130)),
        modifier = Modifier.fillMaxSize()
    ) {
        val aiCloseFocus = remember { FocusRequester() }
        val aiContentFocus = remember { FocusRequester() }
        val hasAiContent = !ui.aiSummaryLoading && ui.aiSummary != null && ui.aiSummary?.errorHint == null &&
            (ui.aiSummary!!.summary.isNotBlank() || ui.aiSummary!!.points.isNotEmpty())
        LaunchedEffect(ui.aiSummaryOpen, ui.aiSummaryLoading, hasAiContent) {
            delay(70)
            if (hasAiContent) {
                if (runCatching { aiContentFocus.requestFocus() }.isFailure) {
                    delay(80)
                    runCatching { aiContentFocus.requestFocus() }
                }
            } else {
                runCatching { aiCloseFocus.requestFocus() }
            }
        }
        BackHandler(enabled = !isBackgrounded) { ui.aiSummaryOpen = false; runCatching { ui.rootFocus.requestFocus() } }
        Box(Modifier.fillMaxSize().background(Color(0xCC0A0C12)), contentAlignment = Alignment.Center) {
            Column(
                Modifier.fillMaxWidth(0.72f).fillMaxHeight(0.76f)
                    .background(Color(0xF5141720), RoundedCornerShape(18.dp))
                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(18.dp))
                    .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("B 站官方 AI 视频解读", color = Color(0xFFE4E7ED), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    OndaFocusPill("关闭", modifier = Modifier.focusRequester(aiCloseFocus)) { ui.aiSummaryOpen = false; runCatching { ui.rootFocus.requestFocus() } }
                }
                when {
                    ui.aiSummaryLoading -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            OndaInlineWaveLoader("正在生成官方 AI 解读", isAiMode = true)
                        }
                    }
                    ui.aiSummary?.errorHint != null -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(ui.aiSummary!!.errorHint!!, color = Color(0xCCFFFFFF), fontSize = 14.sp)
                        }
                    }
                    !hasAiContent -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("该视频暂无可用的 AI 解读内容", color = Color(0xCCFFFFFF), fontSize = 14.sp)
                        }
                    }
                    else -> {
                        val sum = ui.aiSummary!!
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                            if (sum.summary.isNotBlank()) {
                                item(key = "ai_summary_head") {
                                    var sumF by remember { mutableStateOf(false) }
                                    Text(
                                        sum.summary,
                                        color = Color(0xF5FFFFFF),
                                        fontSize = 14.sp,
                                        lineHeight = 21.sp,
                                        modifier = Modifier.fillMaxWidth()
                                            .focusRequester(aiContentFocus)
                                            .onFocusChanged { sumF = it.isFocused }
                                            .focusable()
                                            .background(if (sumF) Color(0xFF262C3D) else Color(0xFF1C202B), RoundedCornerShape(10.dp))
                                            .border(if (sumF) 1.5.dp else 1.dp, if (sumF) p.pink else Color(0x22FFFFFF), RoundedCornerShape(10.dp))
                                            .padding(14.dp)
                                    )
                                }
                            }
                            items(sum.points.size, key = { idx -> "ai_pt_${sum.points[idx].timestampSec}_$idx" }) { idx ->
                                val pt = sum.points[idx]
                                var f by remember { mutableStateOf(false) }
                                Row(
                                    (if (idx == 0 && sum.summary.isBlank()) Modifier.focusRequester(aiContentFocus) else Modifier).fillMaxWidth()
                                        .background(if (f) p.pink else Color(0xFF1C202B), RoundedCornerShape(10.dp))
                                        .border(1.dp, if (f) Color(0xFFE4E7ED) else Color(0x22FFFFFF), RoundedCornerShape(10.dp))
                                        .onFocusChanged { f = it.isFocused }
                                        .focusable()
                                        .onPreviewKeyEvent { ev ->
                                            if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                                                val targetMs = pt.timestampSec * 1000L
                                                playerHost.seekTo(targetMs)
                                                ui.currentPosMs = targetMs
                                                playerHost.setPlaying(true)
                                                ui.danmakuViewRef?.syncClock(targetMs, true, playerHost.state.value.playbackSpeed)
                                                ui.aiSummaryOpen = false
                                                ui.showToast("已空降至 ${formatTime(targetMs)}")
                                                runCatching { ui.rootFocus.requestFocus() }
                                                true
                                            } else false
                                        }
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Text(formatTime(pt.timestampSec * 1000L), color = if (f) Color(0xFFE4E7ED) else Color(0xFF7CE8FF), fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                                    Text(pt.content, color = Color(0xFFE4E7ED), fontSize = 13.5.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
