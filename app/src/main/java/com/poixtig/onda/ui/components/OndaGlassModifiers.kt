package com.poixtig.onda.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp


@Composable
fun Modifier.tvOsGlassSurface(
    shape: Shape = RoundedCornerShape(22.dp),
    dark: Boolean = true,
    focused: Boolean = false
): Modifier {
    val gMode = com.poixtig.onda.ui.theme.LocalOndaGlassMode.current
    if (gMode == com.poixtig.onda.data.prefs.LiquidGlassMode.SOLID) {
        val solidBg = if (dark) Color(0xFF161820) else Color(0xFFE5ECF3)
        val solidRim = when {
            focused -> if (dark) Color(0xE6FFFFFF) else Color(0xFF0095D4)
            dark -> Color(0x38FFFFFF)
            else -> Color(0x28000000)
        }
        return this
            .clip(shape)
            .background(solidBg, shape)
            .border(if (focused) 1.5.dp else 1.dp, solidRim, shape)
    }
    val bgBrush = if (dark) {
        Brush.verticalGradient(
            listOf(
                Color(0xFF141927).copy(alpha = gMode.alphaTopDark),
                Color(0xFF0A0D16).copy(alpha = gMode.alphaBottomDark)
            )
        )
    } else {
        Brush.verticalGradient(
            listOf(
                Color(0xFFE8EEF5).copy(alpha = gMode.alphaTopLight),
                Color(0xFFD6DFEA).copy(alpha = gMode.alphaBottomLight)
            )
        )
    }
    val rimBrush = if (focused) {
        if (dark) {
            Brush.linearGradient(
                colors = listOf(Color(0xE8FFFFFF), Color(0x50FFFFFF), Color(0xA8FFFFFF))
            )
        } else {
            Brush.linearGradient(
                colors = listOf(Color(0xCC0095D4), Color(0x550095D4), Color(0xAA0095D4))
            )
        }
    } else if (dark) {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = gMode.rimAlpha),
                Color(0x16FFFFFF),
                Color.White.copy(alpha = gMode.rimAlpha * 0.52f)
            )
        )
    } else {
        Brush.linearGradient(
            colors = listOf(Color(0x44FFFFFF), Color(0x18000000), Color(0x2A000000))
        )
    }
    return this
        .clip(shape)
        .background(bgBrush, shape)
        .then(
            run {
                val reduceMotion = com.poixtig.onda.ui.theme.LocalOndaReduceMotion.current
                val glint = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(-0.6f) }
                androidx.compose.runtime.LaunchedEffect(focused, reduceMotion) {
                    if (focused && !reduceMotion) {
                        glint.snapTo(-0.5f)
                        glint.animateTo(1.5f, androidx.compose.animation.core.tween(320, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                    }
                }
                val gp = glint.value
                Modifier.drawWithCache {
                    val topSheen = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (dark) (if (focused) 0.18f else 0.11f) else 0.14f),
                            Color.Transparent
                        ),
                        startY = 0f,
                        endY = (size.height * 0.20f).coerceAtLeast(14f)
                    )
                    val bottomCaustic = Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.White.copy(alpha = if (dark) 0.06f else 0.06f)
                        ),
                        startY = (size.height * 0.78f).coerceAtLeast(0f),
                        endY = size.height
                    )
                    onDrawBehind {
                        drawRect(brush = topSheen)
                        drawRect(brush = bottomCaustic)
                        if (focused && gp > -0.45f && gp < 1.45f) {
                            val cx = size.width * gp
                            val sweep = Brush.linearGradient(
                                colors = listOf(Color.Transparent, Color(0x30FFFFFF), Color.Transparent),
                                start = androidx.compose.ui.geometry.Offset(cx - size.height * 0.7f, 0f),
                                end = androidx.compose.ui.geometry.Offset(cx + size.height * 0.7f, size.height)
                            )
                            drawRect(brush = sweep)
                        }
                    }
                }
            }
        )
        .border(if (focused) 1.5.dp else 1.dp, rimBrush, shape)
}


/**
 * Two-stage zero-jank smooth scroll-to-top for Android TV LazyVerticalGrid:
 * - For deep scroll positions (>12 items), silently anchors to index 8 first so intermediate
 *   hundreds of off-screen covers are never decoded, then glides smoothly with FastOutSlowIn.
 * - For shallow positions, glides smoothly with FastOutSlowIn deceleration instead of snapping.
 */
suspend fun LazyGridState.smoothScrollToTop() {
    if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) return
    val rowHeightPx = layoutInfo.visibleItemsInfo.firstOrNull()?.size?.height?.toFloat()?.coerceAtLeast(140f) ?: 220f
    if (firstVisibleItemIndex > 12) {
        scrollToItem(8, 0)
        animateScrollBy(-(rowHeightPx * 2.4f), tween(durationMillis = 270, easing = FastOutSlowInEasing))
        if (firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0) scrollToItem(0, 0)
    } else {
        val approxRows = (firstVisibleItemIndex / 4f).coerceAtLeast(0.5f)
        val distPx = (approxRows * rowHeightPx + firstVisibleItemScrollOffset).coerceIn(180f, rowHeightPx * 3.5f)
        animateScrollBy(-distPx, tween(durationMillis = 230, easing = FastOutSlowInEasing))
        if (firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0) scrollToItem(0, 0)
    }
}


private const val ONDA_AGSL_LENS_SHADER = """
    uniform shader content;
    uniform float2 resolution;
    uniform float strength;
    half4 main(float2 fragCoord) {
        float2 uv = fragCoord / max(resolution, float2(1.0, 1.0));
        float2 centered = uv - float2(0.5, 0.5);
        float dist = length(centered);
        float warp = 1.0 - strength * smoothstep(0.28, 0.72, dist);
        float2 refracted = (centered * warp + float2(0.5, 0.5)) * resolution;
        half4 col = content.eval(clamp(refracted, float2(0.0), resolution - float2(1.0)));
        return col;
    }
"""

@Composable
fun Modifier.ondaLiquidGlassBackdrop(active: Boolean): Modifier {
    if (com.poixtig.onda.ui.theme.LocalOndaGlassMode.current == com.poixtig.onda.data.prefs.LiquidGlassMode.SOLID) return this
    val blurRadius by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (active) 18f else 0f,
        animationSpec = androidx.compose.animation.core.tween(200, easing = androidx.compose.animation.core.FastOutSlowInEasing),
        label = "lg_blur"
    )
    val lensStrength by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (active) 0.035f else 0f,
        animationSpec = androidx.compose.animation.core.tween(200, easing = androidx.compose.animation.core.FastOutSlowInEasing),
        label = "lg_lens"
    )
    val cachedShader = androidx.compose.runtime.remember {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            runCatching { android.graphics.RuntimeShader(ONDA_AGSL_LENS_SHADER) }.getOrNull()
        } else null
    }
    if (!blurRadius.isFinite() || blurRadius < 1.5f) return this
    val safeR = blurRadius.coerceIn(1.5f, 20f)
    return this.graphicsLayer {
        renderEffect = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                val blur = android.graphics.RenderEffect.createBlurEffect(
                    safeR, safeR, android.graphics.Shader.TileMode.CLAMP
                )
                val sh = cachedShader
                if (sh != null && size.width > 1f && size.height > 1f && lensStrength > 0.002f) {
                    sh.setFloatUniform("resolution", size.width, size.height)
                    sh.setFloatUniform("strength", lensStrength.coerceIn(0f, 0.05f))
                    android.graphics.RenderEffect.createChainEffect(
                        android.graphics.RenderEffect.createRuntimeShaderEffect(sh, "content"),
                        blur
                    ).asComposeRenderEffect()
                } else {
                    blur.asComposeRenderEffect()
                }
            } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                android.graphics.RenderEffect.createBlurEffect(
                    safeR, safeR, android.graphics.Shader.TileMode.CLAMP
                ).asComposeRenderEffect()
            } else null
        }.getOrNull()
    }
}

