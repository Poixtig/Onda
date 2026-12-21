package com.poixtig.onda

import com.poixtig.onda.data.api.*

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.poixtig.onda.data.api.BiliVideoCard
import com.poixtig.onda.ui.components.OndaExitConfirmDialog
import com.poixtig.onda.ui.components.OndaQrLoginDialog
import com.poixtig.onda.ui.components.OndaSearchOverlay
import com.poixtig.onda.ui.components.OndaSearchState
import com.poixtig.onda.ui.components.OndaSettingsDialog
import com.poixtig.onda.ui.components.OndaSplashScreen
import com.poixtig.onda.ui.home.OndaHomeScreen
import com.poixtig.onda.ui.home.OndaHomeState
import com.poixtig.onda.ui.home.CachedFeed
import com.poixtig.onda.ui.pgc.OndaPgcDetailScreen
import com.poixtig.onda.cast.OndaDlnaCallbacks
import com.poixtig.onda.cast.OndaDlnaCastReceiver
import com.poixtig.onda.cast.OndaDlnaSnapshot
import com.poixtig.onda.ui.player.OndaDlnaCastPlayerScreen
import com.poixtig.onda.ui.player.OndaDlnaPlayerController
import com.poixtig.onda.ui.player.OndaPlayerScreen
import com.poixtig.onda.ui.space.OndaUpSpaceScreen
import com.poixtig.onda.ui.space.OndaUpSpaceState
import com.poixtig.onda.ui.components.ondaLiquidGlassBackdrop
import com.poixtig.onda.ui.theme.OndaTheme
import com.poixtig.onda.update.OndaUpdateInfo
import com.poixtig.onda.update.OndaUpdater
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private sealed interface OndaRoute {
    data object Home : OndaRoute
    data object Search : OndaRoute
    data class UpSpace(val mid: Long, val name: String, val focusBvid: String = "") : OndaRoute
    data class PgcDetail(val seasonId: Long) : OndaRoute
    data class Player(val queue: List<BiliVideoCard>, val index: Int, val fromUpSpace: Boolean = false) : OndaRoute
    data class DlnaCast(val url: String, val title: String, val nonce: Long) : OndaRoute
}

class MainActivity : ComponentActivity() {
    private var savedTabIdx: Int = 0
    private var savedHomeSubIdx: Int = 0

    override fun attachBaseContext(newBase: Context) {
        val cfg = Configuration(newBase.resources.configuration).apply { fontScale = 1.0f }
        super.attachBaseContext(newBase.createConfigurationContext(cfg))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("onda_tab_idx", savedTabIdx)
        outState.putInt("onda_home_sub_idx", savedHomeSubIdx)
    }

    @OptIn(ExperimentalTvMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isRecreated = savedInstanceState != null
        savedTabIdx = savedInstanceState?.getInt("onda_tab_idx", 0) ?: 0
        savedHomeSubIdx = savedInstanceState?.getInt("onda_home_sub_idx", 0) ?: 0
        val app = application as OndaApp
        setContent {
            val settings by app.preferences.settings.collectAsState()
            val scope = rememberCoroutineScope()
            val homeState = remember {
                OndaHomeState().apply {
                    activeTab = com.poixtig.onda.ui.home.HomeTab.entries.getOrElse(savedTabIdx) { com.poixtig.onda.ui.home.HomeTab.HOME }
                    activeHomeSub = com.poixtig.onda.ui.home.HomeSubTab.entries.getOrElse(savedHomeSubIdx) { com.poixtig.onda.ui.home.HomeSubTab.RECOMMEND }
                }
            }
            LaunchedEffect(homeState.activeTab, homeState.activeHomeSub) {
                savedTabIdx = com.poixtig.onda.ui.home.HomeTab.entries.indexOf(homeState.activeTab).coerceAtLeast(0)
                savedHomeSubIdx = com.poixtig.onda.ui.home.HomeSubTab.entries.indexOf(homeState.activeHomeSub).coerceAtLeast(0)
            }
            val searchState = remember { OndaSearchState() }
            var lastPgcExitedEpId by remember { mutableLongStateOf(0L) }
            val upSpaceCache = remember {
                object : LinkedHashMap<Long, OndaUpSpaceState>(8, 0.75f, true) {
                    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, OndaUpSpaceState>?): Boolean = size > 5
                }
            }

            var showSplash by remember { mutableStateOf(!isRecreated) }
            var homeTopBarFocused by remember { mutableStateOf(false) }
            var routeStack by remember { mutableStateOf<List<OndaRoute>>(listOf(OndaRoute.Home)) }
            var showLogin by remember { mutableStateOf(false) }
            var showSettings by remember { mutableStateOf(false) }
            var showExitDialog by remember { mutableStateOf(false) }
            var jumpToTopSignal by remember { mutableIntStateOf(0) }
            var availableUpdate by remember { mutableStateOf<OndaUpdateInfo?>(null) }
            var toastMsg by remember { mutableStateOf<String?>(null) }
            val toastJobRef = remember { arrayOfNulls<Job>(1) }

            val currentRoute = routeStack.lastOrNull() ?: OndaRoute.Home

            fun pushRoute(r: OndaRoute) { routeStack = routeStack + r }
            fun popRoute() {
                if (routeStack.size > 1) routeStack = routeStack.dropLast(1)
            }
            fun showToast(m: String) {
                toastJobRef[0]?.cancel()
                toastMsg = m
                toastJobRef[0] = scope.launch { delay(2_400L); toastMsg = null }
            }
            fun safeRunOnUi(block: () -> Unit) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) block()
                }
            }
            val dlnaController = remember { OndaDlnaPlayerController() }
            var dlnaStatusText by remember { mutableStateOf("已关闭") }
            val dlnaReceiver = remember {
                OndaDlnaCastReceiver(
                    context = applicationContext,
                    callbacks = object : OndaDlnaCallbacks {
                        override fun onSetMediaUri(url: String, title: String) {
                            safeRunOnUi {
                                showLogin = false
                                showSettings = false
                                showExitDialog = false
                                val cleanStack = routeStack.filterNot { it is OndaRoute.DlnaCast || it is OndaRoute.Player }
                                routeStack = cleanStack + OndaRoute.DlnaCast(url, title.ifBlank { "投屏视频" }, System.nanoTime())
                                showToast("原生投屏已连接：${title.take(20).ifBlank { "正在播放" }}")
                            }
                        }
                        override fun onPlay() { safeRunOnUi { dlnaController.play() } }
                        override fun onPause() { safeRunOnUi { dlnaController.pause() } }
                        override fun onStop() {
                            safeRunOnUi {
                                if (routeStack.any { it is OndaRoute.DlnaCast }) {
                                    routeStack = routeStack.filterNot { it is OndaRoute.DlnaCast }.ifEmpty { listOf(OndaRoute.Home) }
                                }
                            }
                        }
                        override fun onSeek(positionMs: Long) { safeRunOnUi { dlnaController.seek(positionMs) } }
                        override fun getSnapshot(): OndaDlnaSnapshot = dlnaController.snapshot()
                    }
                )
            }
            val actLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
            DisposableEffect(actLifecycle, settings.dlnaCastEnabled) {
                val obs = androidx.lifecycle.LifecycleEventObserver { _, ev ->
                    when (ev) {
                        androidx.lifecycle.Lifecycle.Event.ON_START -> {
                            if (settings.dlnaCastEnabled) dlnaReceiver.start()
                        }
                        androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                            dlnaReceiver.stop()
                        }
                        else -> Unit
                    }
                }
                actLifecycle.lifecycle.addObserver(obs)
                onDispose { actLifecycle.lifecycle.removeObserver(obs) }
            }
            DisposableEffect(Unit) {
                onDispose { dlnaReceiver.shutdown() }
            }
            LaunchedEffect(settings.dlnaCastEnabled) {
                if (settings.dlnaCastEnabled) {
                    dlnaReceiver.start()
                    delay(400L)
                    dlnaStatusText = dlnaReceiver.statusSummary()
                } else {
                    dlnaReceiver.stop()
                    dlnaStatusText = "已关闭"
                }
            }

            // Cold-start parallel WBI + Recommend preload behind redrawn Little-TV Splash
            LaunchedEffect(Unit) {
                val startMs = System.currentTimeMillis()
                withTimeoutOrNull(3_000L) {
                    app.apiClient.ensureBootstrap()
                    app.apiClient.fetchRecommend(1).onSuccess { list ->
                        if (list.isNotEmpty()) {
                            val curSt = app.preferences.settings.value
                            val acct = if (curSt.isLoggedIn) curSt.dedeUserId.ifBlank { "auth" } else "anon"
                            val recKey = "${com.poixtig.onda.ui.home.HomeTab.HOME.name}|${com.poixtig.onda.ui.home.HomeSubTab.RECOMMEND.name}|${com.poixtig.onda.ui.home.PgcSubTab.BANGUMI_RANK.name}||o=${homeState.pgcOrder}|p=${com.poixtig.onda.data.api.BiliPartition.ANIME.rid}|l=${com.poixtig.onda.data.api.BiliLiveArea.RECOMMEND.parentAreaId}|m=${com.poixtig.onda.ui.home.MineSubTab.HISTORY.name}|fav=0|$acct"
                            val feed = CachedFeed(items = list, pageNum = 1, hasMore = true)
                            homeState.tabCache[recKey] = feed
                            homeState.pinnedRecommendFeed = feed
                            homeState.pinnedRecommendUserId = acct
                            if (homeState.activeTab == com.poixtig.onda.ui.home.HomeTab.HOME &&
                                homeState.activeHomeSub == com.poixtig.onda.ui.home.HomeSubTab.RECOMMEND
                            ) {
                                homeState.items = list
                                homeState.loadedKey = "${homeState.buildCacheKey(curSt.isLoggedIn, curSt.dedeUserId)}|${homeState.refreshNonce}"
                                homeState.loading = false
                            }
                            if (curSt.startupAutoPlayRecommend && routeStack.size == 1 && routeStack.first() == OndaRoute.Home) {
                                pushRoute(OndaRoute.Player(list, 0))
                            }
                        }
                    }
                }
                if (!isRecreated) {
                    val elapsed = System.currentTimeMillis() - startMs
                    if (elapsed < 1150L) delay(1150L - elapsed)
                }
                showSplash = false
            }

            // Proactively preload all 追番 & 影视 filter conditions in background so switching tabs is 0ms instant
            LaunchedEffect(Unit) {
                delay(1_200L)
                listOf(1, 4, 2, 5, 3, 7).forEach { st ->
                    launch { app.apiClient.fetchPgcConditions(st) }
                }
            }

            LaunchedEffect(Unit) {
                delay(4_500L)
                OndaUpdater.checkLatest(app.httpClient, app.preferences.settings.value.updateChannel).onSuccess { availableUpdate = it }
            }

            // Zero-latency Home BACK behavior:
            // - Inside content grid -> 0ms jump to Top Channel Bar
            // - Already on Top Channel Bar -> 0ms open Exit Confirmation Dialog
            BackHandler(enabled = (!showSplash && currentRoute == OndaRoute.Home && !showLogin && !showSettings && !showExitDialog)) {
                if (!homeTopBarFocused && (homeState.gridState.firstVisibleItemIndex > 0 || homeState.items.isNotEmpty() || homeState.pgcItems.isNotEmpty())) {
                    jumpToTopSignal++
                } else {
                    showExitDialog = true
                }
            }

            OndaTheme(mode = settings.themeMode, glassMode = settings.liquidGlassMode, reduceMotion = settings.reduceMotion) {
                Box(Modifier.fillMaxSize()) {
                    if (!showSplash) {
                        // Keep active Player alive (paused, zero buffer loss) when user opens UP Space from Player!
                        val activePlayerRoute = routeStack.lastOrNull { it is OndaRoute.Player } as? OndaRoute.Player
                        val isPlayerUnderUpSpace = (currentRoute is OndaRoute.UpSpace && activePlayerRoute != null)

                        if (activePlayerRoute != null && (currentRoute == activePlayerRoute || isPlayerUnderUpSpace)) {
                            key(System.identityHashCode(activePlayerRoute)) {
                                OndaPlayerScreen(
                                    app = app,
                                    initialQueue = activePlayerRoute.queue,
                                    initialIndex = activePlayerRoute.index,
                                    fromUpSpace = activePlayerRoute.fromUpSpace,
                                    isBackgrounded = isPlayerUnderUpSpace,
                                    onOpenUpSpace = { mid, name, bvid -> pushRoute(OndaRoute.UpSpace(mid, name, bvid)) },
                                    onExit = { target ->
                                        val prevRoute = routeStack.dropLast(1).lastOrNull()
                                        val curSt = app.preferences.settings.value
                                        val disliked = curSt.dislikedBvids.toHashSet()
                                        val shouldFilterHome = homeState.activeTab == com.poixtig.onda.ui.home.HomeTab.HOME ||
                                            homeState.activeTab == com.poixtig.onda.ui.home.HomeTab.PARTITION
                                        if (disliked.isNotEmpty() && shouldFilterHome) {
                                            val cleaned = homeState.items.filterNot { it.bvid in disliked }
                                            if (cleaned.size != homeState.items.size) {
                                                homeState.items = cleaned
                                                val ck = homeState.buildCacheKey(curSt.isLoggedIn, curSt.dedeUserId)
                                                homeState.tabCache[ck]?.let { prev -> homeState.tabCache[ck] = prev.copy(items = cleaned) }
                                            }
                                        }
                                        if (disliked.isNotEmpty()) {
                                            homeState.pinnedRecommendFeed?.let { pf ->
                                                homeState.pinnedRecommendFeed = pf.copy(items = pf.items.filterNot { it.bvid in disliked })
                                            }
                                        }
                                        when (prevRoute) {
                                            OndaRoute.Home, null -> {
                                                val matchedIdx = when {
                                                    target.liveRoomId > 0L -> homeState.items.indexOfFirst { it.liveRoomId == target.liveRoomId }
                                                    target.bvid.isNotBlank() -> homeState.items.indexOfFirst { it.bvid == target.bvid }
                                                    else -> -1
                                                }
                                                if (matchedIdx >= 0) {
                                                    homeState.lastClickedIndex = matchedIdx
                                                    homeState.lastClickedIndexByTab[homeState.buildCacheKey(curSt.isLoggedIn, curSt.dedeUserId)] = matchedIdx
                                                }
                                            }
                                            is OndaRoute.UpSpace -> {
                                                val upSt = upSpaceCache[prevRoute.mid]
                                                if (upSt != null && target.bvid.isNotBlank()) {
                                                    val matchedIdx = upSt.videos.indexOfFirst { it.bvid == target.bvid }
                                                    if (matchedIdx >= 0) upSt.lastClickedIndex = matchedIdx
                                                }
                                            }
                                            OndaRoute.Search -> {
                                                val matchedIdx = when {
                                                    target.liveRoomId > 0L -> searchState.liveResults.indexOfFirst { it.liveRoomId == target.liveRoomId }
                                                    target.bvid.isNotBlank() -> searchState.videoResults.indexOfFirst { it.bvid == target.bvid }
                                                    else -> -1
                                                }
                                                if (matchedIdx >= 0) searchState.lastClickedIndex = matchedIdx
                                            }
                                            is OndaRoute.PgcDetail -> {
                                                if (target.epId > 0L) lastPgcExitedEpId = target.epId
                                            }
                                            else -> Unit
                                        }
                                        popRoute()
                                    }
                                )
                            }
                        }

                        when (val r = currentRoute) {
                            OndaRoute.Home -> Box(Modifier.fillMaxSize().ondaLiquidGlassBackdrop(active = showSettings || showLogin)) {
                                OndaHomeScreen(
                                    app = app,
                                    settings = settings,
                                    homeState = homeState,
                                    hasUpdate = availableUpdate != null,
                                    jumpToTopSignal = jumpToTopSignal,
                                    onTopBarFocusChanged = { homeTopBarFocused = it },
                                    onToast = { showToast(it) },
                                    onOpenPlayer = { list, idx -> pushRoute(OndaRoute.Player(list, idx)) },
                                    onOpenPgc = { sid -> lastPgcExitedEpId = 0L; pushRoute(OndaRoute.PgcDetail(sid)) },
                                    onOpenSearch = { pushRoute(OndaRoute.Search) },
                                    onOpenLogin = { showLogin = true },
                                    onOpenSettings = { showSettings = true }
                                )
                            }
                            OndaRoute.Search -> OndaSearchOverlay(
                                app = app,
                                searchState = searchState,
                                onPlayQueue = { list, idx -> pushRoute(OndaRoute.Player(list, idx)) },
                                onOpenPgc = { sid -> lastPgcExitedEpId = 0L; pushRoute(OndaRoute.PgcDetail(sid)) },
                                onOpenUpSpace = { mid, name -> pushRoute(OndaRoute.UpSpace(mid, name)) },
                                onDismiss = { searchState.showResultScreen = false; searchState.lastClickedIndex = -1; popRoute() }
                            )
                            is OndaRoute.UpSpace -> {
                                val upSt = remember(r.mid) { upSpaceCache.getOrPut(r.mid) { OndaUpSpaceState(r.mid) } }
                                OndaUpSpaceScreen(
                                    app = app,
                                    upState = upSt,
                                    initialName = r.name,
                                    focusBvid = r.focusBvid,
                                    onOpenPlayer = { list, idx ->
                                        // Replace any backgrounded player cleanly when starting a new video from UP space
                                        routeStack = routeStack.filterNot { it is OndaRoute.Player } + OndaRoute.Player(list, idx, fromUpSpace = true)
                                    },
                                    onBack = { popRoute() }
                                )
                            }
                            is OndaRoute.PgcDetail -> OndaPgcDetailScreen(
                                app = app,
                                seasonId = r.seasonId,
                                lastExitedEpId = lastPgcExitedEpId,
                                onPlayQueue = { list, idx -> pushRoute(OndaRoute.Player(list, idx)) },
                                onBack = { popRoute() }
                            )
                            is OndaRoute.Player -> Unit
                            is OndaRoute.DlnaCast -> key(r.nonce) {
                                OndaDlnaCastPlayerScreen(
                                    app = app,
                                    url = r.url,
                                    title = r.title,
                                    controller = dlnaController,
                                    onExit = {
                                        routeStack = routeStack.filterNot { it is OndaRoute.DlnaCast }.ifEmpty { listOf(OndaRoute.Home) }
                                    }
                                )
                            }
                        }
                    }

                    if (showLogin) {
                        OndaQrLoginDialog(
                            app = app,
                            onSuccess = {
                                showLogin = false
                                homeState.tabCache.clear()
                                homeState.pinnedRecommendFeed = null
                                homeState.pinnedRecommendUserId = ""
                                homeState.loadedKey = ""
                                homeState.refreshNonce++
                                showToast("登录成功")
                            },
                            onDismiss = { showLogin = false }
                        )
                    }

                    if (showSettings) {
                        OndaSettingsDialog(
                            app = app,
                            settings = settings,
                            availableUpdate = availableUpdate,
                            onUpdateFound = { availableUpdate = it },
                            dlnaStatusText = dlnaStatusText,
                            onToast = { showToast(it) },
                            onLogoutCleared = {
                                homeState.tabCache.clear()
                                homeState.pinnedRecommendFeed = null
                                homeState.pinnedRecommendUserId = ""
                                homeState.favFolders = emptyList()
                                homeState.activeFavId = 0L
                                homeState.loadedKey = ""
                                homeState.refreshNonce++
                            },
                            onDismiss = { showSettings = false }
                        )
                    }

                    if (showExitDialog) {
                        OndaExitConfirmDialog(
                            onConfirmExit = { finish() },
                            onDismiss = { showExitDialog = false }
                        )
                    }

                    AnimatedVisibility(
                        visible = showSplash,
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        OndaSplashScreen()
                    }

                    toastMsg?.let { m ->
                        Box(
                            Modifier.align(Alignment.TopCenter).padding(top = 24.dp)
                                .background(Color(0xEE18191C), RoundedCornerShape(10.dp))
                                .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(10.dp))
                                .padding(horizontal = 18.dp, vertical = 8.dp)
                        ) {
                            Text(m, color = Color(0xFFE4E7ED), fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}
