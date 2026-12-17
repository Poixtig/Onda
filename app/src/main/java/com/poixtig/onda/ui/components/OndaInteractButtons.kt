package com.poixtig.onda.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import android.view.KeyEvent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.poixtig.onda.ui.theme.LocalOndaPalette


@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaTripleChargeOverlay(progress: Float, burst: Boolean = false, modifier: Modifier = Modifier) {
    val pink = com.poixtig.onda.ui.theme.LocalOndaPalette.current.accent
    val gold = Color(0xFFFFC857)
    val clamped = progress.coerceIn(0f, 1f)
    val burstAnim = remember { Animatable(0f) }
    LaunchedEffect(burst) {
        if (burst) {
            burstAnim.snapTo(0f)
            burstAnim.animateTo(1f, animationSpec = tween(durationMillis = 750, easing = FastOutSlowInEasing))
        } else {
            burstAnim.snapTo(0f)
        }
    }
    val bt = burstAnim.value
    val scaleBoost = when {
        burst -> {
            if (bt < 0.35f) 1f + 0.28f * (bt / 0.35f)
            else 1.28f - 0.28f * ((bt - 0.35f) / 0.65f)
        }
        else -> 1f + 0.08f * clamped
    }
    val shake = if (!burst && clamped > 0.05f && clamped < 0.99f) {
        (kotlin.math.sin(clamped * 54.0) * 2.2).toFloat()
    } else 0f

    Column(
        modifier = modifier
            .background(Color(0xDC11131A), RoundedCornerShape(22.dp))
            .border(1.5.dp, if (burst) pink else Color(0x2EFFFFFF), RoundedCornerShape(22.dp))
            .padding(horizontal = 30.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf("点赞", "投币", "收藏").forEachIndexed { idx, title ->
                val activeColor = if (burst || clamped >= 0.95f) pink else Color(0xEEFFFFFF)
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        Modifier.size(64.dp).graphicsLayer {
                            translationX = shake.dp.toPx()
                            scaleX = scaleBoost
                            scaleY = scaleBoost
                        },
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(Modifier.fillMaxSize()) {
                            val cx = size.width / 2f
                            val cy = size.height / 2f
                            val r = size.minDimension * 0.42f
                            val st = 3.5.dp.toPx()

                            // Base subtle circle + 360deg sakura-pink charge ring
                            drawCircle(color = Color(0x28FFFFFF), radius = r, style = Stroke(width = st))
                            val sweep = if (burst) 360f else 360f * clamped
                            drawArc(
                                color = pink,
                                startAngle = -90f,
                                sweepAngle = sweep,
                                useCenter = false,
                                topLeft = Offset(cx - r, cy - r),
                                size = Size(r * 2f, r * 2f),
                                style = Stroke(width = st, cap = StrokeCap.Round)
                            )

                            // Burst halo & 10 radial sparkle particles
                            if (burst && bt > 0f) {
                                val haloAlpha = (1f - bt).coerceIn(0f, 1f)
                                drawCircle(
                                    color = pink.copy(alpha = haloAlpha * 0.55f),
                                    radius = r * (1f + 0.55f * bt),
                                    style = Stroke(width = (3.dp.toPx() * haloAlpha).coerceAtLeast(0.5f))
                                )
                                for (pIdx in 0 until 10) {
                                    val ang = (pIdx * 36.0 + idx * 12.0) * kotlin.math.PI / 180.0
                                    val dist = r * (0.95f + 0.72f * bt)
                                    val px = cx + (kotlin.math.cos(ang) * dist).toFloat()
                                    val py = cy + (kotlin.math.sin(ang) * dist).toFloat()
                                    val pColor = if (pIdx % 2 == 0) pink else gold
                                    drawCircle(pColor.copy(alpha = haloAlpha), radius = (3.2f * (1f - bt * 0.4f)).dp.toPx(), center = Offset(px, py))
                                }
                            }

                            // Crisp vector icon inside circle (0=Thumb, 1=Bili Coin, 2=Star)
                            val ic = activeColor
                            val s = size.minDimension / 64f
                            when (idx) {
                                0 -> {
                                    // Vector Thumbs-Up
                                    val pThumb = Path().apply {
                                        moveTo(22f * s, 31f * s)
                                        lineTo(29f * s, 31f * s)
                                        lineTo(32f * s, 21f * s)
                                        quadraticTo(33f * s, 19f * s, 35.5f * s, 20f * s)
                                        quadraticTo(37.5f * s, 21f * s, 36.5f * s, 28f * s)
                                        lineTo(43f * s, 28f * s)
                                        quadraticTo(46f * s, 28f * s, 45.2f * s, 32f * s)
                                        lineTo(43.2f * s, 41f * s)
                                        quadraticTo(42.4f * s, 44f * s, 39f * s, 44f * s)
                                        lineTo(22f * s, 44f * s)
                                        close()
                                    }
                                    drawPath(pThumb, color = ic)
                                    drawRoundRect(ic, Offset(18f * s, 31f * s), Size(4.5f * s, 13f * s), CornerRadius(2f * s, 2f * s))
                                }
                                1 -> {
                                    // Vector Bilibili Coin
                                    drawCircle(ic, radius = 13f * s, center = Offset(cx, cy), style = Stroke(width = 2.8f * s))
                                    drawLine(ic, Offset(cx - 5f * s, cy - 5f * s), Offset(cx + 5f * s, cy - 5f * s), strokeWidth = 2.6f * s, cap = StrokeCap.Round)
                                    drawLine(ic, Offset(cx, cy - 5f * s), Offset(cx, cy + 7f * s), strokeWidth = 2.6f * s, cap = StrokeCap.Round)
                                    drawLine(ic, Offset(cx - 5f * s, cy + 1f * s), Offset(cx + 5f * s, cy + 1f * s), strokeWidth = 2.4f * s, cap = StrokeCap.Round)
                                }
                                else -> {
                                    // Vector 5-point Star
                                    val star = Path()
                                    val outerR = 13.5f * s
                                    val innerR = 6.0f * s
                                    for (k in 0 until 10) {
                                        val rad = if (k % 2 == 0) outerR else innerR
                                        val a = (-90.0 + k * 36.0) * kotlin.math.PI / 180.0
                                        val sx = cx + (kotlin.math.cos(a) * rad).toFloat()
                                        val sy = cy + (kotlin.math.sin(a) * rad).toFloat()
                                        if (k == 0) star.moveTo(sx, sy) else star.lineTo(sx, sy)
                                    }
                                    star.close()
                                    drawPath(star, color = ic)
                                }
                            }
                        }
                    }
                    Text(title, color = if (burst || clamped >= 0.95f) pink else Color(0xFFE4E7ED), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Text(
            if (burst) "一键三连成功！" else "持续按住确认键蓄力三连，松手取消",
            color = if (burst) pink else Color(0xCCFFFFFF),
            fontSize = 12.sp,
            fontWeight = if (burst) FontWeight.Bold else FontWeight.Normal
        )
    }
}

/** Apple tvOS × Bilibili Clean Center Seek Pill */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaSeekCenterBadge(
    isForward: Boolean,
    deltaSec: Int,
    targetTimeText: String,
    totalTimeText: String,
    ratio: Float,
    modifier: Modifier = Modifier
) {
    val pink = com.poixtig.onda.ui.theme.LocalOndaPalette.current.accent
    val arrow = if (isForward) "▸▸" else "◂◂"
    val sign = if (deltaSec >= 0) "+${deltaSec}s" else "${deltaSec}s"

    Column(
        modifier = modifier
            .background(Color(0xC8111318), RoundedCornerShape(16.dp))
            .border(1.dp, Color(0x24FFFFFF), RoundedCornerShape(16.dp))
            .padding(horizontal = 24.dp, vertical = 13.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(arrow, color = pink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(targetTimeText, color = Color(0xFFE4E7ED), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("/ $totalTimeText", color = Color(0xAAFFFFFF), fontSize = 14.sp)
            Text(sign, color = pink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        Box(Modifier.width(170.dp).height(3.5.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x38FFFFFF))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(ratio.coerceIn(0f, 1f)).background(pink))
        }
    }
}

/** Scenario 2: Feed & UP Space first-screen Skeleton Grid with subtle Sakura-Pink shimmer sweep */
@Composable
fun OndaSkeletonGrid(modifier: Modifier = Modifier) {
    val p = LocalOndaPalette.current
    val inf = rememberInfiniteTransition(label = "skel_sakura")
    val shift by inf.animateFloat(
        initialValue = -0.5f,
        targetValue = 1.5f,
        animationSpec = infiniteRepeatable(tween(1150, easing = LinearEasing), RepeatMode.Restart),
        label = "skel_shift"
    )
    val baseCol = p.surfaceElevated.copy(alpha = 0.65f)
    val sakuraHighlight = com.poixtig.onda.ui.theme.LocalOndaPalette.current.accent.copy(alpha = 0.22f)
    val shimmerBrush = Brush.linearGradient(
        colors = listOf(baseCol, sakuraHighlight, baseCol),
        start = Offset(shift * 420f - 220f, 0f),
        end = Offset(shift * 420f + 220f, 220f)
    )
    LazyVerticalGrid(
        columns = GridCells.Fixed(4),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp),
        modifier = modifier.fillMaxSize()
    ) {
        items(8) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 10f).clip(RoundedCornerShape(14.dp)).background(shimmerBrush))
                Box(Modifier.fillMaxWidth(0.84f).height(14.dp).clip(RoundedCornerShape(5.dp)).background(shimmerBrush))
                Box(Modifier.fillMaxWidth(0.52f).height(11.dp).clip(RoundedCornerShape(5.dp)).background(shimmerBrush))
            }
        }
    }
}


enum class InteractIconType { LIKE, DISLIKE, COIN, FAV }

/** Vector-drawn Like / Coin / Favorite TV button with Default, Focused (1.05x + pink border), and Activated (#FB7299 fill) states */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaInteractIconButton(
    type: InteractIconType,
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val pink = com.poixtig.onda.ui.theme.LocalOndaPalette.current.accent
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.05f else 1f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
        label = "ib_sc"
    )
    val bg = when {
        focused -> pink
        active -> pink.copy(alpha = 0.22f)
        else -> Color(0x1EFFFFFF)
    }
    val borderCol = when {
        focused -> Color(0xFFE4E7ED)
        active -> pink.copy(alpha = 0.72f)
        else -> Color(0x30FFFFFF)
    }
    val contentCol = when {
        focused -> Color(0xFFE4E7ED)
        active -> pink
        else -> Color(0xEEFFFFFF)
    }

    Row(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                    onClick(); true
                } else false
            }
            .background(bg, RoundedCornerShape(999.dp))
            .border(if (focused) 1.8.dp else 1.dp, borderCol, RoundedCornerShape(999.dp))
            .padding(horizontal = 13.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Canvas(Modifier.size(16.dp)) {
            val s = size.minDimension / 24f
            val cx = size.width / 2f
            val cy = size.height / 2f
            val fillStyle = if (active || focused) androidx.compose.ui.graphics.drawscope.Fill else Stroke(width = 1.9f * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
            when (type) {
                InteractIconType.LIKE -> {
                    val thumb = Path().apply {
                        moveTo(8.5f * s, 10.5f * s)
                        lineTo(12.2f * s, 4.5f * s)
                        quadraticTo(13.2f * s, 3f * s, 14.8f * s, 3.8f * s)
                        quadraticTo(16f * s, 4.5f * s, 15.2f * s, 9.2f * s)
                        lineTo(19.2f * s, 9.2f * s)
                        quadraticTo(21.4f * s, 9.2f * s, 20.8f * s, 12f * s)
                        lineTo(19.4f * s, 18.2f * s)
                        quadraticTo(18.8f * s, 20.2f * s, 16.6f * s, 20.2f * s)
                        lineTo(8.5f * s, 20.2f * s)
                        close()
                    }
                    drawPath(thumb, color = contentCol, style = fillStyle)
                    drawRoundRect(
                        color = contentCol,
                        topLeft = Offset(3.2f * s, 10.5f * s),
                        size = Size(3.6f * s, 9.7f * s),
                        cornerRadius = CornerRadius(1.4f * s, 1.4f * s),
                        style = fillStyle
                    )
                }
                InteractIconType.DISLIKE -> {
                    val thumbDown = Path().apply {
                        moveTo(8.5f * s, 13.5f * s)
                        lineTo(12.2f * s, 19.5f * s)
                        quadraticTo(13.2f * s, 21f * s, 14.8f * s, 20.2f * s)
                        quadraticTo(16f * s, 19.5f * s, 15.2f * s, 14.8f * s)
                        lineTo(19.2f * s, 14.8f * s)
                        quadraticTo(21.4f * s, 14.8f * s, 20.8f * s, 12f * s)
                        lineTo(19.4f * s, 5.8f * s)
                        quadraticTo(19f * s, 4f * s, 17f * s, 4f * s)
                        lineTo(8.5f * s, 4f * s)
                        close()
                    }
                    drawPath(thumbDown, color = contentCol, style = fillStyle)
                    drawRoundRect(
                        color = contentCol,
                        topLeft = Offset(3f * s, 4f * s),
                        size = Size(3.6f * s, 10.5f * s),
                        cornerRadius = CornerRadius(1.5f * s, 1.5f * s),
                        style = fillStyle
                    )
                }
                InteractIconType.COIN -> {
                    if (active && !focused) {
                        drawCircle(color = contentCol, radius = 9.8f * s, center = Offset(cx, cy))
                        val inner = Color(0xFF16181E)
                        drawLine(inner, Offset(cx - 4f * s, cy - 3.6f * s), Offset(cx + 4f * s, cy - 3.6f * s), strokeWidth = 2.0f * s, cap = StrokeCap.Round)
                        drawLine(inner, Offset(cx, cy - 3.6f * s), Offset(cx, cy + 5.2f * s), strokeWidth = 2.0f * s, cap = StrokeCap.Round)
                        drawLine(inner, Offset(cx - 3.6f * s, cy + 0.8f * s), Offset(cx + 3.6f * s, cy + 0.8f * s), strokeWidth = 1.8f * s, cap = StrokeCap.Round)
                    } else {
                        drawCircle(color = contentCol, radius = 9.4f * s, center = Offset(cx, cy), style = Stroke(width = 1.9f * s))
                        drawLine(contentCol, Offset(cx - 3.8f * s, cy - 3.4f * s), Offset(cx + 3.8f * s, cy - 3.4f * s), strokeWidth = 1.8f * s, cap = StrokeCap.Round)
                        drawLine(contentCol, Offset(cx, cy - 3.4f * s), Offset(cx, cy + 4.8f * s), strokeWidth = 1.8f * s, cap = StrokeCap.Round)
                        drawLine(contentCol, Offset(cx - 3.4f * s, cy + 0.8f * s), Offset(cx + 3.4f * s, cy + 0.8f * s), strokeWidth = 1.7f * s, cap = StrokeCap.Round)
                    }
                }
                InteractIconType.FAV -> {
                    val star = Path()
                    val outerR = 10.0f * s
                    val innerR = 4.5f * s
                    for (k in 0 until 10) {
                        val rad = if (k % 2 == 0) outerR else innerR
                        val a = (-90.0 + k * 36.0) * kotlin.math.PI / 180.0
                        val sx = cx + (kotlin.math.cos(a) * rad).toFloat()
                        val sy = cy + (kotlin.math.sin(a) * rad).toFloat()
                        if (k == 0) star.moveTo(sx, sy) else star.lineTo(sx, sy)
                    }
                    star.close()
                    drawPath(star, color = contentCol, style = fillStyle)
                }
            }
        }
        Text(
            label,
            color = contentCol,
            fontSize = 12.5.sp,
            fontWeight = if (focused || active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1
        )
    }
}


/**
 * Apple tvOS Liquid / Frosted Glass surface tuned for zero-OOM 60fps Android TV rendering:
 * layered translucent smoked-glass depth + crisp top-to-bottom specular perimeter rim.
 */
