package com.poixtig.onda.ui.space

import com.poixtig.onda.data.api.*

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.shadow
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
import com.poixtig.onda.data.api.BiliUpProfile
import com.poixtig.onda.data.api.BiliVideoCard
import com.poixtig.onda.ui.components.OndaFocusPill
import com.poixtig.onda.ui.components.tvOsGlassSurface
import com.poixtig.onda.ui.components.smoothScrollToTop
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Animatable
import com.poixtig.onda.ui.components.OndaSkeletonGrid
import com.poixtig.onda.ui.components.OndaVideoStatBar
import com.poixtig.onda.ui.components.formatPubDate
import com.poixtig.onda.ui.theme.LocalOndaPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class UpSortOrder(val label: String, val apiKey: String) {
    NEWEST("最新发布", "pubdate"),
    MOST_PLAYED("最多播放", "click"),
    OLDEST("最早发布", "oldest")
}

@Stable
class OndaUpSpaceState(val mid: Long) {
    var profile by mutableStateOf<BiliUpProfile?>(null)
    var sortOrder by mutableStateOf(UpSortOrder.NEWEST)
    var videos by mutableStateOf<List<BiliVideoCard>>(emptyList())
    var page by mutableIntStateOf(1)
    var totalCount by mutableIntStateOf(0)
    var loading by mutableStateOf(true)
    var loadingMore by mutableStateOf(false)
    var hasMore by mutableStateOf(true)
    var err by mutableStateOf<String?>(null)
    var loadedSortKey by mutableStateOf("")
    var lastClickedIndex by mutableIntStateOf(-1)
    var appliedInitialFocusBvid by mutableStateOf("")
    val gridState = LazyGridState()
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaUpSpaceScreen(
    app: OndaApp,
    upState: OndaUpSpaceState,
    initialName: String,
    focusBvid: String = "",
    onOpenPlayer: (List<BiliVideoCard>, Int) -> Unit,
    onBack: () -> Unit
) {
    val p = LocalOndaPalette.current
    val settings by app.preferences.settings.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val backFocus = remember { FocusRequester() }
    val sortRequesters = remember { UpSortOrder.entries.map { FocusRequester() } }
    var inVideoGrid by remember { mutableStateOf(false) }
    val cardRequesters = remember { mutableMapOf<Int, FocusRequester>() }
    val jumpSortJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    val loadMoreJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    var retryNonce by remember { mutableIntStateOf(0) }
    var loadMoreErr by remember { mutableStateOf<String?>(null) }
    val sortLandingPulse = remember { Animatable(0f) }

    DisposableEffect(Unit) {
        onDispose {
            jumpSortJob[0]?.cancel()
            loadMoreJob[0]?.cancel()
        }
    }

    fun jumpToSortBar() {
        jumpSortJob[0]?.cancel()
        jumpSortJob[0] = scope.launch {
            runCatching { upState.gridState.smoothScrollToTop() }
            inVideoGrid = false
            val activeIdx = UpSortOrder.entries.indexOf(upState.sortOrder).coerceAtLeast(0)
            runCatching { sortRequesters[activeIdx].requestFocus() }
            launch {
                sortLandingPulse.snapTo(0f)
                sortLandingPulse.animateTo(1f, tween(130, easing = FastOutSlowInEasing))
                sortLandingPulse.animateTo(0f, tween(210, easing = FastOutSlowInEasing))
            }
        }
    }

    // Two-step BACK: 1st BACK from video grid returns to top Sort Bar; 2nd BACK exits UP Space!
    BackHandler(enabled = true) {
        if (inVideoGrid || upState.gridState.firstVisibleItemIndex > 0) {
            jumpToSortBar()
        } else {
            onBack()
        }
    }

    val sortKey = "${upState.mid}|${upState.sortOrder.apiKey}"

    LaunchedEffect(sortKey, retryNonce) {
        loadMoreJob[0]?.cancel()
        loadMoreJob[0] = null
        upState.loadingMore = false
        loadMoreErr = null
        if (upState.profile == null) {
            launch { upState.profile = app.apiClient.fetchUpProfile(upState.mid).getOrNull() }
        }
        // Preserve already-loaded list & restore focus to focusBvid (when entering from video) or last-watched video!
        if (retryNonce == 0 && upState.loadedSortKey == sortKey && upState.videos.isNotEmpty()) {
            upState.loading = false
            if (focusBvid.isNotBlank() && upState.appliedInitialFocusBvid != focusBvid) {
                val bvidMatch = upState.videos.indexOfFirst { it.bvid == focusBvid }
                if (bvidMatch >= 0) upState.lastClickedIndex = bvidMatch
                upState.appliedInitialFocusBvid = focusBvid
            }
            val targetIdx = upState.lastClickedIndex.coerceIn(0, upState.videos.lastIndex)
            val vis = upState.gridState.layoutInfo.visibleItemsInfo.any { it.index == targetIdx }
            if (!vis) {
                runCatching { upState.gridState.scrollToItem((targetIdx - 4).coerceAtLeast(0)) }
            }
            repeat(16) {
                delay(30)
                val req = cardRequesters[targetIdx]
                if (req != null) {
                    val ok = runCatching { req.requestFocus(); true }.getOrDefault(false)
                    if (ok) return@LaunchedEffect
                }
            }
            runCatching { backFocus.requestFocus() }
            return@LaunchedEffect
        }
        upState.loading = true; upState.err = null; upState.page = 1; upState.hasMore = true; upState.videos = emptyList()
        val reqOrder = upState.sortOrder.apiKey
        app.apiClient.fetchUpVideos(upState.mid, 1, reqOrder, upState.totalCount)
            .onSuccess { (list, total) ->
                var combined = list
                var curPage = 1
                var finalTotal = total
                // If "oldest" hits a small trailing page (e.g. 144 % 20 = 4), immediately pull page 2 so the grid starts full!
                if (upState.sortOrder == UpSortOrder.OLDEST && combined.size < 12 && combined.size < finalTotal) {
                    app.apiClient.fetchUpVideos(upState.mid, 2, reqOrder, finalTotal).onSuccess { (more, t2) ->
                        finalTotal = maxOf(finalTotal, t2)
                        val seen = combined.map { it.bvid }.toHashSet()
                        val fresh = more.filter { it.bvid !in seen }
                        if (fresh.isNotEmpty()) {
                            combined = combined + fresh
                            curPage = 2
                        }
                    }
                }
                // If opened from a specific video (focusBvid), pull up to 3 extra pages to locate it automatically
                var matchedIdx = if (focusBvid.isNotBlank()) combined.indexOfFirst { it.bvid == focusBvid } else -1
                var extraTries = 0
                while (focusBvid.isNotBlank() && matchedIdx < 0 && extraTries < 3 && combined.size < finalTotal) {
                    extraTries++
                    val nextP = curPage + 1
                    val moreRes = app.apiClient.fetchUpVideos(upState.mid, nextP, reqOrder, finalTotal).getOrNull() ?: break
                    val (more, tNext) = moreRes
                    finalTotal = maxOf(finalTotal, tNext)
                    val seen = combined.map { it.bvid }.toHashSet()
                    val fresh = more.filter { it.bvid !in seen }
                    if (fresh.isEmpty()) break
                    combined = combined + fresh
                    curPage = nextP
                    matchedIdx = combined.indexOfFirst { it.bvid == focusBvid }
                }
                upState.videos = combined
                upState.page = curPage
                upState.totalCount = finalTotal
                upState.loadedSortKey = sortKey
                upState.lastClickedIndex = if (matchedIdx >= 0) matchedIdx else 0
                if (focusBvid.isNotBlank()) upState.appliedInitialFocusBvid = focusBvid
                upState.hasMore = combined.isNotEmpty() && (combined.size < finalTotal || (upState.sortOrder != UpSortOrder.OLDEST && list.size >= 20))
                if (combined.isEmpty()) upState.err = "该 UP 主暂无公开投稿"
            }
            .onFailure { upState.err = it.message ?: "加载投稿失败"; upState.hasMore = false }
        upState.loading = false
        val landIdx = upState.lastClickedIndex.coerceIn(0, (upState.videos.size - 1).coerceAtLeast(0))
        if (upState.videos.isNotEmpty()) {
            if (landIdx > 3) {
                runCatching { upState.gridState.scrollToItem((landIdx - 4).coerceAtLeast(0)) }
            }
            repeat(16) {
                delay(30)
                val req = cardRequesters[landIdx]
                if (req != null) {
                    val ok = runCatching { req.requestFocus(); true }.getOrDefault(false)
                    if (ok) return@LaunchedEffect
                }
            }
            runCatching { cardRequesters[0]?.requestFocus() ?: backFocus.requestFocus() }
        } else {
            delay(60)
            runCatching { backFocus.requestFocus() }
        }
    }

    fun loadMore() {
        if (upState.loading || upState.loadingMore || !upState.hasMore) return
        val reqSortKey = sortKey
        val curOrder = upState.sortOrder.apiKey
        val next = upState.page + 1
        upState.loadingMore = true
        loadMoreErr = null
        loadMoreJob[0]?.cancel()
        loadMoreJob[0] = scope.launch {
            try {
                app.apiClient.fetchUpVideos(upState.mid, next, curOrder, upState.totalCount)
                    .onSuccess { (more, total) ->
                        if (upState.loadedSortKey != reqSortKey || upState.sortOrder.apiKey != curOrder) return@onSuccess
                        upState.totalCount = maxOf(upState.totalCount, total)
                        val seen = upState.videos.map { it.bvid }.toHashSet()
                        val fresh = more.filter { it.bvid !in seen }
                        if (fresh.isNotEmpty()) {
                            upState.videos = upState.videos + fresh
                            upState.page = next
                            upState.hasMore = upState.videos.size < upState.totalCount
                        } else {
                            upState.hasMore = false
                        }
                    }
                    .onFailure { e ->
                        if (upState.loadedSortKey == reqSortKey && upState.sortOrder.apiKey == curOrder) {
                            loadMoreErr = e.message ?: "加载更多失败，按确认重试"
                        }
                    }
            } finally {
                if (upState.loadedSortKey == reqSortKey && upState.sortOrder.apiKey == curOrder) {
                    upState.loadingMore = false
                }
            }
        }
    }

    val nearBottom by remember {
        derivedStateOf {
            val last = upState.gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val total = upState.gridState.layoutInfo.totalItemsCount
            total > 0 && last >= total - 8
        }
    }
    LaunchedEffect(sortKey, nearBottom, upState.videos.size, loadMoreErr) {
        if (nearBottom && loadMoreErr == null) loadMore()
    }

    Column(
        Modifier.fillMaxSize().background(p.background)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_MENU) {
                    jumpToSortBar(); true
                } else false
            }
            .padding(horizontal = 28.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Mobile-inspired rich UP Space Profile Header
        Row(
            Modifier.fillMaxWidth()
                .onFocusChanged { if (it.hasFocus) inVideoGrid = false }
                .shadow(if (p.isDark) 0.dp else 4.dp, RoundedCornerShape(20.dp))
                .background(p.surface, RoundedCornerShape(20.dp))
                .border(1.dp, p.border, RoundedCornerShape(20.dp))
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            val avatarUrl = upState.profile?.faceUrl.orEmpty()
            if (avatarUrl.isNotBlank()) {
                AsyncImage(
                    model = remember(avatarUrl) { ImageRequest.Builder(ctx).data(avatarUrl).size(144, 144).bitmapConfig(Bitmap.Config.ARGB_8888).crossfade(false).build() },
                    contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.size(54.dp).clip(CircleShape).background(p.surfaceElevated).border(2.5.dp, p.pink, CircleShape)
                )
            } else {
                Box(
                    Modifier.size(54.dp).clip(CircleShape).background(p.surfaceElevated).border(2.5.dp, p.pink, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        (upState.profile?.name ?: initialName).take(1).ifBlank { "U" },
                        color = p.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold
                    )
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(upState.profile?.name ?: initialName.ifBlank { "UP 主空间" }, color = p.textPrimary, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    val lv = upState.profile?.level ?: 0
                    if (lv > 0) {
                        Box(Modifier.background(p.pink.copy(alpha = 0.16f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                            Text("LV$lv", color = p.pink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    val off = upState.profile?.officialTitle.orEmpty()
                    if (off.isNotBlank()) {
                        Text(off, color = p.blue, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    upState.profile?.let { prof ->
                        Text("粉丝 ${formatUpStat(prof.fansCount)}", color = p.pink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("关注 ${formatUpStat(prof.followingCount)}", color = p.textSecondary, fontSize = 13.sp)
                        Text("投稿 ${prof.archiveCount}", color = p.textSecondary, fontSize = 13.sp)
                    }
                }
                Text(
                    upState.profile?.sign?.ifBlank { "这个 UP 主还没有填写简介" } ?: "正在加载 UP 主资料...",
                    color = p.textSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            OndaFocusPill("返回", modifier = Modifier.focusRequester(backFocus)) { onBack() }
        }

        // Sort Bar: 最新发布 | 最多播放 | 最早发布 (with guaranteed DPAD_DOWN entry into video grid)
        val sortPulse = sortLandingPulse.value
        Row(
            Modifier
                .fillMaxWidth()
                .onFocusChanged { if (it.hasFocus) inVideoGrid = false }
                .graphicsLayer {
                    val s = 1f + 0.016f * sortPulse
                    scaleX = s
                    scaleY = s
                }
                .tvOsGlassSurface(RoundedCornerShape(999.dp), dark = p.isDark, focused = sortPulse > 0.15f)
                .padding(horizontal = 14.dp, vertical = 6.dp)
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        val t = cardRequesters[0]
                        if (t != null) { runCatching { t.requestFocus() }; true } else false
                    } else false
                },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("投稿排序：", color = p.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            UpSortOrder.entries.forEachIndexed { sIdx, order ->
                OndaFocusPill(order.label, active = (upState.sortOrder == order), modifier = Modifier.focusRequester(sortRequesters[sIdx])) {
                    if (upState.sortOrder != order) {
                        upState.sortOrder = order
                        upState.lastClickedIndex = 0
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            OndaFocusPill(
                label = "连播：${settings.upBingeMode.label}",
                active = settings.upBingeMode != com.poixtig.onda.data.prefs.UpBingeMode.OFF
            ) {
                val all = com.poixtig.onda.data.prefs.UpBingeMode.entries
                val next = all[(all.indexOf(settings.upBingeMode) + 1) % all.size]
                app.preferences.update { it.copy(upBingeMode = next) }
            }
            if (upState.totalCount > 0) {
                Spacer(Modifier.weight(1f))
                Text("共 ${upState.totalCount} 个视频", color = p.textSecondary, fontSize = 12.sp)
            }
        }

        when {
            upState.loading && upState.videos.isEmpty() -> OndaSkeletonGrid()
            !upState.err.isNullOrBlank() && upState.videos.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(upState.err!!, color = p.textSecondary, fontSize = 15.sp)
                    OndaFocusPill("重试", active = true) { retryNonce++ }
                }
            }
            else -> {
                LazyVerticalGrid(
                    state = upState.gridState,
                    columns = GridCells.Fixed(4),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(upState.videos, key = { i, v -> "${v.bvid}_$i" }) { idx, card ->
                        val req = remember(idx) { cardRequesters.getOrPut(idx) { FocusRequester() } }
                        var f by remember { mutableStateOf(false) }
                        val sc by animateFloatAsState(if (f) 1.045f else 1f, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow), label = "up_sc")
                        val coverReq = remember(card.coverUrl) { ImageRequest.Builder(ctx).data(card.coverUrl).size(360, 202).bitmapConfig(Bitmap.Config.RGB_565).crossfade(false).build() }
                        val pt = remember(card.pubDate) { formatPubDate(card.pubDate) }
                        Column(
                            Modifier.fillMaxWidth()
                                .focusRequester(req)
                                .onFocusChanged { f = it.isFocused; if (it.isFocused) inVideoGrid = true }
                                .focusable()
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                                        upState.lastClickedIndex = idx
                                        onOpenPlayer(upState.videos, idx)
                                        true
                                    } else false
                                },
                            verticalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Box(
                                Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                                    .graphicsLayer { scaleX = sc; scaleY = sc }
                                    .clip(RoundedCornerShape(10.dp))
                                    .border(2.dp, if (f) (if (p.isDark) Color(0xFFE4E7ED) else p.pink) else Color.Transparent, RoundedCornerShape(10.dp))
                            ) {
                                AsyncImage(
                                    model = coverReq,
                                    contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
                                )
                                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(36.dp).background(UpCardBottomScrim))
                                OndaVideoStatBar(
                                    viewCount = card.viewCount,
                                    danmakuCount = card.danmakuCount,
                                    durationSec = card.durationSec,
                                    modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 6.dp, vertical = 4.dp)
                                )
                            }
                            Text(card.title, color = if (f) p.pink else p.textPrimary, fontSize = 13.sp, fontWeight = if (f) FontWeight.SemiBold else FontWeight.Medium, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 17.5.sp)
                            if (pt.isNotBlank()) {
                                Text(pt, color = p.textSecondary, fontSize = 12.sp)
                            }
                        }
                    }
                    if (upState.hasMore) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "up_load_more") {
                            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                if (upState.loadingMore) Text("正在加载更多投稿...", color = p.pink, fontSize = 13.sp)
                                else OndaFocusPill(loadMoreErr ?: "加载更多投稿") { loadMore() }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val UpCardBottomScrim = androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color(0xBB000000)))

private fun formatUpStat(v: Long): String = when {
    v >= 100_000_000L -> String.format(java.util.Locale.US, "%.1f亿", v / 100_000_000.0)
    v >= 10_000L -> String.format(java.util.Locale.US, "%.1f万", v / 10_000.0)
    else -> v.toString()
}
