package com.poixtig.onda.ui.player

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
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
import com.poixtig.onda.data.api.BiliVideoCard
import com.poixtig.onda.data.api.fetchLivePlayBundle
import com.poixtig.onda.data.prefs.OndaSettings
import com.poixtig.onda.player.OndaPlayerHost
import com.poixtig.onda.player.OndaPlayerState
import com.poixtig.onda.ui.components.OndaFocusPill
import com.poixtig.onda.ui.components.formatPubDate
import com.poixtig.onda.ui.theme.LocalOndaPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun BoxScope.OndaPlayerPauseBar(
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
    val ctx = LocalContext.current
    val p = LocalOndaPalette.current
    val curCard = ui.curCard
    val curStream = ui.curStream

    AnimatedVisibility(
        visible = ui.pausedBarVisible && !ui.menuDrawerOpen && !ui.detailSheetOpen,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
    ) {
        Column(
            Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xD90A0B0F), Color(0xF60A0B0F))))
                .padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(curCard?.title.orEmpty(), color = Color(0xFFE4E7ED), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (ui.currentPartLabel.isNotBlank()) {
                        Text(ui.currentPartLabel, color = p.pink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val pt = formatPubDate(ui.detail?.pubDate ?: curCard?.pubDate ?: 0L)
                    val meta = buildString {
                        append("UP：${ui.detail?.authorName ?: curCard?.authorName.orEmpty()}")
                        if (pt.isNotBlank()) append("  ·  发布于 $pt")
                        val vc = ui.detail?.viewCount ?: curCard?.viewCount ?: 0L
                        if (vc > 0L) append("  ·  播放 ${formatStat(vc)}")
                        val lc = ui.detail?.likeCount ?: 0L
                        if (lc > 0L) append("  ·  点赞 ${formatStat(lc)}")
                        if (ui.onlineTotal.isNotBlank() && curCard?.isLive != true) append("  ·  ${ui.onlineTotal} 人正在看")
                        val curChapNow = ui.chapters.lastOrNull { (ui.currentPosMs / 1000L) >= it.fromSec }?.title.orEmpty()
                        if (curChapNow.isNotBlank()) append("  ·  $curChapNow")
                    }
                    Text(meta, color = Color(0xCCFFFFFF), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    "${curStream?.displayLabel ?: settings.qualityPref.label} · ${settings.playbackSpeed}x",
                    color = p.pink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                )
            }
            val dur = playerState.durationMs.coerceAtLeast(1L)
            val ratio = (ui.currentPosMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(formatTime(ui.currentPosMs), color = Color(0xFFE4E7ED), fontSize = 12.sp)
                Box(Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x44FFFFFF))) {
                    Box(
                        Modifier.fillMaxSize()
                            .graphicsLayer {
                                scaleX = ratio
                                transformOrigin = TransformOrigin(0f, 0.5f)
                            }
                            .background(p.pink, RoundedCornerShape(3.dp))
                    )
                    if (ui.chapters.isNotEmpty() && dur > 1_000L) {
                        ui.chapters.forEach { ch ->
                            val f = ((ch.fromSec * 1000f) / dur.toFloat()).coerceIn(0.01f, 0.99f)
                            Row(Modifier.fillMaxSize()) {
                                Spacer(Modifier.weight(f))
                                Box(Modifier.width(2.dp).fillMaxHeight().background(Color(0xE6FFFFFF)))
                                Spacer(Modifier.weight((1f - f).coerceAtLeast(0.001f)))
                            }
                        }
                    }
                }
                Text(formatTime(dur), color = Color(0xCCFFFFFF), fontSize = 12.sp)
            }
            val isLiveNow = curCard?.isLive == true
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item {
                    OndaFocusPill(if (playerState.isPlaying) "收起" else "继续播放", active = true, modifier = Modifier.focusRequester(ui.pauseFirstFocus)) {
                        ui.pausedBarVisible = false
                        playerHost.setPlaying(true)
                        scope.launch { delay(30); runCatching { ui.rootFocus.requestFocus() } }
                    }
                }
                if (isLiveNow) {
                    item {
                        OndaFocusPill("清晰度：${curStream?.displayLabel ?: "原画"}") {
                            ui.pausedBarVisible = false
                            ui.menuDrawerOpen = true
                        }
                    }
                    item {
                        OndaFocusPill(if (settings.danmakuEnabled) "直播弹幕：开" else "直播弹幕：关", active = settings.danmakuEnabled) {
                            app.preferences.update { it.copy(danmakuEnabled = !it.danmakuEnabled) }
                        }
                    }
                    item {
                        OndaFocusPill(if (settings.liveDanmakuWaterfall) "弹幕样式：瀑布流" else "弹幕样式：滚屏") {
                            val nextWf = !settings.liveDanmakuWaterfall
                            app.preferences.update { it.copy(liveDanmakuWaterfall = nextWf) }
                            ui.showToast(if (nextWf) "已切换为左下角瀑布流弹幕" else "已切换为传统滚动弹幕")
                        }
                    }
                    item {
                        OndaFocusPill("刷新直播") {
                            val roomId = curCard?.liveRoomId ?: 0L
                            if (roomId > 0L) {
                                ui.pausedBarVisible = false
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
                    val liveUpMid = curCard?.authorMid ?: 0L
                    if (liveUpMid > 0L) {
                        item {
                            OndaFocusPill("主播空间") {
                                ui.pausedBarVisible = false
                                onOpenUpSpace(liveUpMid, curCard?.authorName.orEmpty(), curCard?.bvid.orEmpty())
                            }
                        }
                    }
                    if (ui.currentIdx > 0) item { OndaFocusPill("上一台") { ui.activeEpIdx = 0; ui.currentIdx-- } }
                    if (ui.currentIdx + 1 < ui.queue.size) item { OndaFocusPill("下一台") { ui.activeEpIdx = 0; ui.currentIdx++ } }
                    item { OndaFocusPill("直播设置") { ui.pausedBarVisible = false; ui.menuDrawerOpen = true } }
                } else {
                    val pagesList = ui.detail?.pages.orEmpty()
                    if (pagesList.size > 1) {
                        item {
                            OndaFocusPill("选集 P${ui.activeEpIdx + 1}/${pagesList.size}", active = true) {
                                ui.pausedBarVisible = false
                                ui.pagePickerOpen = true
                            }
                        }
                    }
                    if (ui.detail?.ugcSeasonEpisodes?.isNotEmpty() == true) {
                        item {
                            OndaFocusPill("合集 (${ui.detail!!.ugcSeasonEpisodes.size})") {
                                ui.pausedBarVisible = false
                                ui.collectionSheetOpen = true
                            }
                        }
                    }
                    if (ui.chapters.isNotEmpty()) {
                        item {
                            OndaFocusPill("看点 (${ui.chapters.size})") {
                                ui.pausedBarVisible = false
                                ui.chapterSheetOpen = true
                            }
                        }
                    }
                    item {
                        OndaFocusPill(if (settings.danmakuEnabled) "弹幕：开" else "弹幕：关", active = settings.danmakuEnabled) {
                            app.preferences.update { it.copy(danmakuEnabled = !it.danmakuEnabled) }
                        }
                    }
                    item {
                        val rc = ui.detail?.replyCount ?: 0L
                        val cmLbl = if (rc >= 10_000L) String.format(java.util.Locale.US, "评论 %.1f万", rc / 10_000f) else if (rc > 0L) "评论 $rc" else "评论"
                        OndaFocusPill(cmLbl) { ui.pausedBarVisible = false; ui.commentDrawerOpen = true }
                    }
                    if (curCard?.isPgc != true && curCard?.bvid?.isNotBlank() == true) {
                        item {
                            OndaFocusPill("不感兴趣") {
                                val bv = curCard.bvid
                                app.preferences.update { st ->
                                    st.copy(dislikedBvids = (listOf(bv) + st.dislikedBvids).distinct().take(120))
                                }
                                ui.pausedBarVisible = false
                                val disSet = app.preferences.settings.value.dislikedBvids.toHashSet() + bv
                                val nextPlayable = if (fromUpSpace && settings.upBingeMode == com.poixtig.onda.data.prefs.UpBingeMode.ASCENDING) {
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
                    item { OndaFocusPill("详情") { ui.pausedBarVisible = false; ui.detailSheetOpen = true } }
                    item { OndaFocusPill("更多设置") { ui.pausedBarVisible = false; ui.menuDrawerOpen = true } }
                }
            }

            // SmartTube-style Up-Next / Related Suggestions horizontal 16:9 rail
            val dislikedSet = settings.dislikedBvids.toHashSet()
            val upNextList: List<BiliVideoCard> = remember(ui.queue, ui.currentIdx, ui.detail?.ugcSeasonEpisodes, ui.relatedVideos, dislikedSet) {
                val tail = if (ui.currentIdx + 1 < ui.queue.size) {
                    ui.queue.subList(ui.currentIdx + 1, ui.queue.size)
                        .filter { it.bvid.isBlank() || it.bvid !in dislikedSet }
                        .take(10)
                } else emptyList()
                when {
                    tail.isNotEmpty() -> tail
                    !ui.detail?.ugcSeasonEpisodes.isNullOrEmpty() -> ui.detail!!.ugcSeasonEpisodes
                        .filter { it.bvid.isBlank() || it.bvid !in dislikedSet }
                        .take(10)
                    else -> ui.relatedVideos
                        .filter { it.bvid.isBlank() || it.bvid !in dislikedSet }
                        .take(10)
                }
            }
            if (!isLiveNow && upNextList.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    Text("接下来播放 · 按下键直接挑选", color = Color(0x99FFFFFF), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(upNextList.size, key = { i -> "upnext_${upNextList[i].bvid}_${upNextList[i].cid}_$i" }) { uIdx ->
                            val uCard = upNextList[uIdx]
                            var uf by remember { mutableStateOf(false) }
                            val uReq = remember(uCard.coverUrl) {
                                ImageRequest.Builder(ctx).data(uCard.coverUrl).size(240, 136).bitmapConfig(Bitmap.Config.RGB_565).crossfade(false).build()
                            }
                            Row(
                                Modifier.width(236.dp)
                                    .onFocusChanged { uf = it.isFocused }
                                    .focusable()
                                    .onPreviewKeyEvent { ev ->
                                        if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                                            val existIdx = if (uCard.bvid.isNotBlank()) ui.queue.indexOfFirst { it.bvid == uCard.bvid } else -1
                                            ui.pausedBarVisible = false
                                            if (existIdx >= 0) {
                                                ui.activeEpIdx = 0
                                                ui.currentIdx = existIdx
                                            } else {
                                                ui.queue = listOf(uCard) + upNextList.filter { uCard.bvid.isBlank() || it.bvid != uCard.bvid }
                                                ui.activeEpIdx = 0
                                                ui.currentIdx = 0
                                            }
                                            true
                                        } else false
                                    }
                                    .background(if (uf) com.poixtig.onda.ui.theme.LocalOndaPalette.current.accent.copy(alpha = 0.22f) else Color(0x26FFFFFF), RoundedCornerShape(9.dp))
                                    .border(if (uf) 1.8.dp else 0.8.dp, if (uf) p.pink else Color(0x24FFFFFF), RoundedCornerShape(9.dp))
                                    .padding(6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AsyncImage(
                                    model = uReq,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.width(86.dp).height(48.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF1F2430))
                                )
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(uCard.title, color = Color(0xFFE4E7ED), fontSize = 12.sp, lineHeight = 14.5.sp, fontWeight = if (uf) FontWeight.Bold else FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    if (uCard.authorName.isNotBlank()) {
                                        Text(uCard.authorName, color = Color(0x99FFFFFF), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
