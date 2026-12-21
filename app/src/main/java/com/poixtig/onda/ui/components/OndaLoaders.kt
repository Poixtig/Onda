package com.poixtig.onda.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.poixtig.onda.ui.theme.LocalOndaPalette
import com.poixtig.onda.ui.theme.LocalOndaReduceMotion


/** Reference official-style 120x120 Little-TV matching the new minimalist sakura-pink & white app icon */
internal fun DrawScope.drawRedrawnLittleTv(
    color: Color,
    eyeScaleY: Float = 1f,
    eyeOffsetX: Float = 0f,
    topOffset: Float = 0f
) {
    val sx = size.width / 120f
    val sy = (size.height - topOffset) / 120f
    val oy = topOffset

    // V-shaped chunky round antennae
    drawLine(color, Offset(40f * sx, oy + 20f * sy), Offset(54f * sx, oy + 34f * sy), strokeWidth = 9.2f * sx, cap = StrokeCap.Round)
    drawLine(color, Offset(80f * sx, oy + 20f * sy), Offset(66f * sx, oy + 34f * sy), strokeWidth = 9.2f * sx, cap = StrokeCap.Round)

    // Thick rounded TV frame: rect(14, 34, 92, 64, rx=18)
    drawRoundRect(
        color = color,
        topLeft = Offset(14f * sx, oy + 34f * sy),
        size = Size(92f * sx, 64f * sy),
        cornerRadius = CornerRadius(18f * sx, 18f * sy),
        style = Stroke(width = 10.5f * sx)
    )

    // Stubby round bottom feet
    drawCircle(color, radius = 6.2f * sx, center = Offset(34f * sx, oy + 102f * sy))
    drawCircle(color, radius = 6.2f * sx, center = Offset(86f * sx, oy + 102f * sy))

    // Iconic tilted rectangular bar eyes (-12deg left / +12deg right) with optional blink & horizontal scan offset
    val eh = (7.8f * eyeScaleY).coerceAtLeast(1.4f)
    val ey = 60.75f - eh / 2f
    val ex = eyeOffsetX
    rotate(degrees = -12f, pivot = Offset((41f + ex) * sx, oy + 60.75f * sy)) {
        drawRoundRect(
            color = color,
            topLeft = Offset((31f + ex) * sx, oy + ey * sy),
            size = Size(20f * sx, eh * sy),
            cornerRadius = CornerRadius(1.5f * sx, 1.5f * sy)
        )
    }
    rotate(degrees = 12f, pivot = Offset((79f + ex) * sx, oy + 60.75f * sy)) {
        drawRoundRect(
            color = color,
            topLeft = Offset((69f + ex) * sx, oy + ey * sy),
            size = Size(20f * sx, eh * sy),
            cornerRadius = CornerRadius(1.5f * sx, 1.5f * sy)
        )
    }

    // Cute 'w' cat mouth
    val mouth = Path().apply {
        moveTo(49f * sx, oy + 77f * sy)
        quadraticTo(54.5f * sx, oy + 84f * sy, 60f * sx, oy + 77f * sy)
        quadraticTo(65.5f * sx, oy + 84f * sy, 71f * sx, oy + 77f * sy)
    }
    drawPath(mouth, color = color, style = Stroke(width = 5.4f * sx, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** Unified top-bar brand icon matching the redrawn Little-TV (Sky Blue in Light, Sakura Pink in Dark) */
@Composable
fun OndaLittleTvLogo(modifier: Modifier = Modifier, size: Dp = 26.dp, tint: Color = LocalOndaPalette.current.accent) {
    Canvas(modifier = modifier.size(size)) {
        drawRedrawnLittleTv(tint, eyeScaleY = 1f)
    }
}

/**
 * Seamless Theme-Matched Splash Screen:
 * - Light Mode: soft frost-sky gradient matching home background + subtle sky-blue halo + Sky Blue Little-TV.
 * - Dark Mode: obsidian dark matching home background + subtle sakura-pink radial halo + Sakura Pink Little-TV.
 */
@Composable
fun OndaSplashScreen() {
    val p = LocalOndaPalette.current
    val reduceMotion = LocalOndaReduceMotion.current
    val anim = remember { Animatable(if (reduceMotion) 0.55f else 0f) }
    LaunchedEffect(reduceMotion) {
        if (!reduceMotion) {
            anim.animateTo(1f, animationSpec = tween(durationMillis = 1350, easing = LinearEasing))
        }
    }
    val t = anim.value

    val tvAlpha = if (reduceMotion) 1f else when {
        t < 0.18f -> (t / 0.18f)
        t < 0.80f -> 1f
        else -> (1f - (t - 0.80f) / 0.20f).coerceIn(0f, 1f)
    }
    val tvScale = if (reduceMotion) 1f else when {
        t < 0.22f -> 0.80f + (1.04f - 0.80f) * (t / 0.22f)
        t < 0.34f -> 1.04f + (0.99f - 1.04f) * ((t - 0.22f) / 0.12f)
        t < 0.42f -> 0.99f + (1.0f - 0.99f) * ((t - 0.34f) / 0.08f)
        t < 0.80f -> 1.0f
        else -> 1.0f + 0.05f * ((t - 0.80f) / 0.20f)
    }
    val eyeScaleY = if (reduceMotion) 1f else when {
        t in 0.42f..0.48f -> 1f - 0.88f * ((t - 0.42f) / 0.06f)
        t in 0.48f..0.54f -> 0.12f + 0.88f * ((t - 0.48f) / 0.06f)
        else -> 1f
    }

    val bgBrush = if (p.isDark) {
        Brush.linearGradient(
            colors = listOf(Color(0xFFD94E78), Color(0xFFB83B64))
        )
    } else {
        Brush.linearGradient(
            colors = listOf(Color(0xFF1A8EC4), Color(0xFF1271A3))
        )
    }
    val tvTint = if (p.isDark) Color(0xFFF5ECF0) else Color(0xFFEEF4FA)

    Box(Modifier.fillMaxSize().background(bgBrush), contentAlignment = Alignment.Center) {
        Canvas(
            Modifier.size(136.dp).graphicsLayer {
                alpha = tvAlpha
                scaleX = tvScale
                scaleY = tvScale
            }
        ) {
            drawRedrawnLittleTv(tvTint, eyeScaleY = eyeScaleY)
        }
    }
}

/** Scenario 1 (P2): Player buffering / stream startup — compact dark capsule + Little-TV with 3 screen equalizer/buffer bars */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaPlayerBufferLoader(label: String, speedText: String = "", modifier: Modifier = Modifier) {
    val inf = rememberInfiniteTransition(label = "player_buf_p2")
    val bar1 by inf.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.1f,
        animationSpec = infiniteRepeatable(tween(700, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "p2b1"
    )
    val bar2 by inf.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.1f,
        animationSpec = infiniteRepeatable(tween(700, delayMillis = 200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "p2b2"
    )
    val bar3 by inf.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.1f,
        animationSpec = infiniteRepeatable(tween(700, delayMillis = 400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "p2b3"
    )
    val pink = LocalOndaPalette.current.accent

    Row(
        modifier = modifier
            .background(Color(0xE60B0D12), RoundedCornerShape(999.dp))
            .border(1.dp, Color(0x2EFFFFFF), RoundedCornerShape(999.dp))
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Canvas(Modifier.size(36.dp)) {
            val sx = size.width / 120f
            val sy = size.height / 120f
            // V-antennae
            drawLine(pink, Offset(40f * sx, 22f * sy), Offset(54f * sx, 36f * sy), strokeWidth = 9f * sx, cap = StrokeCap.Round)
            drawLine(pink, Offset(80f * sx, 22f * sy), Offset(66f * sx, 36f * sy), strokeWidth = 9f * sx, cap = StrokeCap.Round)
            // Rounded TV frame
            drawRoundRect(
                color = pink,
                topLeft = Offset(14f * sx, 36f * sy),
                size = Size(92f * sx, 62f * sy),
                cornerRadius = CornerRadius(18f * sx, 18f * sy),
                style = Stroke(width = 10f * sx)
            )
            // Feet
            drawCircle(pink, radius = 6f * sx, center = Offset(34f * sx, 102f * sy))
            drawCircle(pink, radius = 6f * sx, center = Offset(86f * sx, 102f * sy))

            // 3 vertical equalizer/buffer bars inside screen (pivot around y = 72)
            fun drawEqBar(xCenter: Float, baseH: Float, scaleY: Float, color: Color) {
                val h = (baseH * scaleY).coerceAtLeast(6f)
                val w = 8f
                val topY = 78f - h
                drawRoundRect(
                    color = color,
                    topLeft = Offset((xCenter - w / 2f) * sx, topY * sy),
                    size = Size(w * sx, h * sy),
                    cornerRadius = CornerRadius(4f * sx, 4f * sy)
                )
            }
            drawEqBar(47f, 24f, bar1, Color(0xFFE4E7ED))
            drawEqBar(60f, 30f, bar2, pink)
            drawEqBar(73f, 22f, bar3, Color(0xFFE4E7ED))
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = Color(0xF2FFFFFF), fontSize = 13.sp, fontWeight = FontWeight.Medium)
            if (speedText.isNotBlank()) {
                Text(speedText, color = pink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}



/** Scenario 3A (S2): Search Results Loader — bobbing Sakura Little-TV + orbiting translucent ice-blue magnifying glass */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaSearchRadarLoader(label: String, modifier: Modifier = Modifier) {
    val inf = rememberInfiniteTransition(label = "search_s2")
    val tvBob by inf.animateFloat(
        initialValue = 0f,
        targetValue = -4f,
        animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "s2bob"
    )
    val magT by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1300, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "s2mag"
    )
    val p = LocalOndaPalette.current
    val pink = p.accent
    val iceBlue = Color(0xFF54D2FF)

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(Modifier.size(108.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val sx = size.width / 120f
                val sy = size.height / 120f

                // Bobbing Little-TV
                drawRedrawnLittleTv(pink, eyeScaleY = 1f, topOffset = tvBob * sy)

                // Orbiting ice-blue magnifying glass: (16,-6,-8deg) -> (-18,6,12deg)
                val ox = (16f + (-34f) * magT) * sx
                val oy = (-6f + 12f * magT) * sy
                val deg = -8f + 20f * magT
                val cx = 60f * sx + ox
                val cy = 64f * sy + oy
                rotate(degrees = deg, pivot = Offset(cx, cy)) {
                    val r = 14f * sx
                    drawCircle(color = Color(0x3854D2FF), radius = r, center = Offset(cx, cy))
                    drawCircle(color = Color(0xFFE4E7ED), radius = r, center = Offset(cx, cy), style = Stroke(width = 4.2f * sx))
                    drawLine(
                        color = iceBlue,
                        start = Offset(cx + 10f * sx, cy + 10f * sy),
                        end = Offset(cx + 22f * sx, cy + 22f * sy),
                        strokeWidth = 5.5f * sx,
                        cap = StrokeCap.Round
                    )
                }
            }
        }
        Text(label, color = p.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
    }
}

/** Scenario 3B (M3): PGC / Media Detail Loader — Sakura Little-TV with dark screen + breathing stacked poster silhouettes */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaMediaDetailLoader(label: String, modifier: Modifier = Modifier) {
    val inf = rememberInfiniteTransition(label = "media_m3")
    val breath by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "m3breath"
    )
    val p = LocalOndaPalette.current
    val pink = p.accent

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(Modifier.size(width = 148.dp, height = 96.dp), contentAlignment = Alignment.Center) {
            val leftDx = (-34f - 6f * breath)
            val leftDy = (-2f - 5f * breath)
            val leftRot = (-9f - 3f * breath)
            val rightDx = (34f + 6f * breath)
            val rightDy = (-2f - 5f * breath)
            val rightRot = (9f + 3f * breath)
            val posterAlpha = 0.55f + 0.40f * breath

            // Left translucent pink poster silhouette
            Box(
                Modifier
                    .size(width = 46.dp, height = 62.dp)
                    .graphicsLayer {
                        translationX = leftDx.dp.toPx()
                        translationY = leftDy.dp.toPx()
                        rotationZ = leftRot
                        alpha = posterAlpha
                    }
                    .clip(RoundedCornerShape(8.dp))
                    .background(pink.copy(alpha = 0.15f))
                    .border(1.dp, Color(0x2EFFFFFF), RoundedCornerShape(8.dp))
            )
            // Right translucent violet poster silhouette
            Box(
                Modifier
                    .size(width = 46.dp, height = 62.dp)
                    .graphicsLayer {
                        translationX = rightDx.dp.toPx()
                        translationY = rightDy.dp.toPx()
                        rotationZ = rightRot
                        alpha = posterAlpha
                    }
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0x24A78BFA))
                    .border(1.dp, Color(0x2EFFFFFF), RoundedCornerShape(8.dp))
            )

            // Center Sakura Little-TV with dark #141824 screen fill and crisp white eyes/mouth
            Canvas(Modifier.size(74.dp)) {
                val sx = size.width / 120f
                val sy = size.height / 120f
                // Dark TV screen fill so it cleanly sits in front of the floating posters
                drawRoundRect(
                    color = Color(0xFF141824),
                    topLeft = Offset(14f * sx, 34f * sy),
                    size = Size(92f * sx, 64f * sy),
                    cornerRadius = CornerRadius(18f * sx, 18f * sy)
                )
                // Antennae + Frame + Feet in Sakura Pink
                drawLine(pink, Offset(40f * sx, 20f * sy), Offset(54f * sx, 34f * sy), strokeWidth = 9.2f * sx, cap = StrokeCap.Round)
                drawLine(pink, Offset(80f * sx, 20f * sy), Offset(66f * sx, 34f * sy), strokeWidth = 9.2f * sx, cap = StrokeCap.Round)
                drawRoundRect(
                    color = pink,
                    topLeft = Offset(14f * sx, 34f * sy),
                    size = Size(92f * sx, 64f * sy),
                    cornerRadius = CornerRadius(18f * sx, 18f * sy),
                    style = Stroke(width = 10f * sx)
                )
                drawCircle(pink, radius = 6f * sx, center = Offset(34f * sx, 102f * sy))
                drawCircle(pink, radius = 6f * sx, center = Offset(86f * sx, 102f * sy))
                // White tilted eyes + 'w' mouth
                rotate(degrees = -12f, pivot = Offset(41f * sx, 60.75f * sy)) {
                    drawRoundRect(Color(0xFFE4E7ED), Offset(31f * sx, 57f * sy), Size(20f * sx, 7.8f * sy), CornerRadius(1.5f * sx, 1.5f * sy))
                }
                rotate(degrees = 12f, pivot = Offset(79f * sx, 60.75f * sy)) {
                    drawRoundRect(Color(0xFFE4E7ED), Offset(69f * sx, 57f * sy), Size(20f * sx, 7.8f * sy), CornerRadius(1.5f * sx, 1.5f * sy))
                }
                val mouth = Path().apply {
                    moveTo(49f * sx, 77f * sy)
                    quadraticTo(54.5f * sx, 84f * sy, 60f * sx, 77f * sy)
                    quadraticTo(65.5f * sx, 84f * sy, 71f * sx, 77f * sy)
                }
                drawPath(mouth, color = Color(0xFFE4E7ED), style = Stroke(width = 5.2f * sx, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        Text(label, color = p.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
    }
}

/** Scenario 4: Lightweight overlay / drawer / AI summary loader — mini sakura TV + 3 bouncing dots (+ shimmer bar for AI mode) */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaInlineWaveLoader(
    label: String,
    isAiMode: Boolean = false,
    modifier: Modifier = Modifier,
    textColor: Color = LocalOndaPalette.current.textPrimary
) {
    val inf = rememberInfiniteTransition(label = "inline_wave")
    val d1 = inf.animateFloat(0f, -5f, infiniteRepeatable(tween(520, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "d1")
    val d2 = inf.animateFloat(0f, -5f, infiniteRepeatable(tween(520, delayMillis = 140, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "d2")
    val d3 = inf.animateFloat(0f, -5f, infiniteRepeatable(tween(520, delayMillis = 280, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "d3")
    val barShift = inf.animateFloat(0f, 1f, infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart), label = "bar")
    val pink = LocalOndaPalette.current.accent

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OndaLittleTvLogo(size = 24.dp, tint = pink)
            Text(label, color = textColor, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf(d1, d2, d3).forEach { dy ->
                    Box(
                        Modifier
                            .size(5.dp)
                            .graphicsLayer { translationY = dy.value.dp.toPx() }
                            .clip(RoundedCornerShape(999.dp))
                            .background(pink)
                    )
                }
            }
        }
        if (isAiMode) {
            Box(
                Modifier
                    .width(220.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0x26FFFFFF))
            ) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(0.42f)
                        .graphicsLayer { translationX = (barShift.value * 2.2f - 0.6f) * size.width }
                        .clip(RoundedCornerShape(999.dp))
                        .background(Brush.horizontalGradient(listOf(Color.Transparent, pink, Color(0xFFFFB2C8), Color.Transparent)))
                )
            }
        }
    }
}

/** Scenario 5: Bottom pagination load-more bar — 18dp nodding mini sakura TV + animated dots */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaFooterLoadMoreBar(label: String = "正在加载更多", modifier: Modifier = Modifier) {
    val inf = rememberInfiniteTransition(label = "footer_more")
    val nodY = inf.animateFloat(0f, -2.5f, infiniteRepeatable(tween(560, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "nod")
    val a1 = inf.animateFloat(0.25f, 1f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "a1")
    val a2 = inf.animateFloat(0.25f, 1f, infiniteRepeatable(tween(600, delayMillis = 160), RepeatMode.Reverse), label = "a2")
    val a3 = inf.animateFloat(0.25f, 1f, infiniteRepeatable(tween(600, delayMillis = 320), RepeatMode.Reverse), label = "a3")
    val p = LocalOndaPalette.current
    val pink = p.accent

    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        OndaLittleTvLogo(
            size = 18.dp,
            tint = pink,
            modifier = Modifier.graphicsLayer { translationY = nodY.value.dp.toPx() }
        )
        Spacer(Modifier.width(8.dp))
        Text(label.trimEnd('.', '…'), color = p.textSecondary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
        Text(".", color = pink, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.graphicsLayer { alpha = a1.value })
        Text(".", color = pink, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.graphicsLayer { alpha = a2.value })
        Text(".", color = pink, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.graphicsLayer { alpha = a3.value })
    }
}

