package com.poixtig.onda.ui.home
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.poixtig.onda.data.api.BiliPgcSearchItem
import com.poixtig.onda.data.api.BiliVideoCard
import com.poixtig.onda.ui.components.OndaLiveStatBar
import com.poixtig.onda.ui.components.OndaVideoStatBar
import com.poixtig.onda.ui.components.formatOndaStatCount
import com.poixtig.onda.ui.components.formatPubDate
import com.poixtig.onda.ui.theme.LocalOndaPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val CardBottomScrim = Brush.verticalGradient(listOf(Color.Transparent, Color(0xBB000000)))
private val CarouselBackdropScrim = Brush.horizontalGradient(listOf(Color(0xE6121520), Color(0xCC151926), Color(0x99151926)))

/** Clean 5-Tab Top Navigation modeled on newBV */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun HomeVideoCard(card: BiliVideoCard, modifier: Modifier = Modifier, onLongClick: () -> Unit = {}, onClick: () -> Unit) {
    val p = LocalOndaPalette.current
    val ctx = LocalContext.current
    val lpScope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    val okDownTime = remember { longArrayOf(0L) }
    val okLongFired = remember { booleanArrayOf(false) }
    val longPressJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    val scale by animateFloatAsState(if (focused) 1.045f else 1f, spring(0.86f, 620f), label = "hv_sc")
    val cardBg = if (focused) p.surfaceElevated else p.surface
    val cardBorder by animateColorAsState(if (focused) p.pink else p.border, tween(110, easing = FastOutSlowInEasing), label = "hv_bd")
    val imgReq = remember(card.coverUrl) {
        ImageRequest.Builder(ctx).data(card.coverUrl).size(384, 216).bitmapConfig(Bitmap.Config.RGB_565).crossfade(false).build()
    }
    val pubDateStr = remember(card.pubDate) { if (!card.isLive && card.pubDate > 0L) formatPubDate(card.pubDate) else "" }
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .background(cardBg, RoundedCornerShape(12.dp))
            .border(2.dp, cardBorder, RoundedCornerShape(12.dp))
            .onFocusChanged {
                focused = it.isFocused
                if (!it.isFocused) {
                    longPressJob[0]?.cancel()
                    longPressJob[0] = null
                    okDownTime[0] = 0L
                    okLongFired[0] = false
                }
            }
            .focusable()
            .onPreviewKeyEvent { ev ->
                val k = ev.nativeKeyEvent.keyCode
                if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) {
                    if (ev.type == KeyEventType.KeyDown) {
                        if (ev.nativeKeyEvent.repeatCount == 0) {
                            okDownTime[0] = System.currentTimeMillis()
                            okLongFired[0] = false
                            longPressJob[0]?.cancel()
                            longPressJob[0] = lpScope.launch {
                                delay(480L)
                                if (okDownTime[0] > 0L && !okLongFired[0]) {
                                    okLongFired[0] = true
                                    onLongClick()
                                }
                            }
                        }
                        true
                    } else if (ev.type == KeyEventType.KeyUp) {
                        longPressJob[0]?.cancel()
                        longPressJob[0] = null
                        val downAt = okDownTime[0]
                        val wasLong = okLongFired[0]
                        okDownTime[0] = 0L
                        okLongFired[0] = false
                        if (downAt <= 0L) return@onPreviewKeyEvent true
                        val elapsed = System.currentTimeMillis() - downAt
                        if (!wasLong) {
                            if (elapsed >= 480L) onLongClick() else onClick()
                        }
                        true
                    } else false
                } else false
            }
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(p.surfaceElevated)) {
            AsyncImage(model = imgReq, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(36.dp).background(CardBottomScrim))
            if (card.isLive) {
                Box(Modifier.align(Alignment.TopStart).padding(5.dp).background(p.accent.copy(alpha = 0.93f), RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                    Text("LIVE${if (card.liveAreaName.isNotBlank()) " · ${card.liveAreaName}" else ""}", color = Color(0xFFE4E7ED), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                if (card.viewCount > 0L) {
                    Box(Modifier.align(Alignment.TopEnd).padding(5.dp).background(Color(0xB8000000), RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                        Text("${formatOndaStatCount(card.viewCount)}人气", color = Color(0xFFE4E7ED), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                OndaLiveStatBar(
                    watchedCount = card.watchedCount,
                    viewCount = card.viewCount,
                    likeCount = card.likeCount,
                    modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 6.dp, vertical = 4.dp)
                )
            } else {
                OndaVideoStatBar(
                    viewCount = card.viewCount,
                    danmakuCount = card.danmakuCount,
                    durationSec = card.durationSec,
                    progressSec = card.progressSec,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 6.dp, vertical = 4.dp)
                )
                if (card.progressSec > 0L && card.durationSec > 0L) {
                    val progRatio = (card.progressSec.toFloat() / card.durationSec.toFloat()).coerceIn(0.03f, 1f)
                    Box(
                        Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp)
                            .background(Color(0x55000000))
                    ) {
                        Box(
                            Modifier.fillMaxSize()
                                .graphicsLayer {
                                    scaleX = progRatio
                                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
                                }
                                .background(p.pink)
                        )
                    }
                }
            }
        }
        Text(
            card.title,
            color = p.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 19.sp,
            modifier = Modifier.height(38.dp)
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(card.authorName, color = p.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (pubDateStr.isNotBlank()) {
                Text(pubDateStr, color = p.textSecondary, fontSize = 12.sp)
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun HomePgcPosterCard(item: BiliPgcSearchItem, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = LocalOndaPalette.current
    val ctx = LocalContext.current
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.05f else 1f, spring(0.75f, Spring.StiffnessMediumLow), label = "hp_sc")
    val imgReq = remember(item.coverUrl) {
        ImageRequest.Builder(ctx).data(item.coverUrl).size(240, 320).bitmapConfig(Bitmap.Config.RGB_565).crossfade(false).build()
    }
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .background(if (focused) p.surfaceElevated else p.surface, RoundedCornerShape(10.dp))
            .border(if (focused) 2.2.dp else 1.dp, if (focused) p.pink else p.border, RoundedCornerShape(10.dp))
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                    onClick(); true
                } else false
            }
            .padding(5.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f).clip(RoundedCornerShape(7.dp)).background(p.surfaceElevated)) {
            AsyncImage(model = imgReq, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (item.badge.isNotBlank()) {
                Box(Modifier.align(Alignment.TopEnd).padding(4.dp).background(p.pink, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp)) {
                    Text(item.badge, color = Color(0xFFE4E7ED), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (item.score.isNotBlank()) {
                Box(Modifier.align(Alignment.BottomEnd).padding(4.dp).background(Color(0xCC000000), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp)) {
                    Text(item.score, color = Color(0xFFFFC857), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Text(item.title, color = p.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (item.desc.isNotBlank()) Text(item.desc, color = p.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun PgcFeaturedCarouselBanner(
    items: List<BiliPgcSearchItem>,
    onOpenPgc: (Long) -> Unit
) {
    if (items.isEmpty()) return
    val p = LocalOndaPalette.current
    val ctx = LocalContext.current
    val stableKey = remember(items) { items.joinToString(",") { it.seasonId.toString() } }
    var idx by remember(stableKey) { mutableIntStateOf(0) }
    var slideDir by remember(stableKey) { mutableIntStateOf(1) }
    var focused by remember { mutableStateOf(false) }

    LaunchedEffect(stableKey, focused) {
        if (items.size <= 1 || focused) return@LaunchedEffect
        while (true) {
            delay(4_800L)
            slideDir = 1
            idx = (idx + 1) % items.size
        }
    }

    val cur = items[idx.coerceIn(0, items.lastIndex)]
    val scale by animateFloatAsState(if (focused) 1.016f else 1f, spring(0.76f, Spring.StiffnessMediumLow), label = "car_sc")

    Box(
        Modifier
            .fillMaxWidth()
            .height(210.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFF151823))
            .border(if (focused) 2.4.dp else 1.dp, if (focused) p.pink else p.border, RoundedCornerShape(18.dp))
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown) {
                    when (ev.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_DPAD_RIGHT -> { slideDir = 1; idx = (idx + 1) % items.size; true }
                        KeyEvent.KEYCODE_DPAD_LEFT -> { slideDir = -1; idx = (idx - 1 + items.size) % items.size; true }
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                            if (ev.nativeKeyEvent.repeatCount == 0) onOpenPgc(cur.seasonId)
                            true
                        }
                        else -> false
                    }
                } else false
            }
    ) {
        AnimatedContent(
            targetState = idx.coerceIn(0, items.lastIndex),
            transitionSpec = {
                (fadeIn(tween(380, easing = FastOutSlowInEasing)) +
                    slideInHorizontally(spring(dampingRatio = 0.86f, stiffness = 320f)) { (it / 7) * slideDir }) togetherWith
                    (fadeOut(tween(240, easing = FastOutSlowInEasing)) +
                        slideOutHorizontally(tween(240, easing = FastOutSlowInEasing)) { -(it / 9) * slideDir })
            },
            label = "pgc_carousel_anim"
        ) { targetIdx ->
        val itemCur = items[targetIdx]
        val posterReq = remember(itemCur.coverUrl) {
            ImageRequest.Builder(ctx).data(itemCur.coverUrl).size(300, 400).bitmapConfig(Bitmap.Config.RGB_565).crossfade(false).build()
        }
        val bgReq = remember(itemCur.coverUrl) {
            ImageRequest.Builder(ctx).data(itemCur.coverUrl).size(320, 180).bitmapConfig(Bitmap.Config.RGB_565).crossfade(false).build()
        }
        Box(Modifier.fillMaxSize()) {
        // Soft atmospheric backdrop (never squishes the real poster!)
        AsyncImage(
            model = bgReq,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = 0.26f,
            modifier = Modifier.fillMaxSize()
        )
        Box(Modifier.fillMaxSize().background(CarouselBackdropScrim))
        Row(
            Modifier.fillMaxSize().padding(horizontal = 22.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // Left: Full un-cropped crisp 3:4 portrait poster!
            AsyncImage(
                model = posterReq,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(136.dp)
                    .height(182.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0x22FFFFFF))
                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(10.dp))
            )
            // Right: Spacious Title, Badges, Score, Description & Carousel Dots
            Column(
                Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.background(p.pink, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)) {
                            Text("精选轮播 ${targetIdx + 1}/${items.size}", color = Color(0xFFE4E7ED), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        if (itemCur.badge.isNotBlank()) {
                            Box(Modifier.background(Color(0x38FFFFFF), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)) {
                                Text(itemCur.badge, color = Color(0xFFE4E7ED), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                        if (itemCur.score.isNotBlank()) {
                            Box(Modifier.background(Color(0x33FFB84D), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)) {
                                Text(itemCur.score, color = Color(0xFFFFC857), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Text(
                        itemCur.title,
                        color = Color(0xFFE4E7ED),
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        itemCur.desc.ifBlank { "高分热门精选剧集，按确认键直达剧集详情" },
                        color = Color(0xCCFFFFFF),
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "按确认键进入详情 · 左右键切换精选",
                        color = if (focused) p.pink else Color(0x99FFFFFF),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        items.indices.forEach { di ->
                            Box(
                                Modifier
                                    .width(if (di == targetIdx) 22.dp else 7.dp)
                                    .height(7.dp)
                                    .background(if (di == targetIdx) p.pink else Color(0x55FFFFFF), RoundedCornerShape(999.dp))
                            )
                        }
                    }
                }
            }
        }
        }
        }
    }
}
