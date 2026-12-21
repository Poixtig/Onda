package com.poixtig.onda.ui.player
import com.poixtig.onda.data.api.*

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.poixtig.onda.data.api.BiliPageEpisode
import com.poixtig.onda.ui.components.InteractIconType
import com.poixtig.onda.ui.components.OndaFocusPill
import com.poixtig.onda.ui.components.OndaInteractIconButton
import com.poixtig.onda.ui.theme.LocalOndaPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun OndaPlayerDetailSheet(
    ui: OndaPlayerUiState,
    app: OndaApp,
    scope: CoroutineScope,
    onOpenUpSpace: (Long, String, String) -> Unit
) {
    if (!ui.detailSheetOpen) return
    val ctx = LocalContext.current
    val p = LocalOndaPalette.current
    val curCard = ui.curCard
    val detail = ui.detail

    Box(Modifier.fillMaxSize().background(Color(0xC8000000)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.fillMaxWidth(0.84f).fillMaxHeight(0.86f)
                .background(p.surface, RoundedCornerShape(18.dp))
                .border(1.dp, p.border, RoundedCornerShape(18.dp))
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    detail?.title ?: curCard?.title.orEmpty(),
                    color = p.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val upMid = detail?.authorMid ?: curCard?.authorMid ?: 0L
                    val upName = detail?.authorName ?: curCard?.authorName.orEmpty()
                    if (upMid > 0L) {
                        OndaFocusPill("进入 UP 主主页") {
                            ui.detailSheetOpen = false
                            onOpenUpSpace(upMid, upName, curCard?.bvid.orEmpty())
                        }
                    }
                    OndaFocusPill("关闭", active = true, modifier = Modifier.focusRequester(ui.detailFirstFocus)) {
                        ui.detailSheetOpen = false
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("UP：${detail?.authorName ?: curCard?.authorName.orEmpty()}", color = p.pink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                if (!detail?.tname.isNullOrBlank()) Text("分区：${detail!!.tname}", color = p.textSecondary, fontSize = 12.sp)
                if ((detail?.pubDate ?: 0L) > 0L) Text("发布：${formatDate(detail!!.pubDate)}", color = p.textSecondary, fontSize = 12.sp)
                Text("播放 ${formatStat(detail?.viewCount ?: curCard?.viewCount ?: 0L)}", color = p.textSecondary, fontSize = 12.sp)
                Text("点赞 ${formatStat(detail?.likeCount ?: 0L)}", color = p.textSecondary, fontSize = 12.sp)
                Text("投币 ${formatStat(detail?.coinCount ?: 0L)}", color = p.textSecondary, fontSize = 12.sp)
                Text("收藏 ${formatStat(detail?.favCount ?: 0L)}", color = p.textSecondary, fontSize = 12.sp)
            }
            if (curCard?.isPgc != true) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    OndaInteractIconButton(InteractIconType.LIKE, if (ui.liked) "已赞" else "点赞", ui.liked) {
                        val bvid = curCard?.bvid ?: return@OndaInteractIconButton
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
                    OndaInteractIconButton(InteractIconType.DISLIKE, if (ui.disliked) "已踩" else "点踩", ui.disliked) {
                        val bvid = curCard?.bvid ?: return@OndaInteractIconButton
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
                                    ui.showToast(if (nextDislike) "已点踩，将减少类似推荐" else "已取消点踩")
                                }
                                .onFailure { ui.showToast(it.message ?: "点踩失败") }
                        }
                    }
                    OndaInteractIconButton(InteractIconType.COIN, if (ui.coinCount > 0) "已投${ui.coinCount}币" else "投币", ui.coinCount > 0) {
                        if (ui.coinCount >= 2) ui.showToast("该视频已投满 2 枚硬币") else ui.coinDialogOpen = true
                    }
                    OndaInteractIconButton(InteractIconType.FAV, if (ui.favoured) "已收藏" else "收藏", ui.favoured) {
                        ui.favDialogOpen = true
                    }
                }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item(key = "detail_desc") {
                    val descScroll = rememberScrollState()
                    val descScrollJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
                    var descFocused by remember { mutableStateOf(false) }
                    Column(
                        Modifier.fillMaxWidth()
                            .onFocusChanged { descFocused = it.isFocused }
                            .focusable()
                            .onPreviewKeyEvent { ev ->
                                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (ev.nativeKeyEvent.keyCode) {
                                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                                        if (descScroll.value < descScroll.maxValue) {
                                            descScrollJob[0]?.cancel()
                                            descScrollJob[0] = scope.launch { descScroll.animateScrollBy(140f) }
                                            true
                                        } else false
                                    }
                                    KeyEvent.KEYCODE_DPAD_UP -> {
                                        if (descScroll.value > 0) {
                                            descScrollJob[0]?.cancel()
                                            descScrollJob[0] = scope.launch { descScroll.animateScrollBy(-140f) }
                                            true
                                        } else false
                                    }
                                    else -> false
                                }
                            }
                            .background(p.surfaceElevated, RoundedCornerShape(12.dp))
                            .border(if (descFocused) 2.dp else 1.dp, if (descFocused) p.pink else p.border, RoundedCornerShape(12.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("视频简介", color = if (descFocused) p.pink else p.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            if (descScroll.maxValue > 0) {
                                val pct = ((descScroll.value.toFloat() / descScroll.maxValue.coerceAtLeast(1)) * 100).toInt()
                                Text("↑/↓ 分段浏览简介 ($pct%)", color = p.pink, fontSize = 12.sp)
                            }
                        }
                        Box(Modifier.fillMaxWidth().heightIn(max = 150.dp).verticalScroll(descScroll)) {
                            Text(
                                detail?.desc?.ifBlank { "UP 主很懒，没有写简介~" } ?: "正在加载简介...",
                                color = p.textSecondary, fontSize = 13.sp, lineHeight = 20.sp
                            )
                        }
                    }
                }
                val eps: List<BiliPageEpisode> = detail?.pages.orEmpty()
                if (eps.size > 1) {
                    item(key = "detail_eps") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("分 P 选集 (${eps.size})", color = p.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                                itemsIndexed(eps, key = { i, ep -> "dep_${ep.cid}_$i" }) { i, ep ->
                                    OndaFocusPill("P${ep.page} ${ep.partTitle}", active = (i == ui.activeEpIdx)) {
                                        ui.activeEpIdx = i
                                        ui.detailSheetOpen = false
                                    }
                                }
                            }
                        }
                    }
                }
                if (ui.relatedVideos.isNotEmpty()) {
                    item(key = "detail_related") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("相关推荐 (${ui.relatedVideos.size})", color = p.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                itemsIndexed(ui.relatedVideos, key = { idx, item -> "drel_${item.bvid}_${item.cid}_$idx" }) { idx, item ->
                                    var rf by remember { mutableStateOf(false) }
                                    Column(
                                        Modifier.width(180.dp)
                                            .onFocusChanged { rf = it.isFocused }
                                            .focusable()
                                            .onPreviewKeyEvent { ev ->
                                                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                                                    ui.queue = ui.relatedVideos
                                                    ui.activeEpIdx = 0
                                                    ui.currentIdx = idx
                                                    ui.detailSheetOpen = false
                                                    true
                                                } else false
                                            }
                                            .background(p.surfaceElevated, RoundedCornerShape(10.dp))
                                            .border(if (rf) 2.5.dp else 1.dp, if (rf) p.pink else p.border, RoundedCornerShape(10.dp))
                                            .padding(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        AsyncImage(
                                            model = remember(item.coverUrl) { ImageRequest.Builder(ctx).data(item.coverUrl).size(300, 180).bitmapConfig(Bitmap.Config.RGB_565).crossfade(false).build() },
                                            contentDescription = null, contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 10f).clip(RoundedCornerShape(6.dp))
                                        )
                                        Text(item.title, color = if (rf) p.pink else p.textPrimary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 15.sp)
                                        Text(item.authorName, color = p.textSecondary, fontSize = 12.sp, maxLines = 1)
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
