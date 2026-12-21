package com.poixtig.onda.ui.home

import com.poixtig.onda.data.api.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Animatable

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.poixtig.onda.OndaApp
import com.poixtig.onda.data.api.BiliLiveArea
import com.poixtig.onda.data.api.BiliPartition
import com.poixtig.onda.data.api.BiliPgcSearchItem
import com.poixtig.onda.data.api.BiliVideoCard
import com.poixtig.onda.data.prefs.OndaSettings
import com.poixtig.onda.ui.components.OndaFocusPill
import com.poixtig.onda.ui.components.OndaFooterLoadMoreBar
import com.poixtig.onda.ui.components.OndaSkeletonGrid
import com.poixtig.onda.ui.components.smoothScrollToTop
import com.poixtig.onda.ui.components.tvOsGlassSurface
import com.poixtig.onda.ui.theme.LocalOndaPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Clean 5-Tab Top Navigation modeled on newBV */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaHomeScreen(
    app: OndaApp,
    settings: OndaSettings,
    homeState: OndaHomeState,
    hasUpdate: Boolean,
    jumpToTopSignal: Int,
    onTopBarFocusChanged: (Boolean) -> Unit = {},
    onToast: (String) -> Unit,
    onOpenPlayer: (List<BiliVideoCard>, Int) -> Unit,
    onOpenPgc: (Long) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenLogin: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val p = LocalOndaPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val tabRequesters = remember { HomeTab.entries.map { FocusRequester() } }
    val avatarFocus = remember { FocusRequester() }
    val searchFocus = remember { FocusRequester() }
    val settingsFocus = remember { FocusRequester() }
    val subBarFirstFocus = remember { FocusRequester() }
    val cardRequesters = remember { mutableMapOf<Int, FocusRequester>() }
    val bvidFocusMap = remember { mutableMapOf<String, FocusRequester>() }
    var suppressOkUntilMs by remember { mutableLongStateOf(0L) }
    var upPressTimes by remember { mutableStateOf<List<Long>>(emptyList()) }
    var lastDpadRepeatMs by remember { mutableLongStateOf(0L) }
    var selfAvatarUrl by remember(settings.dedeUserId) { mutableStateOf("") }
    LaunchedEffect(settings.isLoggedIn, settings.dedeUserId) {
        val mid = settings.dedeUserId.toLongOrNull() ?: 0L
        if (settings.isLoggedIn && mid > 0L && selfAvatarUrl.isBlank()) {
            app.apiClient.fetchUpProfile(mid).onSuccess { prof ->
                if (prof.faceUrl.isNotBlank()) selfAvatarUrl = prof.faceUrl
            }
        }
    }

    val isPosterGrid = (homeState.activeTab == HomeTab.PGC) ||
        (homeState.activeTab == HomeTab.MINE && (homeState.activeMineSub == MineSubTab.FOLLOW_BANGUMI || homeState.activeMineSub == MineSubTab.FOLLOW_CINEMA))

    val activePgcSeasonType: Int? = if (homeState.activeTab == HomeTab.PGC) homeState.activePgcSub.seasonType else null
    BackHandler(enabled = homeState.expandedFilterField != null) { homeState.expandedFilterField = null }

    var jumpTopJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val navLandingPulse = remember { Animatable(0f) }

    fun jumpToTopNav(showHint: Boolean) {
        jumpTopJob?.cancel()
        jumpTopJob = scope.launch {
            runCatching { homeState.gridState.smoothScrollToTop() }
            val idx = HomeTab.entries.indexOf(homeState.activeTab).coerceAtLeast(0)
            runCatching { tabRequesters[idx].requestFocus() }
            launch {
                navLandingPulse.snapTo(0f)
                navLandingPulse.animateTo(1f, tween(130, easing = FastOutSlowInEasing))
                navLandingPulse.animateTo(0f, tween(210, easing = FastOutSlowInEasing))
            }
            if (showHint) onToast("已回到顶部频道栏")
        }
    }

    LaunchedEffect(Unit) {
        val curKey = homeState.buildCacheKey(settings.isLoggedIn, settings.dedeUserId)
        val total = if (isPosterGrid) homeState.pgcItems.size else homeState.items.size
        val targetIdx = homeState.lastClickedIndexByTab[curKey] ?: homeState.lastClickedIndex
        if (targetIdx in 0 until total) {
            val hasPgcBanner = isPosterGrid && homeState.activeTab == HomeTab.PGC && homeState.pgcItems.size >= 3 && homeState.expandedFilterField == null
            val gridPos = targetIdx + if (hasPgcBanner) 1 else 0
            val visible = homeState.gridState.layoutInfo.visibleItemsInfo.any { it.index == gridPos }
            if (!visible) {
                runCatching { homeState.gridState.scrollToItem((gridPos - 3).coerceAtLeast(0)) }
            }
            repeat(16) {
                delay(30)
                val req = cardRequesters[targetIdx]
                if (req != null) {
                    val ok = runCatching { req.requestFocus(); true }.getOrDefault(false)
                    if (ok) return@LaunchedEffect
                }
            }
        } else if (total == 0) {
            delay(70)
            val activeIdx = HomeTab.entries.indexOf(homeState.activeTab).coerceAtLeast(0)
            runCatching { tabRequesters[activeIdx].requestFocus() }
        }
    }

    LaunchedEffect(jumpToTopSignal) {
        if (jumpToTopSignal > 0) jumpToTopNav(showHint = true)
    }

    LaunchedEffect(activePgcSeasonType) {
        homeState.expandedFilterField = null
        if (activePgcSeasonType != null) {
            val cached = app.apiClient.getCachedPgcConditions(activePgcSeasonType)
            homeState.pgcFilterGroups = if (!cached.isNullOrEmpty()) cached
            else app.apiClient.fetchPgcConditions(activePgcSeasonType).getOrDefault(emptyList())
        } else {
            homeState.pgcFilterGroups = emptyList()
        }
    }

    LaunchedEffect(homeState.activeTab, homeState.activeMineSub, settings.isLoggedIn, settings.dedeUserId) {
        if (homeState.activeTab == HomeTab.MINE && homeState.activeMineSub == MineSubTab.FAV && settings.isLoggedIn) {
            app.apiClient.fetchUserFavFolders().onSuccess { folders ->
                homeState.favFolders = folders
                if (homeState.activeFavId == 0L && folders.isNotEmpty()) {
                    homeState.activeFavId = folders.first().id
                }
            }
        }
    }

    val cacheKey = homeState.buildCacheKey(settings.isLoggedIn, settings.dedeUserId)
    val currentKey = "$cacheKey|${homeState.refreshNonce}"
    val latestCurrentKey by rememberUpdatedState(currentKey)

    fun supportsPaging(): Boolean = when (homeState.activeTab) {
        HomeTab.HOME -> homeState.activeHomeSub == HomeSubTab.RECOMMEND || homeState.activeHomeSub == HomeSubTab.POPULAR || homeState.activeHomeSub == HomeSubTab.DYNAMIC
        HomeTab.PARTITION, HomeTab.LIVE -> true
        HomeTab.PGC -> activePgcSeasonType != null
        HomeTab.MINE -> homeState.activeMineSub == MineSubTab.HISTORY || homeState.activeMineSub == MineSubTab.FAV || homeState.activeMineSub == MineSubTab.FOLLOW_BANGUMI || homeState.activeMineSub == MineSubTab.FOLLOW_CINEMA
    }

    val primaryFetchJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    val loadMoreJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    val fetchGenRef = remember { java.util.concurrent.atomic.AtomicInteger(0) }

    fun fetchPage(page: Int, isLoadMore: Boolean) {
        val targetKey = currentKey
        val targetCacheKey = cacheKey
        val reqTab = homeState.activeTab
        val reqHomeSub = homeState.activeHomeSub
        val reqMineSub = homeState.activeMineSub
        val reqPgcSub = homeState.activePgcSub
        val reqPartition = homeState.activePartition
        val reqLiveArea = homeState.activeLiveArea
        val reqPgcFilters = homeState.pgcFilters
        val reqPgcOrder = homeState.pgcOrder
        val reqFavId = homeState.activeFavId
        val reqIsPoster = isPosterGrid
        val reqLoggedIn = settings.isLoggedIn
        val reqUserId = settings.dedeUserId
        val reqSupportsPaging = supportsPaging()
        val reqGen = fetchGenRef.incrementAndGet()

        if (isLoadMore) {
            loadMoreJob[0]?.cancel()
        } else {
            primaryFetchJob[0]?.cancel()
            loadMoreJob[0]?.cancel()
        }
        val launched = scope.launch {
            if (isLoadMore) homeState.loadingMore = true
            else {
                homeState.loading = true
                homeState.errorMsg = null
            }
            try {
                if (reqIsPoster) {
                    val res: Result<List<BiliPgcSearchItem>> = when (reqTab) {
                        HomeTab.PGC -> when (reqPgcSub) {
                            PgcSubTab.BANGUMI_RANK -> app.apiClient.fetchPgcRank(1)
                            PgcSubTab.GUOCHUANG_RANK -> app.apiClient.fetchPgcRank(4)
                            PgcSubTab.TIMELINE -> app.apiClient.fetchPgcTimeline()
                            else -> app.apiClient.fetchPgcIndex(reqPgcSub.seasonType ?: 1, page, reqPgcFilters, reqPgcOrder)
                        }
                        HomeTab.MINE -> {
                            val t = if (reqMineSub == MineSubTab.FOLLOW_BANGUMI) 1 else 2
                            app.apiClient.fetchUserFollowPgc(t, page)
                        }
                        else -> Result.success(emptyList())
                    }
                    if (latestCurrentKey != targetKey || fetchGenRef.get() != reqGen) return@launch
                    res.onSuccess { list ->
                        val merged = if (isLoadMore) {
                            val seen = homeState.pgcItems.map { it.seasonId }.toHashSet()
                            homeState.pgcItems + list.filter { it.seasonId !in seen }
                        } else list
                        homeState.pgcItems = merged
                        homeState.pageNum = page
                        homeState.hasMore = reqSupportsPaging && list.size >= 16
                        homeState.loadedKey = targetKey
                        homeState.tabCache[targetCacheKey] = CachedFeed(pgcItems = merged, pageNum = page, hasMore = homeState.hasMore)
                        if (merged.isEmpty()) homeState.errorMsg = "暂无内容"
                    }.onFailure {
                        if (!isLoadMore) homeState.errorMsg = it.message ?: "加载失败"
                    }
                } else {
                    var dynamicHasMoreFlag: Boolean? = null
                    var nextDynamicOffset: String? = null
                    var nextHistMax: Long? = null
                    var nextHistViewAt: Long? = null
                    val res: Result<List<BiliVideoCard>> = when (reqTab) {
                        HomeTab.HOME -> when (reqHomeSub) {
                            HomeSubTab.RECOMMEND -> app.apiClient.fetchRecommend(page + homeState.recommendRefreshOffset * 4)
                            HomeSubTab.POPULAR -> app.apiClient.fetchPopular(page)
                            HomeSubTab.DYNAMIC -> {
                                val off = if (isLoadMore) homeState.dynamicOffset else ""
                                app.apiClient.fetchDynamicPaged(off).map { (itemsPage, nextOff, dynMore) ->
                                    nextDynamicOffset = nextOff
                                    dynamicHasMoreFlag = dynMore && nextOff.isNotBlank()
                                    itemsPage
                                }
                            }
                        }
                        HomeTab.PARTITION -> app.apiClient.fetchPartition(reqPartition.rid, page)
                        HomeTab.LIVE -> app.apiClient.fetchLiveList(reqLiveArea.parentAreaId, page)
                        HomeTab.MINE -> when (reqMineSub) {
                            MineSubTab.HISTORY -> {
                                val mMax = if (isLoadMore) homeState.historyCursorMax else 0L
                                val mView = if (isLoadMore) homeState.historyCursorViewAt else 0L
                                app.apiClient.fetchHistoryPaged(mMax, mView).map { (itemsPage, nMax, nView) ->
                                    nextHistMax = nMax
                                    nextHistViewAt = nView
                                    itemsPage
                                }
                            }
                            MineSubTab.WATCH_LATER -> app.apiClient.fetchWatchLater()
                            MineSubTab.FAV -> {
                                if (reqFavId > 0L) app.apiClient.fetchFavFolderResources(reqFavId, page)
                                else {
                                    val firstId = app.apiClient.fetchUserFavFolders().getOrNull()?.firstOrNull()?.id ?: 0L
                                    if (firstId > 0L) app.apiClient.fetchFavFolderResources(firstId, page) else Result.success(emptyList())
                                }
                            }
                            else -> Result.success(emptyList())
                        }
                        else -> Result.success(emptyList())
                    }
                    if (latestCurrentKey != targetKey || fetchGenRef.get() != reqGen) return@launch
                    res.onSuccess { rawList ->
                        if (nextDynamicOffset != null) homeState.dynamicOffset = nextDynamicOffset!!
                        if (nextHistMax != null) homeState.historyCursorMax = nextHistMax!!
                        if (nextHistViewAt != null) homeState.historyCursorViewAt = nextHistViewAt!!
                        val shouldFilterDisliked = (reqTab == HomeTab.PARTITION) ||
                            (reqTab == HomeTab.HOME && (reqHomeSub == HomeSubTab.RECOMMEND || reqHomeSub == HomeSubTab.POPULAR))
                        val dislikedSet = if (shouldFilterDisliked) app.preferences.settings.value.dislikedBvids.toHashSet() else emptySet()
                        val filtered = if (dislikedSet.isNotEmpty()) rawList.filterNot { it.bvid in dislikedSet } else rawList
                        val list = filtered.distinctBy { it.bvid.ifBlank { "${it.liveRoomId}_${it.title}" } }
                        val merged = if (isLoadMore) {
                            val seen = homeState.items.mapNotNull { it.bvid.takeIf { b -> b.isNotBlank() } }.toHashSet()
                            val seenLive = homeState.items.filter { it.bvid.isBlank() }.map { "${it.liveRoomId}_${it.title}" }.toHashSet()
                            homeState.items + list.filter {
                                if (it.bvid.isNotBlank()) it.bvid !in seen else "${it.liveRoomId}_${it.title}" !in seenLive
                            }
                        } else list
                        homeState.items = merged
                        homeState.pageNum = page
                        homeState.hasMore = reqSupportsPaging && (dynamicHasMoreFlag ?: (list.size >= 6))
                        homeState.loadedKey = targetKey
                        val snap = CachedFeed(
                            items = merged,
                            pageNum = page,
                            hasMore = homeState.hasMore,
                            dynamicOffset = homeState.dynamicOffset,
                            historyCursorMax = homeState.historyCursorMax,
                            historyCursorViewAt = homeState.historyCursorViewAt
                        )
                        homeState.tabCache[targetCacheKey] = snap
                        if (reqTab == HomeTab.HOME && reqHomeSub == HomeSubTab.RECOMMEND) {
                            homeState.pinnedRecommendFeed = snap
                            homeState.pinnedRecommendUserId = reqUserId
                        }
                        if (merged.isEmpty()) homeState.errorMsg = if (!reqLoggedIn && (reqTab == HomeTab.MINE || (reqTab == HomeTab.HOME && reqHomeSub == HomeSubTab.DYNAMIC))) "请先扫码登录查看此栏目" else "暂无内容"
                    }.onFailure {
                        if (!isLoadMore) homeState.errorMsg = it.message ?: "加载失败"
                    }
                }
            } finally {
                if (latestCurrentKey == targetKey && fetchGenRef.get() == reqGen) {
                    homeState.loading = false
                    homeState.loadingMore = false
                }
            }
        }
        if (isLoadMore) loadMoreJob[0] = launched else primaryFetchJob[0] = launched
    }

    // Zero-flicker cache-first tab loading (Recommend pinned for entire session; History always fresh)
    var lastObservedKey by remember { mutableStateOf(homeState.loadedKey) }
    LaunchedEffect(currentKey) {
        if (lastObservedKey != currentKey) {
            cardRequesters.clear()
            bvidFocusMap.clear()
            lastObservedKey = currentKey
        }
        val isHistoryTab = (homeState.activeTab == HomeTab.MINE && homeState.activeMineSub == MineSubTab.HISTORY)
        if (homeState.loadedKey == currentKey && (!isHistoryTab || homeState.items.isNotEmpty())) return@LaunchedEffect
        val isRecommendTab = (homeState.activeTab == HomeTab.HOME && homeState.activeHomeSub == HomeSubTab.RECOMMEND)
        val cached = when {
            isHistoryTab -> null
            isRecommendTab -> {
                if (homeState.pinnedRecommendUserId == settings.dedeUserId) homeState.pinnedRecommendFeed ?: homeState.tabCache[cacheKey]
                else homeState.tabCache[cacheKey]
            }
            else -> homeState.tabCache[cacheKey]
        }
        if (cached != null && ((isPosterGrid && cached.pgcItems.isNotEmpty()) || (!isPosterGrid && cached.items.isNotEmpty()))) {
            primaryFetchJob[0]?.cancel()
            loadMoreJob[0]?.cancel()
            fetchGenRef.incrementAndGet()
            homeState.items = cached.items
            homeState.pgcItems = cached.pgcItems
            homeState.pageNum = cached.pageNum
            homeState.hasMore = cached.hasMore
            homeState.dynamicOffset = cached.dynamicOffset
            homeState.historyCursorMax = cached.historyCursorMax
            homeState.historyCursorViewAt = cached.historyCursorViewAt
            homeState.loading = false
            homeState.loadingMore = false
            homeState.errorMsg = null
            homeState.loadedKey = currentKey
            runCatching { homeState.gridState.scrollToItem(0) }
        } else {
            runCatching { homeState.gridState.scrollToItem(0) }
            fetchPage(1, isLoadMore = false)
        }
    }

    val nearBottom by remember {
        derivedStateOf {
            val last = homeState.gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val total = homeState.gridState.layoutInfo.totalItemsCount
            total > 0 && last >= total - 12
        }
    }
    var lastPagedAtLastIdx by remember(currentKey) { mutableIntStateOf(-1) }
    val curLastVisibleIdx by remember {
        derivedStateOf { homeState.gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
    }
    LaunchedEffect(currentKey, nearBottom, curLastVisibleIdx, homeState.loadingMore, homeState.loading, homeState.hasMore) {
        val curCount = if (isPosterGrid) homeState.pgcItems.size else homeState.items.size
        if (nearBottom && curLastVisibleIdx > lastPagedAtLastIdx && curCount < 300 && supportsPaging() && homeState.hasMore && !homeState.loading && !homeState.loadingMore) {
            lastPagedAtLastIdx = curLastVisibleIdx
            delay(250L)
            fetchPage(homeState.pageNum + 1, isLoadMore = true)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(p.background)
            .onPreviewKeyEvent { ev ->
                val kc = ev.nativeKeyEvent.keyCode
                if ((kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER) && System.currentTimeMillis() < suppressOkUntilMs) {
                    return@onPreviewKeyEvent true
                }
                if (ev.type == KeyEventType.KeyDown && kc == KeyEvent.KEYCODE_MENU && ev.nativeKeyEvent.repeatCount == 0) {
                    jumpToTopNav(showHint = true)
                    return@onPreviewKeyEvent true
                }
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount > 0 &&
                    (kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN)) {
                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastDpadRepeatMs < 90L) return@onPreviewKeyEvent true
                    lastDpadRepeatMs = nowMs
                }
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    val now = System.currentTimeMillis()
                    val recent = (upPressTimes + now).filter { now - it < 700L }
                    upPressTimes = recent
                    if (recent.size >= 3 && homeState.gridState.firstVisibleItemIndex > 0) {
                        upPressTimes = emptyList()
                        jumpToTopNav(showHint = true)
                        return@onPreviewKeyEvent true
                    }
                }
                false
            }
            .padding(horizontal = 34.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // ==================== TOP NAV BAR (Apple tvOS Frosted Glass Floating Capsule + Landing Micro-Motion) ====================
        val pulseVal = navLandingPulse.value
        Row(
            Modifier
                .fillMaxWidth()
                .onFocusChanged { onTopBarFocusChanged(it.hasFocus) }
                .graphicsLayer {
                    val s = 1f + 0.018f * pulseVal
                    scaleX = s
                    scaleY = s
                }
                .tvOsGlassSurface(RoundedCornerShape(999.dp), dark = p.isDark, focused = pulseVal > 0.15f)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Left: User Avatar Profile Entry (newBV Style)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                var avFocused by remember { mutableStateOf(false) }
                val avScale by animateFloatAsState(if (avFocused) 1.08f else 1f, spring(0.75f, Spring.StiffnessMediumLow), label = "av_sc")
                Row(
                    Modifier
                        .focusRequester(avatarFocus)
                        .graphicsLayer { scaleX = avScale; scaleY = avScale }
                        .background(if (avFocused) p.pink else p.surfaceElevated, RoundedCornerShape(999.dp))
                        .border(if (avFocused) 2.dp else 1.dp, if (avFocused) Color(0xFFE4E7ED) else p.border, RoundedCornerShape(999.dp))
                        .onFocusChanged { avFocused = it.isFocused }
                        .focusable()
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                                if (settings.isLoggedIn) {
                                    homeState.activeTab = HomeTab.MINE
                                } else {
                                    onOpenLogin()
                                }
                                true
                            } else false
                        }
                        .padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        Modifier.size(30.dp).clip(CircleShape).background(if (settings.isLoggedIn) p.surfaceElevated else p.pink.copy(alpha = 0.25f)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (settings.isLoggedIn && selfAvatarUrl.isNotBlank()) {
                            val req = remember(selfAvatarUrl) {
                                ImageRequest.Builder(ctx).data(selfAvatarUrl).size(80, 80).bitmapConfig(Bitmap.Config.ARGB_8888).crossfade(false).build()
                            }
                            AsyncImage(model = req, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        } else {
                            Text(
                                if (settings.isLoggedIn) settings.nickname.take(1).ifBlank { "我" } else "登",
                                color = if (avFocused) Color(0xFFE4E7ED) else p.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Text(
                        text = if (settings.isLoggedIn) settings.nickname.take(8).ifBlank { "我的账号" } else "扫码登录",
                        color = if (avFocused) Color(0xFFE4E7ED) else p.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }

                Spacer(Modifier.width(4.dp))

                // Center-Left: 5 Clean Main Tabs
                HomeTab.entries.forEachIndexed { idx, tab ->
                    OndaFocusPill(
                        label = tab.label,
                        active = (homeState.activeTab == tab),
                        modifier = Modifier.focusRequester(tabRequesters[idx])
                    ) {
                        if (homeState.activeTab == tab) {
                            homeState.tabCache.remove(cacheKey)
                            if (tab == HomeTab.HOME && homeState.activeHomeSub == HomeSubTab.RECOMMEND) {
                                homeState.recommendRefreshOffset++
                                homeState.pinnedRecommendFeed = null
                                homeState.pinnedRecommendUserId = ""
                            }
                            homeState.refreshNonce++
                            onToast("正在刷新「${tab.label}」...")
                        } else {
                            homeState.activeTab = tab
                        }
                    }
                }
            }

            // Right: Search & Settings
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OndaFocusPill("搜索", modifier = Modifier.focusRequester(searchFocus)) { onOpenSearch() }
                OndaFocusPill(if (hasUpdate) "设置 · 新版本" else "设置", modifier = Modifier.focusRequester(settingsFocus)) { onOpenSettings() }
            }
        }

        // ==================== SUB-TAB BAR (Clean Horizontal LazyRow per Main Tab) ====================
        when (homeState.activeTab) {
            HomeTab.HOME -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    HomeSubTab.entries.forEachIndexed { i, sub ->
                        OndaFocusPill(
                            label = sub.label,
                            active = (homeState.activeHomeSub == sub),
                            modifier = if (i == 0) Modifier.focusRequester(subBarFirstFocus) else Modifier
                        ) {
                            if (homeState.activeHomeSub == sub) {
                                homeState.tabCache.remove(cacheKey)
                                if (sub == HomeSubTab.RECOMMEND) {
                                    homeState.recommendRefreshOffset++
                                    homeState.pinnedRecommendFeed = null
                                    homeState.pinnedRecommendUserId = ""
                                }
                                homeState.refreshNonce++
                                onToast("正在刷新${sub.label}...")
                            } else {
                                homeState.activeHomeSub = sub
                            }
                        }
                    }
                }
            }
            HomeTab.PARTITION -> {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(BiliPartition.entries.size, key = { "part_${BiliPartition.entries[it].rid}" }) { i ->
                        val part = BiliPartition.entries[i]
                        OndaFocusPill(
                            label = part.label,
                            active = (homeState.activePartition == part),
                            modifier = if (i == 0) Modifier.focusRequester(subBarFirstFocus) else Modifier
                        ) {
                            if (homeState.activePartition == part) {
                                homeState.tabCache.remove(cacheKey)
                                homeState.refreshNonce++
                                onToast("正在刷新${part.label}...")
                            } else {
                                homeState.activePartition = part
                            }
                        }
                    }
                }
            }
            HomeTab.PGC -> {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(PgcSubTab.entries.size, key = { "pgcsub_${PgcSubTab.entries[it].name}" }) { i ->
                            val sub = PgcSubTab.entries[i]
                            OndaFocusPill(
                                label = sub.label,
                                active = (homeState.activePgcSub == sub),
                                modifier = if (i == 0) Modifier.focusRequester(subBarFirstFocus) else Modifier
                            ) {
                                if (homeState.activePgcSub == sub) {
                                    homeState.tabCache.remove(cacheKey)
                                    homeState.refreshNonce++
                                    onToast("正在刷新${sub.label}...")
                                } else {
                                    homeState.activePgcSub = sub
                                    homeState.pgcFilters = emptyMap()
                                    homeState.pgcOrder = "2"
                                    homeState.expandedFilterField = null
                                }
                            }
                        }
                    }
                    // Row 1: Sort options (追番人数 / 最近更新 / 最高评分 / 最多播放) + Filter Dimension toggles
                    if (activePgcSeasonType != null) {
                        val sortOpts = listOf("2" to "追番人数", "0" to "最近更新", "4" to "最高评分", "3" to "最多播放")
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                            items(sortOpts.size, key = { "pgcsort_${sortOpts[it].first}" }) { si ->
                                val (code, label) = sortOpts[si]
                                OndaFocusPill(label = label, active = (homeState.pgcOrder == code)) {
                                    if (homeState.pgcOrder != code) homeState.pgcOrder = code
                                }
                            }
                            if (homeState.pgcFilterGroups.isNotEmpty()) {
                                item(key = "pgc_filter_div") { Box(Modifier.width(1.dp).height(18.dp).background(p.border).padding(horizontal = 2.dp)) }
                                items(homeState.pgcFilterGroups.size, key = { "pgcgrp_${homeState.pgcFilterGroups[it].field}" }) { gIdx ->
                                    val grp = homeState.pgcFilterGroups[gIdx]
                                    val pickedKw = homeState.pgcFilters[grp.field]
                                    val pickedName = grp.options.firstOrNull { it.keyword == pickedKw }?.name
                                    val isExp = (homeState.expandedFilterField == grp.field)
                                    val lbl = when {
                                        pickedName != null && pickedKw != "-1" -> "${grp.name}:$pickedName ${if (isExp) "▲" else "▾"}"
                                        else -> "${grp.name} ${if (isExp) "▲" else "▾"}"
                                    }
                                    OndaFocusPill(label = lbl, active = isExp || (pickedKw != null && pickedKw != "-1")) {
                                        homeState.expandedFilterField = if (isExp) null else grp.field
                                    }
                                }
                            }
                        }
                        // Row 2: Dedicated horizontal options row for ONLY the expanded filter dimension!
                        val activeGrp = homeState.pgcFilterGroups.firstOrNull { it.field == homeState.expandedFilterField }
                        if (activeGrp != null) {
                            LazyRow(
                                Modifier.fillMaxWidth()
                                    .background(p.surface, RoundedCornerShape(10.dp))
                                    .border(1.dp, p.border, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                item(key = "active_grp_label") {
                                    Text("${activeGrp.name}：", color = p.pink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                                items(activeGrp.options.size, key = { "opt_${activeGrp.field}_${activeGrp.options[it].keyword}_$it" }) { oIdx ->
                                    val opt = activeGrp.options[oIdx]
                                    val isSel = (homeState.pgcFilters[activeGrp.field] ?: "-1") == opt.keyword
                                    OndaFocusPill(label = opt.name, active = isSel) {
                                        val next = homeState.pgcFilters.toMutableMap()
                                        if (opt.keyword == "-1") next.remove(activeGrp.field) else next[activeGrp.field] = opt.keyword
                                        homeState.pgcFilters = next
                                    }
                                }
                            }
                        }
                    }
                }
            }
            HomeTab.LIVE -> {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(BiliLiveArea.entries.size, key = { "live_${BiliLiveArea.entries[it].parentAreaId}" }) { i ->
                        val area = BiliLiveArea.entries[i]
                        OndaFocusPill(
                            label = area.label,
                            active = (homeState.activeLiveArea == area),
                            modifier = if (i == 0) Modifier.focusRequester(subBarFirstFocus) else Modifier
                        ) {
                            if (homeState.activeLiveArea == area) homeState.refreshNonce++
                            else homeState.activeLiveArea = area
                        }
                    }
                }
            }
            HomeTab.MINE -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        MineSubTab.entries.forEachIndexed { i, sub ->
                            OndaFocusPill(
                                label = sub.label,
                                active = (homeState.activeMineSub == sub),
                                modifier = if (i == 0) Modifier.focusRequester(subBarFirstFocus) else Modifier
                            ) {
                                if (homeState.activeMineSub == sub) homeState.refreshNonce++
                                else homeState.activeMineSub = sub
                            }
                        }
                    }
                    if (homeState.activeMineSub == MineSubTab.FAV && homeState.favFolders.size > 1) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            items(homeState.favFolders.size, key = { "fav_${homeState.favFolders[it].id}" }) { i ->
                                val f = homeState.favFolders[i]
                                OndaFocusPill("${f.title} (${f.mediaCount})", active = (homeState.activeFavId == f.id)) {
                                    homeState.activeFavId = f.id
                                }
                            }
                        }
                    }
                }
            }
        }

        // ==================== MAIN CONTENT GRID ====================
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                homeState.loading -> OndaSkeletonGrid()
                homeState.errorMsg != null && ((isPosterGrid && homeState.pgcItems.isEmpty()) || (!isPosterGrid && homeState.items.isEmpty())) -> {
                    val retryFocus = remember { FocusRequester() }
                    var errFocused by remember { mutableStateOf(false) }
                    LaunchedEffect(homeState.errorMsg) {
                        repeat(12) {
                            delay(30)
                            if (errFocused) return@LaunchedEffect
                            runCatching { retryFocus.requestFocus() }
                        }
                    }
                    Box(Modifier.fillMaxSize().onFocusChanged { errFocused = it.hasFocus }, contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(homeState.errorMsg!!, color = p.textSecondary, fontSize = 15.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OndaFocusPill("重试", active = true, modifier = Modifier.focusRequester(retryFocus)) { homeState.refreshNonce++ }
                                if (!settings.isLoggedIn) OndaFocusPill("去扫码登录") { onOpenLogin() }
                            }
                        }
                    }
                }
                isPosterGrid -> {
                    LazyVerticalGrid(
                        state = homeState.gridState,
                        columns = GridCells.Fixed(6),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        if (homeState.activeTab == HomeTab.PGC && homeState.pgcItems.size >= 3 && homeState.expandedFilterField == null) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "pgc_featured_carousel") {
                                PgcFeaturedCarouselBanner(
                                    items = homeState.pgcItems.take(5),
                                    onOpenPgc = onOpenPgc
                                )
                            }
                        }
                        itemsIndexed(homeState.pgcItems, key = { i, item -> "${item.seasonId}_$i" }, contentType = { _, _ -> "poster" }) { idx, item ->
                            val req = remember(idx) { cardRequesters.getOrPut(idx) { FocusRequester() } }
                            HomePgcPosterCard(item, Modifier.focusRequester(req)) {
                                homeState.lastClickedIndex = idx
                                homeState.lastClickedIndexByTab[cacheKey] = idx
                                onOpenPgc(item.seasonId)
                            }
                        }
                        if (homeState.loadingMore) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "pgc_loading_more") {
                                OndaFooterLoadMoreBar("正在加载更多")
                            }
                        }
                    }
                }
                else -> {
                    val lastVisibleVideoIdx by remember(homeState.gridState) {
                        derivedStateOf { homeState.gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                    }
                    LaunchedEffect(lastVisibleVideoIdx, homeState.items.size, homeState.gridState.isScrollInProgress) {
                        if (lastVisibleVideoIdx < 0 || homeState.items.isEmpty() || homeState.gridState.isScrollInProgress) return@LaunchedEffect
                        delay(120L)
                        if (homeState.gridState.isScrollInProgress) return@LaunchedEffect
                        val loader = coil.Coil.imageLoader(ctx)
                        val start = lastVisibleVideoIdx + 1
                        val end = (start + 4).coerceAtMost(homeState.items.size)
                        for (i in start until end) {
                            val u = homeState.items[i].coverUrl
                            if (u.isNotBlank()) {
                                loader.enqueue(
                                    ImageRequest.Builder(ctx)
                                        .data(u)
                                        .size(384, 216)
                                        .bitmapConfig(Bitmap.Config.RGB_565)
                                        .crossfade(false)
                                        .build()
                                )
                            }
                        }
                    }
                    LazyVerticalGrid(
                        state = homeState.gridState,
                        columns = GridCells.Fixed(settings.homeGridColumns.coerceIn(3, 4)),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(homeState.items, key = { idx, item -> "${item.bvid.ifBlank { "${item.liveRoomId}_${item.title.hashCode()}" }}#$idx" }, contentType = { _, _ -> "video" }) { idx, item ->
                            val req = remember(idx) { cardRequesters.getOrPut(idx) { FocusRequester() } }
                            val bvidKey = item.bvid.ifBlank { "${item.liveRoomId}_${item.title.hashCode()}" }
                            val bvidReq = remember(bvidKey) { bvidFocusMap.getOrPut(bvidKey) { FocusRequester() } }
                            HomeVideoCard(
                                card = item,
                                modifier = Modifier.focusRequester(req).focusRequester(bvidReq),
                                onLongClick = {
                                    val canDislikeHere = (homeState.activeTab == HomeTab.PARTITION) ||
                                        (homeState.activeTab == HomeTab.HOME && (homeState.activeHomeSub == HomeSubTab.RECOMMEND || homeState.activeHomeSub == HomeSubTab.POPULAR))
                                    val isWatchLaterTab = (homeState.activeTab == HomeTab.MINE && homeState.activeMineSub == MineSubTab.WATCH_LATER)
                                    if (!item.isLive && item.bvid.isNotBlank() && (canDislikeHere || isWatchLaterTab)) {
                                        suppressOkUntilMs = System.currentTimeMillis() + 650L
                                        val bvid = item.bvid
                                        val targetCacheKey = cacheKey
                                        val neighbor = homeState.items.getOrNull(idx + 1) ?: homeState.items.getOrNull(idx - 1)
                                        val neighborKey = neighbor?.let { it.bvid.ifBlank { "${it.liveRoomId}_${it.title.hashCode()}" } }
                                        if (neighborKey != null) {
                                            runCatching { bvidFocusMap[neighborKey]?.requestFocus() }
                                        }
                                        val nextItems = homeState.items.filterNot { it.bvid == bvid }
                                        homeState.items = nextItems
                                        homeState.tabCache[targetCacheKey]?.let { prev ->
                                            homeState.tabCache[targetCacheKey] = prev.copy(items = nextItems)
                                        }
                                        if (isWatchLaterTab) {
                                            if (item.aid > 0L) {
                                                scope.launch {
                                                    app.apiClient.removeFromWatchLater(item.aid)
                                                        .onSuccess { onToast(it) }
                                                        .onFailure { onToast(it.message ?: "移出稍后再看失败") }
                                                }
                                            } else {
                                                onToast("已从当前列表移除")
                                            }
                                        } else {
                                            app.preferences.update { st ->
                                                st.copy(dislikedBvids = (listOf(bvid) + st.dislikedBvids).distinct().take(120))
                                            }
                                            if (homeState.activeTab == HomeTab.HOME && homeState.activeHomeSub == HomeSubTab.RECOMMEND && homeState.pinnedRecommendUserId == settings.dedeUserId) {
                                                homeState.pinnedRecommendFeed = homeState.pinnedRecommendFeed?.copy(items = nextItems)
                                            }
                                            lastPagedAtLastIdx = (lastPagedAtLastIdx - 2).coerceAtLeast(-1)
                                            onToast("已标记不感兴趣，减少此类推荐")
                                            if (nextItems.size <= 12 && supportsPaging() && homeState.hasMore && !homeState.loadingMore) {
                                                fetchPage(homeState.pageNum + 1, isLoadMore = true)
                                            }
                                        }
                                        scope.launch {
                                            delay(50)
                                            if (neighborKey != null) {
                                                runCatching { bvidFocusMap[neighborKey]?.requestFocus() }
                                            } else {
                                                val tIdx = HomeTab.entries.indexOf(homeState.activeTab).coerceAtLeast(0)
                                                runCatching { tabRequesters[tIdx].requestFocus() }
                                            }
                                        }
                                    }
                                },
                                onClick = {
                                    homeState.lastClickedIndex = idx
                                    homeState.lastClickedIndexByTab[cacheKey] = idx
                                    onOpenPlayer(homeState.items, idx)
                                }
                            )
                        }
                        if (homeState.loadingMore) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "video_loading_more") {
                                OndaFooterLoadMoreBar("正在加载更多")
                            }
                        }
                    }
                }
            }
        }
    }
}

