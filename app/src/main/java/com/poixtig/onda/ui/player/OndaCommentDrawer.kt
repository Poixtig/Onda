package com.poixtig.onda.ui.player

import com.poixtig.onda.data.api.*

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.poixtig.onda.OndaApp
import com.poixtig.onda.diag.OndaDiagnostics
import com.poixtig.onda.data.api.BiliCommentEmote
import com.poixtig.onda.data.api.BiliCommentItem
import com.poixtig.onda.ui.components.formatPubDate
import com.poixtig.onda.ui.components.OndaFocusPill
import com.poixtig.onda.ui.components.OndaFooterLoadMoreBar
import com.poixtig.onda.ui.components.OndaInlineWaveLoader
import com.poixtig.onda.ui.components.tvOsGlassSurface
import com.poixtig.onda.ui.theme.LocalOndaPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private sealed interface CommentRow {
    val rowKey: String
    data class Root(
        val comment: BiliCommentItem,
        val isExpanded: Boolean,
        val isLoadingSub: Boolean
    ) : CommentRow {
        override val rowKey: String = "root_${comment.rpid}"
    }
    data class SubReply(
        val parentRpid: Long,
        val reply: BiliCommentItem,
        val indexInParent: Int
    ) : CommentRow {
        override val rowKey: String = "sub_${parentRpid}_${reply.rpid}_$indexInParent"
    }
    data class LoadMoreSub(
        val parentRpid: Long,
        val currentPage: Int,
        val totalPages: Int,
        val totalCount: Int,
        val isLoading: Boolean
    ) : CommentRow {
        override val rowKey: String = "pager_$parentRpid"
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaCommentDrawer(
    app: OndaApp,
    aid: Long,
    bvid: String = "",
    initialTotalCount: Long = 0L,
    commentCache: MutableMap<Pair<Long, Int>, BiliCommentPage>? = null,
    onDismiss: () -> Unit
) {
    val p = LocalOndaPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var sortMode by remember { mutableIntStateOf(3) } // 3=最热, 2=最新
    val listState = remember(aid, bvid, sortMode) { LazyListState() }
    val firstFocus = remember { FocusRequester() }
    val rootFocusMap = remember { mutableMapOf<Long, FocusRequester>() }
    val subReplyFocusMap = remember { mutableMapOf<Long, FocusRequester>() }
    var pendingExpandParentRpid by remember { mutableLongStateOf(0L) }
    var pendingExpandPrevCount by remember { mutableIntStateOf(0) }
    var pendingCollapseFocusRpid by remember { mutableLongStateOf(0L) }
    var readingComment by remember { mutableStateOf<BiliCommentItem?>(null) }
    var readingReturnRpid by remember { mutableLongStateOf(0L) }
    val readerFocus = remember { FocusRequester() }

    val initialCached = remember(aid) { if (aid > 0L) commentCache?.get(aid to 3) else null }
    var comments by remember { mutableStateOf<List<BiliCommentItem>>(initialCached?.items.orEmpty()) }
    var resolvedAid by remember(aid, bvid) { mutableLongStateOf(aid) }
    var totalCommentCount by remember(aid, bvid, initialTotalCount) {
        mutableIntStateOf(maxOf(initialTotalCount.toInt().coerceAtLeast(0), initialCached?.totalCount ?: 0))
    }
    var nextOffset by remember { mutableStateOf(initialCached?.nextOffset.orEmpty()) }
    var retryNonce by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(initialCached == null) }
    var loadingMore by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(initialCached?.let { !it.isEnd } ?: true) }
    var err by remember { mutableStateOf<String?>(null) }
    val retryFocus = remember { FocusRequester() }

    // Expanded sub-replies map: parentRpid -> list of loaded replies
    var expandedReplies by remember { mutableStateOf<Map<Long, List<BiliCommentItem>>>(emptyMap()) }
    var replyPages by remember { mutableStateOf<Map<Long, Int>>(emptyMap()) }
    var replyTotals by remember { mutableStateOf<Map<Long, Int>>(emptyMap()) }
    var loadingReplyId by remember { mutableLongStateOf(0L) }
    var pagePickerRpid by remember { mutableLongStateOf(0L) }
    val pagePickerActiveFocus = remember { FocusRequester() }
    val pageTriggerFocusMap = remember { mutableMapOf<Long, FocusRequester>() }

    fun handleLayeredBack() {
        when {
            readingComment != null -> {
                val rpid = readingReturnRpid
                readingComment = null
                scope.launch {
                    delay(50)
                    runCatching { (rootFocusMap[rpid] ?: subReplyFocusMap[rpid])?.requestFocus() }
                }
            }
            pagePickerRpid != 0L -> {
                val backRpid = pagePickerRpid
                pagePickerRpid = 0L
                scope.launch { delay(50); runCatching { pageTriggerFocusMap[backRpid]?.requestFocus() } }
            }
            else -> onDismiss()
        }
    }

    BackHandler(enabled = true) { handleLayeredBack() }

    LaunchedEffect(aid, bvid, sortMode, retryNonce) {
        readingComment = null
        readingReturnRpid = 0L
        pendingExpandParentRpid = 0L
        pendingCollapseFocusRpid = 0L
        expandedReplies = emptyMap()
        replyPages = emptyMap()
        replyTotals = emptyMap()
        pagePickerRpid = 0L
        err = null

        var targetAid = if (aid > 0L) aid else resolvedAid
        val cachedPage = if (retryNonce == 0 && targetAid > 0L) commentCache?.get(targetAid to sortMode) else null
        if (cachedPage != null) {
            comments = cachedPage.items
            totalCommentCount = maxOf(totalCommentCount, cachedPage.totalCount, cachedPage.items.size)
            nextOffset = cachedPage.nextOffset
            hasMore = !cachedPage.isEnd
            loading = false
            delay(20)
            if (comments.isNotEmpty()) runCatching { firstFocus.requestFocus() }
            else runCatching { retryFocus.requestFocus() }
            return@LaunchedEffect
        }

        comments = emptyList()
        nextOffset = ""
        loading = true; hasMore = true
        if (targetAid <= 0L && bvid.isNotBlank()) {
            targetAid = withTimeoutOrNull(8_000L) {
                app.apiClient.fetchVideoDetail(bvid).getOrNull()?.aid ?: 0L
            } ?: 0L
        }
        resolvedAid = targetAid
        if (targetAid <= 0L) {
            OndaDiagnostics.log("Comment", "open aborted: aid=0 bvid=$bvid")
            loading = false
            err = "无法获取当前视频评论 ID"
            delay(40)
            runCatching { retryFocus.requestFocus() }
            return@LaunchedEffect
        }
        OndaDiagnostics.log("Comment", "open aid=$targetAid bvid=$bvid mode=$sortMode")
        val res = withTimeoutOrNull(10_000L) {
            app.apiClient.fetchVideoCommentsCursor(targetAid, "", sortMode)
        }
        if (res == null) {
            OndaDiagnostics.log("Comment", "timeout aid=$targetAid mode=$sortMode")
            err = "评论加载超时，请点击重试"
            hasMore = false
        } else {
            res.onSuccess { pageData ->
                comments = pageData.items
                totalCommentCount = maxOf(totalCommentCount, pageData.totalCount, pageData.items.size)
                nextOffset = pageData.nextOffset
                hasMore = !pageData.isEnd
                commentCache?.put(targetAid to sortMode, pageData)
            }.onFailure {
                OndaDiagnostics.logError("Comment", "load failed aid=$targetAid mode=$sortMode", it)
                err = it.message ?: "评论加载失败"
                hasMore = false
            }
        }
        loading = false
        delay(30)
        if (comments.isNotEmpty()) {
            runCatching { firstFocus.requestFocus() }
        } else {
            runCatching { retryFocus.requestFocus() }
        }
    }

    // Flatten root comments + expanded sub-replies into 1-by-1 focusable LazyColumn rows!
    val flatRows by remember(comments, expandedReplies, replyPages, replyTotals, loadingReplyId) {
        derivedStateOf {
            val out = ArrayList<CommentRow>(comments.size + 16)
            for (c in comments) {
                val subs = expandedReplies[c.rpid]
                val isExp = subs != null
                out.add(CommentRow.Root(c, isExpanded = isExp, isLoadingSub = (loadingReplyId == c.rpid && !isExp)))
                if (!subs.isNullOrEmpty()) {
                    subs.forEachIndexed { si, rep ->
                        out.add(CommentRow.SubReply(c.rpid, rep, si))
                    }
                    val total = maxOf(c.replyCount, replyTotals[c.rpid] ?: subs.size)
                    val totalPages = ((total + 9) / 10).coerceAtLeast(1)
                    val curPage = (replyPages[c.rpid] ?: 1).coerceIn(1, totalPages)
                    out.add(CommentRow.LoadMoreSub(c.rpid, curPage, totalPages, total, loadingReplyId == c.rpid))
                }
            }
            out
        }
    }

    LaunchedEffect(pendingExpandParentRpid, expandedReplies, loadingReplyId, flatRows.size) {
        val parentId = pendingExpandParentRpid
        if (parentId == 0L || loadingReplyId == parentId) return@LaunchedEffect
        val subs = expandedReplies[parentId].orEmpty()
        if (subs.isNotEmpty()) {
            val targetReply = subs.first()
            val rowIdx = flatRows.indexOfFirst { it is CommentRow.SubReply && it.reply.rpid == targetReply.rpid }
            if (rowIdx >= 0) {
                val visible = listState.layoutInfo.visibleItemsInfo.any { it.index == rowIdx }
                if (!visible) runCatching { listState.animateScrollToItem((rowIdx - 1).coerceAtLeast(0)) }
                delay(50)
                val ok = runCatching { subReplyFocusMap[targetReply.rpid]?.requestFocus() }.isSuccess && subReplyFocusMap[targetReply.rpid] != null
                if (!ok) {
                    delay(70)
                    runCatching { subReplyFocusMap[targetReply.rpid]?.requestFocus() }
                }
            }
        }
        pendingExpandParentRpid = 0L
    }

    val nearBottom by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val total = listState.layoutInfo.totalItemsCount
            total > 0 && last >= total - 5
        }
    }
    LaunchedEffect(nearBottom, nextOffset, hasMore, loading, resolvedAid) {
        if (nearBottom && hasMore && !loading && !loadingMore && resolvedAid > 0L && nextOffset.isNotBlank()) {
            loadingMore = true
            try {
                delay(180L)
                val res = withTimeoutOrNull(10_000L) {
                    app.apiClient.fetchVideoCommentsCursor(resolvedAid, nextOffset, sortMode)
                }
                res?.onSuccess { pageData ->
                    if (pageData.totalCount > totalCommentCount) totalCommentCount = pageData.totalCount
                    val seen = comments.map { it.rpid }.toHashSet()
                    val fresh = pageData.items.filter { it.rpid !in seen }
                    if (fresh.isNotEmpty()) {
                        comments = comments + fresh
                        nextOffset = pageData.nextOffset
                        hasMore = !pageData.isEnd
                    } else {
                        hasMore = false
                    }
                }?.onFailure {
                    hasMore = false
                }
            } finally {
                loadingMore = false
            }
        }
    }

    fun loadSubReplyPage(parentRpid: Long, targetPage: Int, focusFirst: Boolean = true) {
        if (loadingReplyId == parentRpid) return
        val safePage = targetPage.coerceAtLeast(1)
        loadingReplyId = parentRpid
        if (focusFirst) {
            pendingExpandParentRpid = parentRpid
            pendingExpandPrevCount = 0
        }
        scope.launch {
            val activeAid = if (resolvedAid > 0L) resolvedAid else aid
            withTimeoutOrNull(10_000L) { app.apiClient.fetchCommentRepliesPaged(activeAid, parentRpid, safePage) }?.onSuccess { (reps, totalCnt) ->
                if (reps.isEmpty() && safePage > 1) {
                    // Bilibili ghost last page (deleted/folded replies counted in total): clamp max pages without blanking current view!
                    replyTotals = replyTotals + (parentRpid to ((safePage - 1) * 10))
                } else {
                    expandedReplies = expandedReplies + (parentRpid to reps)
                    replyPages = replyPages + (parentRpid to safePage)
                    if (totalCnt > 0) replyTotals = replyTotals + (parentRpid to totalCnt)
                }
            }
            loadingReplyId = 0L
        }
    }

    LaunchedEffect(pendingCollapseFocusRpid, flatRows.size) {
        val targetRpid = pendingCollapseFocusRpid
        if (targetRpid == 0L) return@LaunchedEffect
        val rowIdx = flatRows.indexOfFirst { it is CommentRow.Root && it.comment.rpid == targetRpid }
        if (rowIdx >= 0) {
            val vis = listState.layoutInfo.visibleItemsInfo.any { it.index == rowIdx }
            if (!vis) runCatching { listState.scrollToItem((rowIdx - 1).coerceAtLeast(0)) }
            delay(45)
            val ok = runCatching { rootFocusMap[targetRpid]?.requestFocus(); true }.getOrDefault(false)
            if (!ok) {
                delay(70)
                runCatching { rootFocusMap[targetRpid]?.requestFocus() }
            }
        }
        pendingCollapseFocusRpid = 0L
    }

    fun collapseSubReplies(parentRpid: Long) {
        expandedReplies = expandedReplies - parentRpid
        replyPages = replyPages - parentRpid
        replyTotals = replyTotals - parentRpid
        if (pagePickerRpid == parentRpid) pagePickerRpid = 0L
        pendingCollapseFocusRpid = parentRpid
    }

    fun toggleSubReplies(c: BiliCommentItem) {
        if (c.replyCount <= 0) return
        if (expandedReplies.containsKey(c.rpid)) {
            collapseSubReplies(c.rpid)
        } else {
            loadSubReplyPage(c.rpid, 1, focusFirst = true)
        }
    }

    Box(
        Modifier.fillMaxSize()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BACK) {
                    handleLayeredBack(); true
                } else false
            }
    ) {
        Column(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(0.43f)
                .padding(top = 14.dp, bottom = 14.dp, end = 14.dp)
                .tvOsGlassSurface(RoundedCornerShape(24.dp), dark = true)
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(8.dp).background(p.pink, CircleShape))
                    val totalStr = if (totalCommentCount >= 10_000) "%.1f万".format(totalCommentCount / 10_000f) else if (totalCommentCount > 0) "$totalCommentCount" else if (comments.isNotEmpty()) "${comments.size}" else ""
                    Text(if (totalStr.isNotBlank()) "评论 ($totalStr)" else "评论", color = Color(0xFFE4E7ED), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OndaFocusPill(if (sortMode == 3) "最热" else "最新", active = false) {
                        sortMode = if (sortMode == 3) 2 else 3
                    }
                    Text("返回关闭", color = Color(0x99FFFFFF), fontSize = 12.sp)
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x1EFFFFFF)))

            val bodyMode = when {
                loading -> "loading"
                !err.isNullOrBlank() && comments.isEmpty() -> "error"
                comments.isEmpty() -> "empty"
                else -> "list_$sortMode"
            }
            AnimatedContent(
                targetState = bodyMode,
                transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(90)) },
                modifier = Modifier.fillMaxSize(),
                label = "comment_body"
            ) { modeKey ->
            when {
                modeKey == "loading" -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OndaInlineWaveLoader("正在加载评论")
                        OndaFocusPill("关闭", modifier = Modifier.focusRequester(retryFocus)) { onDismiss() }
                    }
                }
                modeKey == "error" -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(err ?: "评论加载失败", color = Color(0xDDFFFFFF), fontSize = 14.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OndaFocusPill("重新加载", active = true, modifier = Modifier.focusRequester(retryFocus)) { retryNonce++ }
                            OndaFocusPill("关闭") { onDismiss() }
                        }
                    }
                }
                modeKey == "empty" -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("暂无评论", color = Color(0xBBFFFFFF), fontSize = 14.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OndaFocusPill("刷新", modifier = Modifier.focusRequester(retryFocus)) { retryNonce++ }
                            OndaFocusPill("关闭") { onDismiss() }
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 24.dp)
                    ) {
                        itemsIndexed(
                            items = flatRows,
                            key = { _, row -> row.rowKey },
                            contentType = { _, row ->
                                when (row) {
                                    is CommentRow.Root -> "root"
                                    is CommentRow.SubReply -> "sub"
                                    is CommentRow.LoadMoreSub -> "more"
                                }
                            }
                        ) { idx, row ->
                            when (row) {
                                is CommentRow.Root -> {
                                    val c = row.comment
                                    val rootReq = remember(c.rpid) { rootFocusMap.getOrPut(c.rpid) { FocusRequester() } }
                                    val isLongComment = remember(c.content) { c.content.length > 95 || c.content.count { it == '\n' } >= 4 }
                                    var focused by remember { mutableStateOf(false) }
                                    val avatarReq = remember(c.avatarUrl) {
                                        ImageRequest.Builder(ctx).data(c.avatarUrl).size(56, 56).bitmapConfig(Bitmap.Config.RGB_565).crossfade(false).build()
                                    }
                                    val focusScale by animateFloatAsState(
                                        targetValue = if (focused) 1.018f else 1f,
                                        animationSpec = spring(dampingRatio = 0.82f, stiffness = 520f),
                                        label = "root_scale"
                                    )
                                    val cardBg by animateColorAsState(
                                        targetValue = if (focused) Color(0x2AFFFFFF) else Color(0x12FFFFFF),
                                        animationSpec = tween(140),
                                        label = "root_bg"
                                    )
                                    val cardBorder by animateColorAsState(
                                        targetValue = if (focused) p.pink else Color(0x18FFFFFF),
                                        animationSpec = tween(140),
                                        label = "root_border"
                                    )
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .animateItem(
                                                fadeInSpec = tween(140),
                                                placementSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
                                                fadeOutSpec = tween(100)
                                            )
                                            .graphicsLayer { scaleX = focusScale; scaleY = focusScale }
                                            .focusRequester(rootReq)
                                            .let { if (idx == 0) it.focusRequester(firstFocus) else it }
                                            .onFocusChanged { focused = it.isFocused }
                                            .focusable()
                                            .onPreviewKeyEvent { ev ->
                                                if (ev.type == KeyEventType.KeyDown) {
                                                    when (ev.nativeKeyEvent.keyCode) {
                                                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                                                            if (c.replyCount > 0) { toggleSubReplies(c); true }
                                                            else if (isLongComment) { readingReturnRpid = c.rpid; readingComment = c; true }
                                                            else false
                                                        }
                                                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                                            if (isLongComment) { readingReturnRpid = c.rpid; readingComment = c; true } else false
                                                        }
                                                        else -> false
                                                    }
                                                } else false
                                            }
                                            .background(cardBg, RoundedCornerShape(12.dp))
                                            .border(if (focused) 1.5.dp else 1.dp, cardBorder, RoundedCornerShape(12.dp))
                                            .padding(11.dp),
                                        verticalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                                            AsyncImage(
                                                model = avatarReq,
                                                contentDescription = null,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.size(28.dp).clip(CircleShape).background(Color(0x22FFFFFF))
                                            )
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Text(c.uname.ifBlank { "用户" }, color = Color(0xDDFFFFFF), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    if (c.isUpLiked) {
                                                        Box(Modifier.background(p.pink.copy(alpha = 0.25f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp)) {
                                                            Text("UP主觉得很赞", color = p.pink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                                        }
                                                    }
                                                }
                                                OndaEmoteText(text = c.content.trim(), emotes = c.emotes, color = Color(0xFFE4E7ED), fontSize = 13.sp, lineHeight = 18.5.sp)
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                                    val meta = remember(c.ctimeSec, c.location) {
                                                        buildString {
                                                            append(formatPubDate(c.ctimeSec))
                                                            if (c.location.isNotBlank()) append(" · ${c.location}")
                                                        }
                                                    }
                                                    Text(meta, color = Color(0x88FFFFFF), fontSize = 12.sp)
                                                    Text("♡ ${c.likeCount}", color = Color(0xAAFFFFFF), fontSize = 12.sp)
                                                }
                                            }
                                        }
                                        if (c.replyCount > 0 || isLongComment) {
                                            Row(Modifier.padding(start = 38.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                                if (c.replyCount > 0) {
                                                    val hint = when {
                                                        row.isLoadingSub -> "正在展开回复..."
                                                        row.isExpanded -> "按确认收起回复 ▲"
                                                        else -> "按确认展开 ${c.replyCount} 条回复 ▾"
                                                    }
                                                    Text(hint, color = p.pink, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                                }
                                                if (isLongComment) {
                                                    Text(if (c.replyCount > 0) "按右键读全文 ›" else "按确认读全文 ›", color = Color(0xFF00AEEC), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                                }
                                            }
                                        }
                                    }
                                }

                                is CommentRow.SubReply -> {
                                    val rep = row.reply
                                    var focused by remember { mutableStateOf(false) }
                                    val subAvatarReq = remember(rep.avatarUrl) {
                                        ImageRequest.Builder(ctx).data(rep.avatarUrl).size(44, 44).bitmapConfig(Bitmap.Config.RGB_565).crossfade(false).build()
                                    }
                                    val subScale by animateFloatAsState(
                                        targetValue = if (focused) 1.015f else 1f,
                                        animationSpec = spring(dampingRatio = 0.82f, stiffness = 520f),
                                        label = "sub_scale"
                                    )
                                    val subBarColor by animateColorAsState(
                                        targetValue = if (focused) p.pink else Color(0x2EFFFFFF),
                                        animationSpec = tween(140),
                                        label = "sub_bar"
                                    )
                                    val subBg by animateColorAsState(
                                        targetValue = if (focused) Color(0x2AFFFFFF) else Color(0x14FFFFFF),
                                        animationSpec = tween(140),
                                        label = "sub_bg"
                                    )
                                    val subBorder by animateColorAsState(
                                        targetValue = if (focused) p.pink else Color(0x1CFFFFFF),
                                        animationSpec = tween(140),
                                        label = "sub_border"
                                    )
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .animateItem(
                                                fadeInSpec = tween(140),
                                                placementSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
                                                fadeOutSpec = tween(100)
                                            )
                                            .padding(start = 24.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        // Subtle vertical thread guide line
                                        Box(
                                            Modifier.padding(top = 6.dp)
                                                .width(2.dp)
                                                .height(34.dp)
                                                .background(subBarColor, RoundedCornerShape(1.dp))
                                        )
                                        val subFocus = remember(rep.rpid) { subReplyFocusMap.getOrPut(rep.rpid) { FocusRequester() } }
                                        val isLongSub = remember(rep.content) { rep.content.length > 90 || rep.content.count { it == '\n' } >= 4 }
                                        Row(
                                            Modifier.weight(1f)
                                                .graphicsLayer { scaleX = subScale; scaleY = subScale }
                                                .focusRequester(subFocus)
                                                .onFocusChanged { focused = it.isFocused }
                                                .focusable()
                                                .onPreviewKeyEvent { ev ->
                                                    if (ev.type == KeyEventType.KeyDown && isLongSub && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                                                        readingReturnRpid = rep.rpid; readingComment = rep; true
                                                    } else false
                                                }
                                                .background(subBg, RoundedCornerShape(10.dp))
                                                .border(if (focused) 1.5.dp else 0.8.dp, subBorder, RoundedCornerShape(10.dp))
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.Top
                                        ) {
                                            AsyncImage(
                                                model = subAvatarReq,
                                                contentDescription = null,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.size(22.dp).clip(CircleShape).background(Color(0x22FFFFFF))
                                            )
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Row(
                                                    Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        rep.uname.ifBlank { "用户" },
                                                        color = Color(0xFFE8B4C6),
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    val subMeta = remember(rep.ctimeSec, rep.likeCount) {
                                                        val d = formatPubDate(rep.ctimeSec)
                                                        if (rep.likeCount > 0) "$d · ♡ ${rep.likeCount}" else d
                                                    }
                                                    if (subMeta.isNotBlank()) {
                                                        Spacer(Modifier.width(6.dp))
                                                        Text(subMeta, color = Color(0x80FFFFFF), fontSize = 12.sp, maxLines = 1)
                                                    }
                                                }
                                                OndaEmoteText(
                                                    text = rep.content.trim(),
                                                    emotes = rep.emotes,
                                                    color = Color(0xF2FFFFFF),
                                                    fontSize = 12.5.sp,
                                                    lineHeight = 17.5.sp
                                                )
                                            }
                                        }
                                    }
                                }

                                is CommentRow.LoadMoreSub -> {
                                    val triggerReq = remember(row.parentRpid) { pageTriggerFocusMap.getOrPut(row.parentRpid) { FocusRequester() } }
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .animateItem(
                                                fadeInSpec = tween(140),
                                                placementSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
                                                fadeOutSpec = tween(100)
                                            )
                                            .padding(start = 34.dp, top = 2.dp, bottom = 2.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (row.isLoading) {
                                            Text("正在翻页加载...", color = p.pink, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                        } else {
                                            if (row.currentPage > 1) {
                                                OndaFocusPill("‹ 上页") {
                                                    loadSubReplyPage(row.parentRpid, row.currentPage - 1, focusFirst = true)
                                                }
                                            }
                                            if (row.totalPages >= 3) {
                                                OndaFocusPill(
                                                    "${row.currentPage}/${row.totalPages} ▾",
                                                    active = true,
                                                    modifier = Modifier.focusRequester(triggerReq)
                                                ) {
                                                    pagePickerRpid = row.parentRpid
                                                }
                                            } else if (row.totalPages == 2) {
                                                Text(
                                                    "第 ${row.currentPage}/2 页",
                                                    color = Color(0xAAFFFFFF),
                                                    fontSize = 12.sp,
                                                    modifier = Modifier.padding(horizontal = 4.dp)
                                                )
                                            }
                                            if (row.currentPage < row.totalPages) {
                                                OndaFocusPill("下页 ›") {
                                                    loadSubReplyPage(row.parentRpid, row.currentPage + 1, focusFirst = true)
                                                }
                                            }
                                            OndaFocusPill("收起") {
                                                collapseSubReplies(row.parentRpid)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (loadingMore) {
                            item(key = "loading_more_comments", contentType = "footer") {
                                OndaFooterLoadMoreBar("加载更多评论")
                            }
                        }
                    }
                }
            }
            }
        }

        // Progressive-disclosure Apple tvOS Frosted-Glass Sub-Reply Page Picker Modal
        if (pagePickerRpid != 0L) {
            val targetRpid = pagePickerRpid
            val total = maxOf(
                comments.firstOrNull { it.rpid == targetRpid }?.replyCount ?: 0,
                replyTotals[targetRpid] ?: 10
            )
            val totalPages = ((total + 9) / 10).coerceAtLeast(1)
            val curPage = (replyPages[targetRpid] ?: 1).coerceIn(1, totalPages)
            LaunchedEffect(targetRpid) {
                delay(60)
                runCatching { pagePickerActiveFocus.requestFocus() }
            }
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.43f)
                    .padding(14.dp)
                    .background(Color(0x88000000), RoundedCornerShape(24.dp)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    Modifier
                        .fillMaxWidth(0.88f)
                        .heightIn(max = 420.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF1A1D26), RoundedCornerShape(22.dp))
                        .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(22.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("选择二级评论页码 (共 $totalPages 页)", color = Color(0xFFE4E7ED), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text("返回取消", color = Color(0x99FFFFFF), fontSize = 12.sp)
                    }
                    var windowAnchor by remember(targetRpid, curPage) { mutableIntStateOf(curPage) }
                    val winStart = (windowAnchor - 4).coerceIn(1, (totalPages - 9).coerceAtLeast(1))
                    val winEnd = (winStart + 9).coerceAtMost(totalPages)
                    val pageRows = remember(winStart, winEnd) { (winStart..winEnd).chunked(5) }
                    if (totalPages > 10) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OndaFocusPill("首页", modifier = Modifier.weight(1f)) {
                                pagePickerRpid = 0L; loadSubReplyPage(targetRpid, 1, focusFirst = true)
                            }
                            OndaFocusPill("-5页", modifier = Modifier.weight(1f)) {
                                windowAnchor = (windowAnchor - 5).coerceAtLeast(1)
                            }
                            OndaFocusPill("+5页", modifier = Modifier.weight(1f)) {
                                windowAnchor = (windowAnchor + 5).coerceAtMost(totalPages)
                            }
                            OndaFocusPill("末页", modifier = Modifier.weight(1f)) {
                                pagePickerRpid = 0L; loadSubReplyPage(targetRpid, totalPages, focusFirst = true)
                            }
                        }
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        pageRows.forEach { rowPages ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                rowPages.forEach { pg ->
                                    val isCur = (pg == curPage)
                                    val isFocusTarget = isCur || (curPage !in winStart..winEnd && pg == winStart)
                                    OndaFocusPill(
                                        "$pg",
                                        active = isCur,
                                        modifier = Modifier.weight(1f).then(if (isFocusTarget) Modifier.focusRequester(pagePickerActiveFocus) else Modifier)
                                    ) {
                                        pagePickerRpid = 0L
                                        loadSubReplyPage(targetRpid, pg, focusFirst = true)
                                    }
                                }
                                repeat(5 - rowPages.size) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }

        // Scrollable Full-Text Long Comment Reader Modal (D-Pad ↑/↓ scrolls smoothly inside the comment)
        readingComment?.let { rc ->
            val readerScroll = rememberScrollState()
            LaunchedEffect(rc.rpid) {
                delay(50)
                runCatching { readerFocus.requestFocus() }
            }
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.43f)
                    .padding(14.dp)
                    .background(Color(0x99000000), RoundedCornerShape(24.dp)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    Modifier
                        .fillMaxWidth(0.92f)
                        .fillMaxHeight(0.84f)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF181B24), RoundedCornerShape(22.dp))
                        .border(1.5.dp, Color(0x99FFFFFF), RoundedCornerShape(22.dp))
                        .focusRequester(readerFocus)
                        .focusable()
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown) {
                                when (ev.nativeKeyEvent.keyCode) {
                                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                                        scope.launch { readerScroll.animateScrollBy(180f) }; true
                                    }
                                    KeyEvent.KEYCODE_DPAD_UP -> {
                                        scope.launch { readerScroll.animateScrollBy(-180f) }; true
                                    }
                                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                                        val rpid = readingReturnRpid
                                        readingComment = null
                                        scope.launch { delay(50); runCatching { (rootFocusMap[rpid] ?: subReplyFocusMap[rpid])?.requestFocus() } }
                                        true
                                    }
                                    else -> false
                                }
                            } else false
                        }
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(rc.uname.ifBlank { "用户" }, color = p.pink, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text("上下滚动 · 返回关闭", color = Color(0x99FFFFFF), fontSize = 12.sp)
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x22FFFFFF)))
                    Column(Modifier.weight(1f).verticalScroll(readerScroll)) {
                        OndaEmoteText(
                            text = rc.content.trim(),
                            emotes = rc.emotes,
                            color = Color(0xFFE4E7ED),
                            fontSize = 14.5.sp,
                            lineHeight = 22.sp
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(formatPubDate(rc.ctimeSec), color = Color(0x88FFFFFF), fontSize = 12.sp)
                        Text("♡ ${rc.likeCount}", color = Color(0xBBFFFFFF), fontSize = 12.sp)
                    }
                }
            }
        }

    }
}


private val EmoteTokenRegex = Regex("\\[[^\\[\\]]+\\]")

@Composable
private fun OndaEmoteText(
    text: String,
    emotes: Map<String, BiliCommentEmote>,
    color: Color,
    fontSize: TextUnit,
    lineHeight: TextUnit
) {
    if (emotes.isEmpty() || !text.contains('[')) {
        androidx.compose.material3.Text(
            text = text,
            color = color,
            fontSize = fontSize,
            lineHeight = lineHeight
        )
        return
    }
    val ctx = LocalContext.current
    val annotated = remember(text, emotes) {
        buildAnnotatedString {
            var last = 0
            for (m in EmoteTokenRegex.findAll(text)) {
                val tok = m.value
                if (emotes.containsKey(tok)) {
                    if (m.range.first > last) append(text.substring(last, m.range.first))
                    appendInlineContent(tok, tok)
                    last = m.range.last + 1
                }
            }
            if (last < text.length) append(text.substring(last))
        }
    }
    val inlineMap = remember(emotes, ctx) {
        emotes.mapValues { (_, em) ->
            val isLarge = em.size >= 2
            val dimSp = if (isLarge) 38.sp else 19.sp
            val px = if (isLarge) 96 else 48
            InlineTextContent(
                placeholder = Placeholder(
                    width = dimSp,
                    height = dimSp,
                    placeholderVerticalAlign = if (isLarge) PlaceholderVerticalAlign.TextBottom else PlaceholderVerticalAlign.TextCenter
                )
            ) {
                val req = remember(em.url) {
                    ImageRequest.Builder(ctx)
                        .data(em.url)
                        .size(px, px)
                        .bitmapConfig(Bitmap.Config.RGB_565)
                        .crossfade(false)
                        .build()
                }
                AsyncImage(
                    model = req,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(1.dp)
                )
            }
        }
    }
    androidx.compose.material3.Text(
        text = annotated,
        inlineContent = inlineMap,
        color = color,
        fontSize = fontSize,
        lineHeight = lineHeight
    )
}
