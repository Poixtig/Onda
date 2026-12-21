package com.poixtig.onda.ui.components

import com.poixtig.onda.data.api.*

import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.poixtig.onda.OndaApp
import com.poixtig.onda.data.api.QrPollStatus
import com.poixtig.onda.ui.theme.LocalOndaPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaQrLoginDialog(
    app: OndaApp,
    onSuccess: () -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalOndaPalette.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val curOnSuccess by rememberUpdatedState(onSuccess)
    val closeFocus = remember { FocusRequester() }
    var qrImg by remember { mutableStateOf<ImageBitmap?>(null) }
    var status by remember { mutableStateOf("正在获取哔哩哔哩登录二维码...") }
    var refreshKey by remember { mutableIntStateOf(0) }
    var isStarted by remember { mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, _ ->
            isStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    var dialogFocused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        repeat(16) {
            delay(30)
            if (dialogFocused) return@LaunchedEffect
            runCatching { closeFocus.requestFocus() }
        }
    }

    LaunchedEffect(refreshKey) {
        status = "正在获取哔哩哔哩登录二维码..."
        qrImg = null
        val sess = app.apiClient.generateQrLogin().getOrNull()
        if (sess == null) {
            status = "获取二维码失败，请检查网络后重试"
            return@LaunchedEffect
        }
        qrImg = withContext(Dispatchers.IO) { generateQrBitmap(sess.qrUrl) }
        status = "请打开手机「哔哩哔哩」扫码登录"
        var consecutiveErrors = 0
        while (isActive) {
            if (!isStarted) {
                delay(400L)
                continue
            }
            delay(2_200L)
            if (!isStarted) continue
            val res = app.apiClient.pollQrLogin(sess.qrcodeKey)
            status = res.message
            when (res.status) {
                QrPollStatus.SUCCESS -> {
                    curOnSuccess()
                    break
                }
                QrPollStatus.EXPIRED -> break
                QrPollStatus.ERROR -> {
                    consecutiveErrors++
                    if (consecutiveErrors >= 5) {
                        status = "网络异常，请按「刷新二维码」重试"
                        break
                    }
                    delay((consecutiveErrors * 800L).coerceAtMost(3_200L))
                }
                else -> consecutiveErrors = 0
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnClickOutside = false,
            dismissOnBackPress = false
        )
    ) {
    Box(
        Modifier.fillMaxSize().background(Color(0xB805060A))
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
            Modifier.width(380.dp).background(p.surface, RoundedCornerShape(18.dp))
                .border(1.dp, p.border, RoundedCornerShape(18.dp)).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("哔哩哔哩扫码登录", color = p.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Box(Modifier.size(210.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFFE8EDF2)), contentAlignment = Alignment.Center) {
                qrImg?.let { Image(it, contentDescription = null, modifier = Modifier.size(196.dp)) }
                    ?: Text("加载中...", color = Color.DarkGray, fontSize = 13.sp)
            }
            Text(status, color = p.textSecondary, fontSize = 13.sp)
            Row(
                Modifier.focusProperties {
                    up = FocusRequester.Cancel
                    down = FocusRequester.Cancel
                },
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OndaFocusPill("刷新二维码", modifier = Modifier.focusProperties { left = FocusRequester.Cancel }, onClick = { refreshKey++ })
                OndaFocusPill("关闭", modifier = Modifier.focusRequester(closeFocus).focusProperties { right = FocusRequester.Cancel }, onClick = onDismiss)
            }
        }
    }
    }
}

