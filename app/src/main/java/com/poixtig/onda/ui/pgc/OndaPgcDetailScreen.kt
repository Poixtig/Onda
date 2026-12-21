package com.poixtig.onda.ui.pgc

import com.poixtig.onda.data.api.*

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import com.poixtig.onda.data.api.BiliPgcEpisode
import com.poixtig.onda.data.api.BiliPgcSeasonDetail
import com.poixtig.onda.data.api.BiliVideoCard
import com.poixtig.onda.ui.components.OndaFocusPill
import com.poixtig.onda.ui.components.OndaMediaDetailLoader
import com.poixtig.onda.ui.theme.LocalOndaPalette
import kotlinx.coroutines.delay

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaPgcDetailScreen(
    app: OndaApp,
    seasonId: Long,
    lastExitedEpId: Long = 0L,
    onPlayQueue: (List<BiliVideoCard>, Int) -> Unit,
    onBack: () -> Unit
) {
    val p = LocalOndaPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()

    val playCtaFocus = remember { FocusRequester() }
    val rangeBarFocus = remember { FocusRequester() }
    val firstEpFocus = remember { FocusRequester() }
    val backFocus = remember { FocusRequester() }

    var activeSeasonId by remember(seasonId) { mutableLongStateOf(seasonId) }
    var detail by remember { mutableStateOf<BiliPgcSeasonDetail?>(null) }
    var loading by remember { mutableStateOf(true) }
    var err by remember { mutableStateOf<String?>(null) }
    var activeSectionIdx by remember { mutableIntStateOf(0) }
    var activeChunk by remember { mutableIntStateOf(0) }
    var expandedExtraIds by remember(activeSeasonId) { mutableStateOf<Set<Long>>(emptySet()) }

    // Last watched episode & progress ratio persisted in OndaPrefs
    var lastWatch by remember(activeSeasonId) { mutableStateOf(app.preferences.getPgcProgress(activeSeasonId)) }
    val epFocusByIdxMap = remember(activeSeasonId) { mutableMapOf<Int, FocusRequester>() }

    BackHandler(enabled = true) { onBack() }

    LaunchedEffect(activeSeasonId) {
        loading = true; err = null; detail = null; activeSectionIdx = 0
        app.apiClient.fetchPgcSeason(activeSeasonId)
            .onSuccess { d ->
                detail = d
                val mainEps = d.sections.firstOrNull()?.episodes ?: d.episodes
                val localLw = app.preferences.getPgcProgress(activeSeasonId)
                val cloudIdx = if (d.cloudLastEpId > 0L) mainEps.indexOfFirst { it.epId == d.cloudLastEpId } else -1
                val lw = when {
                    localLw != null -> localLw
                    cloudIdx >= 0 -> {
                        val epDur = mainEps[cloudIdx].durationSec.takeIf { it > 0L } ?: 1440L
                        val r = if (d.cloudLastTimeSec > 0L) (d.cloudLastTimeSec.toFloat() / epDur.toFloat()).coerceIn(0.02f, 0.99f) else 0.05f
                        com.poixtig.onda.data.prefs.PgcWatchProgress(d.cloudLastEpId, cloudIdx, r)
                    }
                    else -> null
                }
                lastWatch = lw
                val cs = if (mainEps.size <= 60) 10 else 20
                if (lw != null && lw.epIdx in mainEps.indices) {
                    activeChunk = lw.epIdx / cs
                } else {
                    activeChunk = 0
                }
            }
            .onFailure { err = it.message ?: "加载番剧/影视详情失败" }
        loading = false
        if (lastExitedEpId <= 0L) {
            delay(70)
            if (detail?.episodes?.isNotEmpty() == true) runCatching { playCtaFocus.requestFocus() }
            else runCatching { backFocus.requestFocus() }
        }
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF0E1016))) {
        // Subtle atmospheric backdrop using poster with heavy dark scrim (zero RenderEffect blur!)
        detail?.coverUrl?.takeIf { it.isNotBlank() }?.let { bgUrl ->
            val bgReq = remember(bgUrl) {
                ImageRequest.Builder(ctx).data(bgUrl).size(320, 180).bitmapConfig(Bitmap.Config.RGB_565).crossfade(false).build()
            }
            AsyncImage(
                model = bgReq,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.16f,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        listOf(Color(0xBB0E1016), Color(0xEA0E1016), Color(0xFA0E1016))
                    )
                )
            )
        }

        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { OndaMediaDetailLoader("正在加载剧集信息") }
            detail == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(err ?: "未找到剧集信息", color = Color(0xCCFFFFFF), fontSize = 15.sp)
                    OndaFocusPill("返回", active = true, modifier = Modifier.focusRequester(backFocus)) { onBack() }
                }
            }
            else -> {
                val d = detail!!
                val allSections = remember(d) {
                    d.sections.ifEmpty {
                        if (d.episodes.isNotEmpty()) listOf(com.poixtig.onda.data.api.BiliPgcSection(0L, "正片", d.episodes))
                        else emptyList()
                    }
                }
                val mainSection = allSections.firstOrNull()
                val mainEpisodes = mainSection?.episodes ?: d.episodes
                val extraSections = remember(allSections) { if (allSections.size > 1) allSections.drop(1) else emptyList() }

                fun toPlayCards(eps: List<BiliPgcEpisode>): List<BiliVideoCard> = eps.map { ep ->
                    BiliVideoCard(
                        bvid = ep.bvid.ifBlank { "ep${ep.epId}" },
                        aid = ep.aid,
                        cid = ep.cid,
                        title = "${d.title} ${ep.title} ${ep.longTitle}".trim(),
                        coverUrl = ep.coverUrl.ifBlank { d.coverUrl },
                        authorName = d.title,
                        durationSec = ep.durationSec,
                        epId = ep.epId,
                        seasonId = activeSeasonId,
                        isPgc = true
                    )
                }

                val mainPlayCards = remember(d, activeSeasonId, mainEpisodes) { toPlayCards(mainEpisodes) }
                val chunkSize = if (mainEpisodes.size <= 60) 10 else 20
                val chunkCount = ((mainEpisodes.size + chunkSize - 1) / chunkSize).coerceAtLeast(1)
                val safeChunk = activeChunk.coerceIn(0, chunkCount - 1)
                val exitedEpIdx = remember(lastExitedEpId, mainEpisodes) {
                    if (lastExitedEpId > 0L) mainEpisodes.indexOfFirst { it.epId == lastExitedEpId }.takeIf { it >= 0 } else null
                }
                val resumeEpIdx = (lastWatch?.epIdx ?: 0).coerceIn(0, (mainEpisodes.size - 1).coerceAtLeast(0))
                val initialEpIdx = (exitedEpIdx ?: resumeEpIdx).coerceIn(0, (mainEpisodes.size - 1).coerceAtLeast(0))
                val resumeEpTitle = mainEpisodes.getOrNull(resumeEpIdx)?.title.orEmpty()
                val resumeEpDisplay = if (resumeEpTitle.isNotBlank() && resumeEpTitle.all { it.isDigit() || it == '.' }) "第 $resumeEpTitle 集" else resumeEpTitle.ifBlank { "第 ${resumeEpIdx + 1} 集" }
                val resumeLabel = if (lastWatch != null && mainEpisodes.isNotEmpty()) {
                    "继续观看 · $resumeEpDisplay"
                } else {
                    "立即播放"
                }

                // Unified vertically scrollable 4-col grid:
                // Opens cleanly to Hero + 正片选集 (full spacious area); scroll down naturally for 特别/花絮/预告/专题!
                val mainEpRowState = remember(activeSeasonId) {
                    androidx.compose.foundation.lazy.LazyListState(firstVisibleItemIndex = initialEpIdx)
                }
                val rangeBarRowState = remember(activeSeasonId) {
                    androidx.compose.foundation.lazy.LazyListState(
                        firstVisibleItemIndex = (initialEpIdx / chunkSize).coerceIn(0, (chunkCount - 1).coerceAtLeast(0))
                    )
                }
                val epFocusMap = epFocusByIdxMap
                var pendingJumpEpIdx by remember(activeSeasonId) { mutableStateOf<Int?>(null) }

                LaunchedEffect(activeSeasonId, resumeEpIdx, chunkSize) {
                    if (exitedEpIdx == null) {
                        activeChunk = (resumeEpIdx / chunkSize).coerceIn(0, (chunkCount - 1).coerceAtLeast(0))
                    }
                }
                LaunchedEffect(exitedEpIdx, mainEpisodes.size) {
                    val targetIdx = exitedEpIdx ?: return@LaunchedEffect
                    activeChunk = (targetIdx / chunkSize).coerceIn(0, (chunkCount - 1).coerceAtLeast(0))
                    runCatching { mainEpRowState.scrollToItem(targetIdx, scrollOffset = 0) }
                    repeat(16) {
                        delay(30)
                        val req = epFocusMap[targetIdx]
                        if (req != null) {
                            val ok = runCatching { req.requestFocus(); true }.getOrDefault(false)
                            if (ok) return@LaunchedEffect
                        }
                    }
                }
                LaunchedEffect(safeChunk) {
                    runCatching { rangeBarRowState.animateScrollToItem(safeChunk) }
                }
                LaunchedEffect(pendingJumpEpIdx) {
                    val target = pendingJumpEpIdx ?: return@LaunchedEffect
                    val safeTarget = target.coerceIn(0, (mainEpisodes.size - 1).coerceAtLeast(0))
                    runCatching { mainEpRowState.scrollToItem(safeTarget, scrollOffset = 0) }
                    kotlinx.coroutines.delay(90L)
                    runCatching { mainEpRowState.scrollToItem(safeTarget, scrollOffset = 0) }
                    kotlinx.coroutines.delay(40L)
                    val req = epFocusMap[safeTarget]
                    val ok = req != null && runCatching { req.requestFocus(); true }.getOrDefault(false)
                    if (!ok) {
                        kotlinx.coroutines.delay(100L)
                        runCatching { epFocusMap[safeTarget]?.requestFocus() }
                    }
                    pendingJumpEpIdx = null
                }
                androidx.compose.foundation.lazy.LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(horizontal = 28.dp, vertical = 16.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    // 1. Compact Hero Header (full width)
                    item(key = "hero_header") {
                        Row(
                            Modifier.fillMaxWidth()
                                .background(Color(0xB8181B24), RoundedCornerShape(16.dp))
                                .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(16.dp))
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val posterReq = remember(d.coverUrl) {
                                ImageRequest.Builder(ctx).data(d.coverUrl).size(240, 320).bitmapConfig(Bitmap.Config.RGB_565).crossfade(false).build()
                            }
                            AsyncImage(
                                model = posterReq,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.width(96.dp).height(128.dp).clip(RoundedCornerShape(12.dp)).background(Color(0x22FFFFFF))
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(d.title, color = Color(0xFFE4E7ED), fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                    if (d.score.isNotBlank()) {
                                        Box(Modifier.background(Color(0x33FFB84D), RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 2.dp)) {
                                            Text(d.score, color = Color(0xFFFFC857), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (d.statusText.isNotBlank()) Text(d.statusText, color = p.pink, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                    Text("正片共 ${mainEpisodes.size} 集${if (extraSections.isNotEmpty()) " · 下滑看花絮/预告" else ""}", color = Color(0xCCFFFFFF), fontSize = 12.sp)
                                }
                                Text(d.evaluate.ifBlank { "暂无简介" }, color = Color(0xAAFFFFFF), fontSize = 12.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OndaFocusPill("▶ $resumeLabel", active = true, modifier = Modifier.focusRequester(playCtaFocus)) {
                                        if (mainPlayCards.isNotEmpty()) {
                                            val nr = lastWatch?.progressRatio ?: 0.05f
                                            app.preferences.savePgcProgress(activeSeasonId, mainEpisodes[resumeEpIdx].epId, resumeEpIdx, nr)
                                            lastWatch = com.poixtig.onda.data.prefs.PgcWatchProgress(mainEpisodes[resumeEpIdx].epId, resumeEpIdx, nr)
                                            onPlayQueue(mainPlayCards, resumeEpIdx)
                                        }
                                    }
                                    val nextTr = d.nextTrailer
                                    if (d.isOngoing && nextTr != null) {
                                        val trTag = if (nextTr.title.isNotBlank() && nextTr.title.all { it.isDigit() || it == '.' }) "第 ${nextTr.title} 集" else nextTr.title.take(10).ifBlank { "预告" }
                                        OndaFocusPill("下集预告 · $trTag") {
                                            onPlayQueue(toPlayCards(listOf(nextTr)), 0)
                                        }
                                    }
                                    OndaFocusPill("返回", modifier = Modifier.focusRequester(backFocus)) { onBack() }
                                }
                            }
                        }
                    }

                    // 2. Optional Series / Version Switcher (e.g. 2020版, 风起天南...)
                    if (d.seasons.size > 1) {
                        item(key = "series_row") {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("系列版本", color = Color(0x99FFFFFF), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(d.seasons.size, key = { idx -> "season_${d.seasons[idx].seasonId}" }) { idx ->
                                        val sItem = d.seasons[idx]
                                        OndaFocusPill(sItem.title, active = (sItem.seasonId == activeSeasonId)) {
                                            if (sItem.seasonId != activeSeasonId) activeSeasonId = sItem.seasonId
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 3. 云视听小电视风格 正片区：自适应 10/20 集区间定位栏 + 横版单行流式选集 (双向联动)
                    item(key = "main_ep_header") {
                        Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(Modifier.width(4.dp).height(16.dp).background(p.pink, RoundedCornerShape(2.dp)))
                                Text("${mainSection?.title ?: "正片"} (${mainEpisodes.size})", color = Color(0xFFE4E7ED), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            }
                            if (chunkCount > 1) {
                                LazyRow(state = rangeBarRowState, modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(chunkCount, key = { cIdx -> "chunk_${activeSeasonId}_$cIdx" }) { cIdx ->
                                        val startIdxChunk = cIdx * chunkSize
                                        val endIdxChunk = ((cIdx + 1) * chunkSize - 1).coerceAtMost(mainEpisodes.size - 1)
                                        val rangeLabel = if (startIdxChunk >= endIdxChunk) {
                                            "第 ${startIdxChunk + 1} 集"
                                        } else {
                                            "${startIdxChunk + 1}-${endIdxChunk + 1}"
                                        }
                                        val mod = if (cIdx == safeChunk) Modifier.focusRequester(rangeBarFocus) else Modifier
                                        OndaFocusPill(rangeLabel, active = (cIdx == safeChunk), modifier = mod) {
                                            activeChunk = cIdx
                                            pendingJumpEpIdx = startIdxChunk
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "main_ep_rail") {
                        LazyRow(
                            state = mainEpRowState,
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(mainEpisodes.size, key = { i -> "main_${mainEpisodes[i].epId}_$i" }) { globalIdx ->
                                val ep = mainEpisodes[globalIdx]
                                val lwCur = lastWatch
                                val isCurrent = (lwCur != null && if (lwCur.epId > 0L) lwCur.epId == ep.epId else lwCur.epIdx == globalIdx)
                                val watchedRatio = when {
                                    isCurrent && lwCur != null -> lwCur.progressRatio.coerceIn(0.05f, 1f)
                                    lwCur != null && globalIdx < lwCur.epIdx -> 1f
                                    else -> 0f
                                }
                                val epFocusReq = remember(activeSeasonId, globalIdx) {
                                    epFocusMap.getOrPut(globalIdx) { FocusRequester() }
                                }
                                PgcEpisodeCard(
                                    ep = ep,
                                    fallbackCover = d.coverUrl,
                                    isCurrent = isCurrent,
                                    watchedRatio = watchedRatio,
                                    isMainFeature = true,
                                    onFocused = {
                                        val focusedChunk = (globalIdx / chunkSize).coerceIn(0, (chunkCount - 1).coerceAtLeast(0))
                                        if (pendingJumpEpIdx == null && activeChunk != focusedChunk) {
                                            activeChunk = focusedChunk
                                        }
                                    },
                                    modifier = Modifier
                                        .width(216.dp)
                                        .focusRequester(epFocusReq)
                                        .then(if (globalIdx == resumeEpIdx) Modifier.focusRequester(firstEpFocus) else Modifier)
                                ) {
                                    val nr = if (isCurrent) watchedRatio else 0.05f
                                    app.preferences.savePgcProgress(activeSeasonId, ep.epId, globalIdx, nr)
                                    lastWatch = com.poixtig.onda.data.prefs.PgcWatchProgress(ep.epId, globalIdx, nr)
                                    onPlayQueue(mainPlayCards, globalIdx)
                                }
                            }
                        }
                    }

                    // 4. 花絮 / 预告 / 番外：严格贴合云视听小电视，每栏一条干净的横版单行流式 LazyRow
                    extraSections.forEach { sec ->
                        item(key = "sec_rail_${sec.id}_${sec.title}") {
                            Column(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Box(Modifier.width(4.dp).height(16.dp).background(p.blue, RoundedCornerShape(2.dp)))
                                    Text("${sec.title} (${sec.episodes.size})", color = Color(0xFFE4E7ED), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                }
                                val secPlayCards = remember(d, activeSeasonId, sec.id, sec.episodes) { toPlayCards(sec.episodes) }
                                LazyRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    items(sec.episodes.size, key = { i -> "sec_${sec.id}_${sec.episodes[i].epId}_$i" }) { eIdx ->
                                        val ep = sec.episodes[eIdx]
                                        PgcEpisodeCard(
                                            ep = ep,
                                            fallbackCover = d.coverUrl,
                                            isCurrent = false,
                                            watchedRatio = 0f,
                                            isMainFeature = false,
                                            modifier = Modifier.width(216.dp)
                                        ) {
                                            onPlayQueue(secPlayCards, eIdx)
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
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun PgcEpisodeCard(
    ep: BiliPgcEpisode,
    fallbackCover: String,
    isCurrent: Boolean,
    watchedRatio: Float,
    isMainFeature: Boolean = true,
    onFocused: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val p = LocalOndaPalette.current
    val ctx = LocalContext.current
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.04f else 1f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
        label = "ep_sc"
    )
    val coverUrl = ep.coverUrl.ifBlank { fallbackCover }
    val imgReq = remember(coverUrl) {
        ImageRequest.Builder(ctx).data(coverUrl).size(320, 180).bitmapConfig(Bitmap.Config.RGB_565).crossfade(false).build()
    }

    Column(
        modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused?.invoke() }
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                    onClick(); true
                } else false
            }
            .background(if (focused) Color(0x28FFFFFF) else Color(0x16FFFFFF), RoundedCornerShape(12.dp))
            .border(if (focused) 2.dp else 1.dp, if (focused) p.pink else if (isCurrent) p.pink.copy(alpha = 0.55f) else Color(0x1EFFFFFF), RoundedCornerShape(12.dp))
            .padding(7.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0x22FFFFFF))
        ) {
            AsyncImage(
                model = imgReq,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            // Top-right badge (会员 / 限免 / 预告)
            if (ep.badge.isNotBlank()) {
                val badgeBg = if (ep.badge.contains("会员")) p.pink else Color(0xCC00A1D6)
                Box(
                    Modifier.align(Alignment.TopEnd).padding(5.dp)
                        .background(badgeBg, RoundedCornerShape(5.dp))
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                ) {
                    Text(ep.badge, color = Color(0xFFE4E7ED), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
            // Top-left active playing / last watched indicator
            if (isCurrent) {
                Row(
                    Modifier.align(Alignment.TopStart).padding(5.dp)
                        .background(p.accent.copy(alpha = 0.85f), RoundedCornerShape(5.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    MiniEqualizerBars()
                    Text("上次看到", color = Color(0xFFE4E7ED), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
            // Bottom watched progress bar
            if (watchedRatio > 0f) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x55000000))) {
                    Box(
                        Modifier.fillMaxSize()
                            .graphicsLayer {
                                scaleX = watchedRatio.coerceIn(0f, 1f)
                                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
                            }
                            .background(p.pink)
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (ep.title.isNotBlank() && ep.title.all { it.isDigit() }) "第 ${ep.title} 集" else ep.title.ifBlank { "视频" },
                    color = if (focused || isCurrent) p.pink else Color(0xFFE4E7ED),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                val statusTag = when {
                    isCurrent -> "观看中"
                    watchedRatio >= 0.99f -> "已看完"
                    else -> ""
                }
                if (statusTag.isNotBlank()) {
                    Text(statusTag, color = if (isCurrent) p.pink else Color(0x88FFFFFF), fontSize = 12.sp)
                }
            }
            Text(
                ep.longTitle.ifBlank { if (isMainFeature) "正片" else "" },
                color = Color(0xBBFFFFFF),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MiniEqualizerBars() {
    val inf = rememberInfiniteTransition(label = "eq")
    val b1 by inf.animateFloat(0.3f, 1f, infiniteRepeatable(tween(420), RepeatMode.Reverse), label = "b1")
    val b2 by inf.animateFloat(1f, 0.25f, infiniteRepeatable(tween(360), RepeatMode.Reverse), label = "b2")
    val b3 by inf.animateFloat(0.45f, 0.95f, infiniteRepeatable(tween(480), RepeatMode.Reverse), label = "b3")
    Row(Modifier.height(9.dp), horizontalArrangement = Arrangement.spacedBy(1.5.dp), verticalAlignment = Alignment.Bottom) {
        Box(Modifier.width(2.dp).fillMaxHeight().graphicsLayer { scaleY = b1; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f) }.background(Color(0xFFE4E7ED), RoundedCornerShape(1.dp)))
        Box(Modifier.width(2.dp).fillMaxHeight().graphicsLayer { scaleY = b2; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f) }.background(Color(0xFFE4E7ED), RoundedCornerShape(1.dp)))
        Box(Modifier.width(2.dp).fillMaxHeight().graphicsLayer { scaleY = b3; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f) }.background(Color(0xFFE4E7ED), RoundedCornerShape(1.dp)))
    }
}
