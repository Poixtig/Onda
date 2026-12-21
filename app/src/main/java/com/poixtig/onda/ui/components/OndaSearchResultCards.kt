package com.poixtig.onda.ui.components

import com.poixtig.onda.data.api.*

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
import com.poixtig.onda.data.api.BiliUserSearchItem
import com.poixtig.onda.data.api.BiliVideoCard
import com.poixtig.onda.ui.theme.LocalOndaPalette
import java.util.Locale

private val SearchCardBottomScrim = Brush.verticalGradient(listOf(Color.Transparent, Color(0xBB000000)))

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun SearchVideoResultCard(card: BiliVideoCard, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = LocalOndaPalette.current
    val ctx = LocalContext.current
    var f by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (f) 1.04f else 1f, spring(0.75f, Spring.StiffnessMediumLow), label = "sv_sc")
    val imgReq = remember(card.coverUrl) {
        ImageRequest.Builder(ctx).data(card.coverUrl.ifBlank { null }).size(360, 202).bitmapConfig(android.graphics.Bitmap.Config.RGB_565).crossfade(false).build()
    }
    val pubDateText = remember(card.pubDate) { if (card.pubDate > 0L) formatPubDate(card.pubDate) else "" }
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .background(if (f) p.surfaceElevated else p.surface, RoundedCornerShape(12.dp))
            .border(if (f) 2.2.dp else 1.dp, if (f) p.pink else p.border, RoundedCornerShape(12.dp))
            .onFocusChanged { f = it.isFocused }
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                    onClick(); true
                } else false
            }
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(p.surfaceElevated)) {
            AsyncImage(model = imgReq, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(34.dp).background(SearchCardBottomScrim))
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
            }
        }
        Text(card.title, color = p.textPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 16.5.sp, modifier = Modifier.height(34.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(card.authorName, color = p.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (!card.isLive && pubDateText.isNotEmpty()) {
                Text(pubDateText, color = p.textSecondary, fontSize = 12.sp)
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun SearchPgcResultCard(item: BiliPgcSearchItem, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = LocalOndaPalette.current
    val ctx = LocalContext.current
    var f by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (f) 1.05f else 1f, spring(0.75f, Spring.StiffnessMediumLow), label = "sp_sc")
    val imgReq = remember(item.coverUrl) {
        ImageRequest.Builder(ctx).data(item.coverUrl.ifBlank { null }).size(240, 320).bitmapConfig(android.graphics.Bitmap.Config.RGB_565).crossfade(false).build()
    }
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .background(if (f) p.surfaceElevated else p.surface, RoundedCornerShape(10.dp))
            .border(if (f) 2.2.dp else 1.dp, if (f) p.pink else p.border, RoundedCornerShape(10.dp))
            .onFocusChanged { f = it.isFocused }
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
        }
        Text(item.title, color = p.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (item.desc.isNotBlank()) Text(item.desc, color = p.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun SearchUserResultCard(user: BiliUserSearchItem, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = LocalOndaPalette.current
    val ctx = LocalContext.current
    var f by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (f) 1.03f else 1f, spring(0.75f, Spring.StiffnessMediumLow), label = "su_sc")
    val imgReq = remember(user.faceUrl) {
        ImageRequest.Builder(ctx).data(user.faceUrl.ifBlank { null }).size(120, 120).bitmapConfig(android.graphics.Bitmap.Config.ARGB_8888).crossfade(false).build()
    }
    Row(
        modifier
            .fillMaxWidth()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .background(if (f) p.surfaceElevated else p.surface, RoundedCornerShape(14.dp))
            .border(if (f) 2.2.dp else 1.dp, if (f) p.pink else p.border, RoundedCornerShape(14.dp))
            .onFocusChanged { f = it.isFocused }
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                    onClick(); true
                } else false
            }
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = imgReq,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(52.dp).clip(androidx.compose.foundation.shape.CircleShape).background(p.surfaceElevated)
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(user.uname, color = p.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val fansStr = remember(user.fans) {
                when {
                    user.fans >= 100_000_000L -> String.format(Locale.US, "%.1f亿粉丝", user.fans / 100_000_000.0)
                    user.fans >= 10_000L -> String.format(Locale.US, "%.1f万粉丝", user.fans / 10_000.0)
                    else -> "${user.fans}粉丝"
                }
            }
            Text("$fansStr · ${user.videos}稿件", color = p.pink, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            if (user.usign.isNotBlank()) {
                Text(user.usign, color = p.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

