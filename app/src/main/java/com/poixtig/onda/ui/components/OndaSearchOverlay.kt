package com.poixtig.onda.ui.components

import com.poixtig.onda.data.api.*

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.poixtig.onda.OndaApp
import com.poixtig.onda.data.api.BiliVideoCard
import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import com.poixtig.onda.ui.theme.LocalOndaPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaSearchOverlay(
    app: OndaApp,
    searchState: OndaSearchState = remember { OndaSearchState() },
    onPlayQueue: (List<BiliVideoCard>, Int) -> Unit,
    onOpenPgc: (Long) -> Unit,
    onOpenUpSpace: (Long, String) -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalOndaPalette.current
    val ctx = LocalContext.current
    val view = LocalView.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val settings by app.preferences.settings.collectAsState()

    val searchBtnFocus = remember { FocusRequester() }
    val imeFieldFocus = remember { FocusRequester() }
    val firstResultFocus = remember { FocusRequester() }
    val firstSuggestFocus = remember { FocusRequester() }
    val firstHotFocus = remember { FocusRequester() }
    val resultTabRequesters = remember { SearchFilterTab.values().map { FocusRequester() } }
    val searchGridState = searchState.gridState
    val resultCardFocusMap = remember { mutableMapOf<Int, FocusRequester>() }

    var query by remember(searchState) { mutableStateOf(searchState.query) }
    var showResultScreen by remember(searchState) { mutableStateOf(searchState.showResultScreen) }
    var filterTab by remember(searchState) { mutableStateOf(searchState.filterTab) }
    var sortOrder by remember(searchState) { mutableStateOf(searchState.sortOrder) }
    var imeMode by remember { mutableStateOf(false) }
    var useNineKey by remember { mutableStateOf(true) }
    var t9Digits by remember { mutableStateOf("") }
    var pinyinBuffer by remember { mutableStateOf("") }
    var hotWords by remember { mutableStateOf<List<String>>(emptyList()) }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }

    var videoResults by remember(searchState) { mutableStateOf(searchState.videoResults) }
    var pgcResults by remember(searchState) { mutableStateOf(searchState.pgcResults) }
    var userResults by remember(searchState) { mutableStateOf(searchState.userResults) }
    var liveResults by remember(searchState) { mutableStateOf(searchState.liveResults) }

    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var searchPage by remember(searchState) { mutableIntStateOf(searchState.searchPage) }
    var searchHasMore by remember(searchState) { mutableStateOf(searchState.searchHasMore) }
    var activeSearchKw by remember(searchState) { mutableStateOf(searchState.activeSearchKw) }

    LaunchedEffect(query, showResultScreen, filterTab, sortOrder, activeSearchKw, videoResults, pgcResults, userResults, liveResults, searchPage, searchHasMore) {
        searchState.query = query
        searchState.showResultScreen = showResultScreen
        searchState.filterTab = filterTab
        searchState.sortOrder = sortOrder
        searchState.activeSearchKw = activeSearchKw
        searchState.videoResults = videoResults
        searchState.pgcResults = pgcResults
        searchState.userResults = userResults
        searchState.liveResults = liveResults
        searchState.searchPage = searchPage
        searchState.searchHasMore = searchHasMore
    }

    LaunchedEffect(activeSearchKw, filterTab) {
        resultCardFocusMap.clear()
    }

    LaunchedEffect(showResultScreen, searchState.lastClickedIndex, filterTab, videoResults.size, pgcResults.size, userResults.size, liveResults.size) {
        if (showResultScreen && !loading) {
            val maxIdx = when (filterTab) {
                SearchFilterTab.VIDEO -> videoResults.lastIndex
                SearchFilterTab.BANGUMI, SearchFilterTab.CINEMA -> pgcResults.lastIndex
                SearchFilterTab.USER -> userResults.lastIndex
                SearchFilterTab.LIVE -> liveResults.lastIndex
            }
            if (maxIdx >= 0 && searchState.lastClickedIndex >= 0) {
                val tIdx = searchState.lastClickedIndex.coerceIn(0, maxIdx)
                val vis = searchGridState.layoutInfo.visibleItemsInfo.any { it.index == tIdx }
                if (!vis) {
                    runCatching { searchGridState.scrollToItem((tIdx - 4).coerceAtLeast(0)) }
                }
                repeat(16) {
                    delay(35)
                    val req = resultCardFocusMap[tIdx]
                    if (req != null) {
                        val ok = runCatching { req.requestFocus(); true }.getOrDefault(false)
                        if (ok) return@LaunchedEffect
                    }
                }
                runCatching { resultCardFocusMap[0]?.requestFocus() ?: resultTabRequesters[0].requestFocus() }
            }
        }
    }
    var err by remember { mutableStateOf<String?>(null) }

    val keys = remember {
        listOf("A","B","C","D","E","F","G","H","I","J","K","L","M","N","O","P","Q","R","S","T","U","V","W","X","Y","Z","1","2","3","4","5","6","7","8","9","0")
    }

    fun enterImeMode() {
        imeMode = true
        scope.launch {
            delay(40)
            runCatching { imeFieldFocus.requestFocus() }
            keyboard?.show()
            runCatching {
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    fun exitImeMode() {
        imeMode = false
        keyboard?.hide()
        scope.launch { delay(40); runCatching { searchBtnFocus.requestFocus() } }
    }

    fun doSearch(keywordOverride: String? = null, tabOverride: SearchFilterTab? = null, sortOverride: SearchSortOrder? = null) {
        val kw = (keywordOverride ?: query).trim()
        val tab = tabOverride ?: filterTab
        val sort = sortOverride ?: sortOrder
        if (sortOverride != null) sortOrder = sortOverride
        if (kw.isBlank()) return
        if (keywordOverride != null) query = kw
        if (tabOverride != null) filterTab = tabOverride
        imeMode = false
        keyboard?.hide()
        showResultScreen = true
        app.preferences.update { st -> st.copy(searchHistory = (listOf(kw) + st.searchHistory.filter { it != kw }).take(10)) }
        loading = true; loadingMore = false; err = null; searchPage = 1; searchHasMore = true; activeSearchKw = kw
        scope.launch {
            when (tab) {
                SearchFilterTab.VIDEO -> {
                    app.apiClient.searchVideos(kw, 1, sortOrder.apiOrder)
                        .onSuccess { firstPage ->
                            videoResults = firstPage
                            if (firstPage.isEmpty()) {
                                err = "未找到相关视频"
                                searchHasMore = false
                            } else { searchHasMore = firstPage.size >= 18 }
                        }
                        .onFailure { err = it.message ?: "搜索失败"; searchHasMore = false }
                }
                SearchFilterTab.BANGUMI, SearchFilterTab.CINEMA -> {
                    val st = if (tab == SearchFilterTab.BANGUMI) "media_bangumi" else "media_ft"
                    app.apiClient.searchPgc(kw, st)
                        .onSuccess {
                            pgcResults = it
                            searchHasMore = false
                            if (it.isEmpty()) err = "未找到相关${tab.label}"
                        }
                        .onFailure { err = it.message ?: "搜索失败"; searchHasMore = false }
                }
                SearchFilterTab.USER -> {
                    app.apiClient.searchUsers(kw, 1)
                        .onSuccess {
                            userResults = it
                            searchHasMore = it.size >= 18
                            if (it.isEmpty()) err = "未找到相关 UP 主"
                        }
                        .onFailure { err = it.message ?: "搜索用户失败"; searchHasMore = false }
                }
                SearchFilterTab.LIVE -> {
                    app.apiClient.searchLiveRooms(kw, 1)
                        .onSuccess {
                            liveResults = it
                            searchHasMore = it.size >= 18
                            if (it.isEmpty()) err = "未找到相关直播间"
                        }
                        .onFailure { err = it.message ?: "搜索直播失败"; searchHasMore = false }
                }
            }
            loading = false
            val got = when (tab) {
                SearchFilterTab.VIDEO -> videoResults.isNotEmpty()
                SearchFilterTab.BANGUMI, SearchFilterTab.CINEMA -> pgcResults.isNotEmpty()
                SearchFilterTab.USER -> userResults.isNotEmpty()
                SearchFilterTab.LIVE -> liveResults.isNotEmpty()
            }
            delay(80)
            if (got) runCatching { firstResultFocus.requestFocus() }
            else {
                val tIdx = SearchFilterTab.values().indexOf(tab)
                if (tIdx in resultTabRequesters.indices) runCatching { resultTabRequesters[tIdx].requestFocus() }
            }
        }
    }

    fun loadMoreSearch() {
        if (loading || loadingMore || !searchHasMore || activeSearchKw.isBlank()) return
        loadingMore = true
        val targetKw = activeSearchKw
        val targetTab = filterTab
        val nextPage = searchPage + 1
        scope.launch {
            try {
                when (targetTab) {
                    SearchFilterTab.VIDEO -> {
                        app.apiClient.searchVideos(targetKw, nextPage, sortOrder.apiOrder).onSuccess { more ->
                            if (activeSearchKw != targetKw || filterTab != targetTab) return@onSuccess
                            val seen = videoResults.map { it.bvid }.toHashSet()
                            val fresh = more.filter { it.bvid !in seen }
                            if (fresh.isNotEmpty()) { videoResults = videoResults + fresh; searchPage = nextPage } else searchHasMore = false
                        }
                    }
                    SearchFilterTab.USER -> {
                        app.apiClient.searchUsers(targetKw, nextPage).onSuccess { more ->
                            if (activeSearchKw != targetKw || filterTab != targetTab) return@onSuccess
                            val seen = userResults.map { it.mid }.toHashSet()
                            val fresh = more.filter { it.mid !in seen }
                            if (fresh.isNotEmpty()) { userResults = userResults + fresh; searchPage = nextPage } else searchHasMore = false
                        }
                    }
                    SearchFilterTab.LIVE -> {
                        app.apiClient.searchLiveRooms(targetKw, nextPage).onSuccess { more ->
                            if (activeSearchKw != targetKw || filterTab != targetTab) return@onSuccess
                            val seen = liveResults.map { it.liveRoomId }.toHashSet()
                            val fresh = more.filter { it.liveRoomId !in seen }
                            if (fresh.isNotEmpty()) { liveResults = liveResults + fresh; searchPage = nextPage } else searchHasMore = false
                        }
                    }
                    else -> searchHasMore = false
                }
            } finally { loadingMore = false }
        }
    }

    val searchNearBottom by remember {
        derivedStateOf {
            val last = searchGridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val total = searchGridState.layoutInfo.totalItemsCount
            total > 0 && last >= total - 6
        }
    }
    LaunchedEffect(searchNearBottom, videoResults.size, userResults.size, liveResults.size) {
        if (showResultScreen && searchNearBottom) loadMoreSearch()
    }

    LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { OndaPinyinEngine.ensureLoaded(ctx) }
        delay(60)
        runCatching { searchBtnFocus.requestFocus() }
        hotWords = app.apiClient.fetchHotSearch().getOrDefault(emptyList())
    }

    var localMatches by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(query) {
        val clean = query.trim()
        if (clean.isBlank()) {
            localMatches = emptyList()
            suggestions = emptyList()
            return@LaunchedEffect
        }
        val local = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            OndaPinyinEngine.lookupCandidates(ctx, clean, isT9 = false, limit = 10)
        }
        localMatches = local
        delay(150L)
        val online = app.apiClient.fetchSearchSuggest(clean).getOrDefault(emptyList())
        suggestions = (online + local).distinct().take(12)
    }

    var lanSearchUrl by remember { mutableStateOf<String?>(null) }
    var lanSearchQr by remember { mutableStateOf<ImageBitmap?>(null) }
    var crossWheelKey by remember { mutableStateOf<Pair<String, String>?>(null) }
    val crossWheelFocus = remember { FocusRequester() }
    val nineKeyFocusMap = remember { mutableMapOf<String, FocusRequester>() }
    var lastWheelDigit by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        val base = app.lanLogServer.start(scope) { remoteKw ->
            scope.launch(kotlinx.coroutines.Dispatchers.Main) {
                if (remoteKw.isNotBlank()) doSearch(remoteKw, SearchFilterTab.VIDEO)
            }
        }
        if (base != null) {
            val sUrl = "${base.trimEnd('/')}/search"
            lanSearchUrl = sUrl
            lanSearchQr = runCatching { generateQrBitmap(sUrl, 280) }.getOrNull()
        }
        onDispose { app.lanLogServer.stop() }
    }

    LaunchedEffect(crossWheelKey) {
        if (crossWheelKey != null) {
            withFrameNanos {}
            runCatching { crossWheelFocus.requestFocus() }
        } else if (lastWheelDigit.isNotEmpty()) {
            val restoreDigit = lastWheelDigit
            lastWheelDigit = ""
            runCatching { nineKeyFocusMap[restoreDigit]?.requestFocus() }
        }
    }

    fun handleSearchBack() {
        when {
            crossWheelKey != null -> crossWheelKey = null
            imeMode -> exitImeMode()
            showResultScreen -> {
                showResultScreen = false
                searchState.lastClickedIndex = -1
                scope.launch { delay(60); runCatching { searchBtnFocus.requestFocus() } }
            }
            else -> onDismiss()
        }
    }

    BackHandler(enabled = true) { handleSearchBack() }

    Box(
        Modifier.fillMaxSize().background(p.background)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BACK) {
                    handleSearchBack()
                    true
                } else false
            }
            .padding(24.dp)
    ) {
        if (!showResultScreen) {
            // ================= STAGE 1: 3-Column Zero-Roundtrip TV Search (Cross-Wheel 9-Key | Instant Initialism/Online Suggest | Phone WeChat QR) =================
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                OndaTvKeyboardPanel(
                    query = query,
                    pinyinCandidates = localMatches,
                    imeMode = imeMode,
                    useNineKey = useNineKey,
                    crossWheelKey = crossWheelKey,
                    lastWheelDigit = lastWheelDigit,
                    searchBtnFocus = searchBtnFocus,
                    crossWheelFocus = crossWheelFocus,
                    nineKeyFocusMap = nineKeyFocusMap,
                    onQueryChange = { query = it },
                    onToggleNineKey = { useNineKey = !useNineKey; crossWheelKey = null },
                    onEnterIme = { enterImeMode() },
                    onExitIme = { exitImeMode() },
                    onDoSearch = { kw -> doSearch(kw) },
                    onOpenCrossWheel = { d, l -> lastWheelDigit = d; crossWheelKey = d to l },
                    onCloseCrossWheel = { crossWheelKey = null },
                    onCommitCandidate = { word -> query = applyOndaPinyinCandidate(query, word) },
                    onDismiss = onDismiss
                )

                Column(
                    Modifier.weight(1f).fillMaxHeight()
                        .tvOsGlassSurface(RoundedCornerShape(22.dp), dark = p.isDark)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val liveList = if (suggestions.isNotEmpty()) suggestions else localMatches
                    if (query.isNotBlank() && liveList.isNotEmpty()) {
                        Text("首字母 / 实时联想（点选直接搜索）", color = p.pink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.weight(1f)) {
                            items(liveList.size) { i ->
                                val sg = liveList[i]
                                var f by remember { mutableStateOf(false) }
                                Row(
                                    Modifier.fillMaxWidth()
                                        .let { if (i == 0) it.focusRequester(firstSuggestFocus) else it }
                                        .background(if (f) p.pink else p.surfaceElevated, RoundedCornerShape(10.dp))
                                        .border(1.dp, if (f) Color(0xFFE4E7ED) else p.border, RoundedCornerShape(10.dp))
                                        .onFocusChanged { f = it.isFocused }
                                        .focusable()
                                        .onPreviewKeyEvent { ev ->
                                            if (ev.type == KeyEventType.KeyDown && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                                                doSearch(sg, SearchFilterTab.VIDEO); true
                                            } else false
                                        }
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(sg, color = if (f) Color(0xFFE4E7ED) else p.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Text("搜索 ›", color = if (f) Color(0xFFE4E7ED) else p.textSecondary, fontSize = 12.sp)
                                }
                            }
                        }
                    } else {
                        if (settings.searchHistory.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Text("搜索历史", color = p.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                    OndaFocusPill("清空") { app.preferences.update { it.copy(searchHistory = emptyList()) } }
                                }
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(settings.searchHistory.size) { i ->
                                        val h = settings.searchHistory[i]
                                        OndaFocusPill(h) { doSearch(h, SearchFilterTab.VIDEO) }
                                    }
                                }
                            }
                        }
                        Text("B 站热搜榜", color = p.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                            items(hotWords.size) { i ->
                                val hw = hotWords[i]
                                var f by remember { mutableStateOf(false) }
                                Row(
                                    Modifier.fillMaxWidth()
                                        .let { if (i == 0) it.focusRequester(firstHotFocus) else it }
                                        .background(if (f) p.pink else p.surfaceElevated, RoundedCornerShape(10.dp))
                                        .border(1.dp, if (f) Color(0xFFE4E7ED) else p.border, RoundedCornerShape(10.dp))
                                        .onFocusChanged { f = it.isFocused }
                                        .focusable()
                                        .onPreviewKeyEvent { ev ->
                                            if (ev.type == KeyEventType.KeyDown && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                                                doSearch(hw, SearchFilterTab.VIDEO); true
                                            } else false
                                        }
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("${i + 1}", color = if (f) Color(0xFFE4E7ED) else if (i < 3) p.pink else p.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                                    Text(hw, color = if (f) Color(0xFFE4E7ED) else p.textPrimary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }

                Column(
                    Modifier.width(214.dp).fillMaxHeight()
                        .tvOsGlassSurface(RoundedCornerShape(22.dp), dark = p.isDark)
                        .padding(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("手机扫码秒输", color = p.pink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text("微信扫一扫，直接用手机输入法/语音发到电视", color = p.textSecondary, fontSize = 12.sp, lineHeight = 15.sp)
                    Spacer(Modifier.height(12.dp))
                    val qr = lanSearchQr
                    if (qr != null) {
                        Box(Modifier.size(164.dp).background(Color(0xFFE8EDF2), RoundedCornerShape(14.dp)).padding(8.dp)) {
                            Image(bitmap = qr, contentDescription = "扫码搜索", modifier = Modifier.fillMaxSize())
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(lanSearchUrl.orEmpty().removePrefix("http://"), color = p.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else {
                        Text("需连接局域网 Wi-Fi", color = p.textSecondary, fontSize = 12.sp)
                    }
                }
            }
        } else {
            // ================= STAGE 2: Dedicated Full-Screen 5-Tab Search Results Page (newBV Style) =================
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(p.surface, RoundedCornerShape(14.dp))
                        .border(1.dp, p.border, RoundedCornerShape(14.dp))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OndaFocusPill("← 修改搜索") {
                        showResultScreen = false
                        scope.launch { delay(60); runCatching { searchBtnFocus.requestFocus() } }
                    }
                    Text(
                        "「$activeSearchKw」",
                        color = p.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.width(6.dp))
                    SearchFilterTab.values().forEachIndexed { idx, tab ->
                        OndaFocusPill(
                            label = tab.label,
                            active = (filterTab == tab),
                            modifier = Modifier.focusRequester(resultTabRequesters[idx])
                        ) {
                            if (filterTab != tab) doSearch(activeSearchKw, tab)
                        }
                    }
                }

                if (filterTab == SearchFilterTab.VIDEO) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("排序：", color = p.textSecondary, fontSize = 12.sp)
                        SearchSortOrder.values().forEach { s ->
                            OndaFocusPill(s.label, active = (sortOrder == s)) {
                                if (sortOrder != s) doSearch(activeSearchKw, SearchFilterTab.VIDEO, s)
                            }
                        }
                    }
                }

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { OndaSearchRadarLoader("正在搜索「$activeSearchKw」") }
                        err != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(err!!, color = p.textSecondary, fontSize = 15.sp) }
                        filterTab == SearchFilterTab.VIDEO -> {
                            LazyVerticalGrid(
                                state = searchGridState,
                                columns = GridCells.Fixed(4),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                contentPadding = PaddingValues(4.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                itemsIndexed(videoResults, key = { i, v -> "${v.bvid}_$i" }) { idx, card ->
                                    val cReq = remember(filterTab, activeSearchKw, idx) { resultCardFocusMap.getOrPut(idx) { FocusRequester() } }
                                    val mod = if (idx == 0) Modifier.focusRequester(firstResultFocus).focusRequester(cReq) else Modifier.focusRequester(cReq)
                                    SearchVideoResultCard(card, mod) {
                                        searchState.lastClickedIndex = idx; onPlayQueue(videoResults, idx)
                                    }
                                }
                            }
                        }
                        filterTab == SearchFilterTab.BANGUMI || filterTab == SearchFilterTab.CINEMA -> {
                            LazyVerticalGrid(
                                state = searchGridState,
                                columns = GridCells.Fixed(6),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                                contentPadding = PaddingValues(4.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                itemsIndexed(pgcResults, key = { i, v -> "${v.seasonId}_$i" }) { idx, item ->
                                    val cReq = remember(filterTab, activeSearchKw, idx) { resultCardFocusMap.getOrPut(idx) { FocusRequester() } }
                                    val mod = if (idx == 0) Modifier.focusRequester(firstResultFocus).focusRequester(cReq) else Modifier.focusRequester(cReq)
                                    SearchPgcResultCard(item, mod) {
                                        searchState.lastClickedIndex = idx; onOpenPgc(item.seasonId)
                                    }
                                }
                            }
                        }
                        filterTab == SearchFilterTab.USER -> {
                            LazyVerticalGrid(
                                state = searchGridState,
                                columns = GridCells.Fixed(3),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                                contentPadding = PaddingValues(4.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                itemsIndexed(userResults, key = { i, u -> "${u.mid}_$i" }) { idx, user ->
                                    val cReq = remember(filterTab, activeSearchKw, idx) { resultCardFocusMap.getOrPut(idx) { FocusRequester() } }
                                    val mod = if (idx == 0) Modifier.focusRequester(firstResultFocus).focusRequester(cReq) else Modifier.focusRequester(cReq)
                                    SearchUserResultCard(user, mod) {
                                        searchState.lastClickedIndex = idx; onOpenUpSpace(user.mid, user.uname)
                                    }
                                }
                            }
                        }
                        filterTab == SearchFilterTab.LIVE -> {
                            LazyVerticalGrid(
                                state = searchGridState,
                                columns = GridCells.Fixed(4),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                contentPadding = PaddingValues(4.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                itemsIndexed(liveResults, key = { i, v -> "${v.liveRoomId}_$i" }) { idx, card ->
                                    val cReq = remember(filterTab, activeSearchKw, idx) { resultCardFocusMap.getOrPut(idx) { FocusRequester() } }
                                    val mod = if (idx == 0) Modifier.focusRequester(firstResultFocus).focusRequester(cReq) else Modifier.focusRequester(cReq)
                                    SearchVideoResultCard(card, mod) {
                                        searchState.lastClickedIndex = idx; onPlayQueue(liveResults, idx)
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

