package com.poixtig.onda.ui.components

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.view.KeyEvent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.poixtig.onda.ui.theme.LocalOndaPalette
import kotlinx.coroutines.delay

fun generateQrBitmap(content: String, sizePx: Int = 360): ImageBitmap? = runCatching {
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
    val pixels = IntArray(sizePx * sizePx)
    for (y in 0 until sizePx) {
        val rowOffset = y * sizePx
        for (x in 0 until sizePx) {
            pixels[rowOffset + x] = if (matrix[x, y]) AndroidColor.BLACK else AndroidColor.WHITE
        }
    }
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
    bmp.setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
    bmp.asImageBitmap()
}.getOrNull()

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaFocusPill(
    label: String,
    active: Boolean = false,
    badgeText: String = "",
    badgeColor: Color = LocalOndaPalette.current.accent,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val p = LocalOndaPalette.current
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.06f else 1.0f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMedium),
        label = "pill_scale"
    )
    val bg by animateColorAsState(
        targetValue = when {
            focused -> p.focusFill
            active -> p.pink.copy(alpha = if (p.isDark) 0.22f else 0.14f)
            else -> p.surfaceElevated.copy(alpha = if (p.isDark) 0.72f else 0.85f)
        },
        label = "pill_bg"
    )
    val fg by animateColorAsState(
        targetValue = when {
            focused -> p.focusText
            active -> p.pink
            else -> p.textPrimary
        },
        label = "pill_fg"
    )
    Box(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(if (focused && !p.isDark) 8.dp else 0.dp, RoundedCornerShape(999.dp))
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                    onClick(); true
                } else false
            }
            .background(bg, RoundedCornerShape(999.dp))
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = when {
                    focused -> if (p.isDark) Color(0xCCDAE0EA) else p.pink
                    active -> p.pink.copy(alpha = 0.35f)
                    else -> p.border
                },
                shape = RoundedCornerShape(999.dp)
            )
            .padding(horizontal = 15.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(label, color = fg, fontSize = 13.sp, fontWeight = if (focused || active) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (badgeText.isNotBlank()) {
                Box(
                    Modifier
                        .background(badgeColor, RoundedCornerShape(4.dp))
                        .padding(horizontal = 5.dp, vertical = 1.5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(badgeText, color = Color(0xFFE4E7ED), fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                }
            }
        }
    }
}


@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaExitConfirmDialog(
    onConfirmExit: () -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalOndaPalette.current
    val noFocus = remember { FocusRequester() }
    val yesFocus = remember { FocusRequester() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnBackPress = false)
    ) {
        var dialogFocused by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            repeat(16) {
                delay(30)
                if (dialogFocused) return@LaunchedEffect
                runCatching { noFocus.requestFocus() }
            }
        }
        Box(
            Modifier.fillMaxSize().background(Color(0xC20A0C12))
                .onFocusChanged { dialogFocused = it.hasFocus }
                .onPreviewKeyEvent { ev ->
                    if (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BACK) {
                        if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0) onDismiss()
                        true
                    } else false
                },
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier.width(420.dp)
                    .background(p.surface, RoundedCornerShape(24.dp))
                    .border(1.2.dp, p.border, RoundedCornerShape(24.dp))
                    .padding(26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                OndaLittleTvLogo(size = 42.dp, tint = p.accent)
                Text("确认退出 Onda 吗？", color = p.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("按「取消」返回继续观看，或确认退出应用", color = p.textSecondary, fontSize = 13.sp)
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    OndaFocusPill(
                        "取消",
                        active = false,
                        modifier = Modifier.weight(1f).focusRequester(noFocus).focusProperties {
                            up = FocusRequester.Cancel
                            down = FocusRequester.Cancel
                            left = FocusRequester.Cancel
                            right = yesFocus
                        },
                        onClick = onDismiss
                    )
                    OndaFocusPill(
                        "确认退出",
                        active = true,
                        modifier = Modifier.weight(1f).focusRequester(yesFocus).focusProperties {
                            up = FocusRequester.Cancel
                            down = FocusRequester.Cancel
                            left = noFocus
                            right = FocusRequester.Cancel
                        },
                        onClick = onConfirmExit
                    )
                }
            }
        }
    }
}
