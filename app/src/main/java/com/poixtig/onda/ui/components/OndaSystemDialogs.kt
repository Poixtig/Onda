package com.poixtig.onda.ui.components

import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.poixtig.onda.OndaApp
import com.poixtig.onda.diag.OndaDiagnostics
import com.poixtig.onda.ui.theme.LocalOndaPalette
import com.poixtig.onda.update.OndaUpdateInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified Onda Update Dialog: theme-adaptive (Sky Blue in Light Mode, Sakura Pink in Dark Mode),
 * scrollable release notes, integrated download progress bar, and non-red amber error state.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaUpdateDialog(
    info: OndaUpdateInfo,
    downloadPct: Int,
    errorMessage: String?,
    onStartDownload: () -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalOndaPalette.current
    val scope = rememberCoroutineScope()
    val dlFocus = remember { FocusRequester() }
    val laterFocus = remember { FocusRequester() }
    val notesFocus = remember { FocusRequester() }
    val notesScroll = rememberScrollState()
    var notesFocused by remember { mutableStateOf(false) }
    val isDownloading = downloadPct >= 0

    Dialog(
        onDismissRequest = { if (!isDownloading) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnBackPress = false)
    ) {
        var dialogFocused by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            repeat(16) {
                delay(30)
                if (dialogFocused) return@LaunchedEffect
                runCatching { dlFocus.requestFocus() }
            }
        }
        Box(
            Modifier.fillMaxSize().background(Color(0xB805060A))
                .onFocusChanged { dialogFocused = it.hasFocus }
                .onPreviewKeyEvent { ev ->
                    if (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BACK) {
                        if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && !isDownloading) {
                            onDismiss()
                        }
                        true
                    } else false
                },
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier.width(540.dp)
                    .shadow(if (p.isDark) 0.dp else 16.dp, RoundedCornerShape(24.dp))
                    .background(p.surface, RoundedCornerShape(24.dp))
                    .border(1.dp, p.border, RoundedCornerShape(24.dp))
                    .padding(26.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OndaLittleTvLogo(size = 30.dp, tint = p.accent)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("发现新版本 v${info.versionName}", color = p.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text("线路：${info.sourceLabel} · code ${info.versionCode} · 覆盖安装不丢失数据", color = p.textSecondary, fontSize = 12.sp)
                    }
                }

                Box(
                    Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 210.dp)
                        .background(p.surfaceElevated, RoundedCornerShape(14.dp))
                        .border(if (notesFocused) 1.6.dp else 1.dp, if (notesFocused) p.accent else p.border, RoundedCornerShape(14.dp))
                        .focusRequester(notesFocus)
                        .onFocusChanged { notesFocused = it.isFocused }
                        .focusProperties {
                            left = FocusRequester.Cancel
                            right = FocusRequester.Cancel
                            up = FocusRequester.Cancel
                        }
                        .focusable()
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown) {
                                when (ev.nativeKeyEvent.keyCode) {
                                    KeyEvent.KEYCODE_DPAD_UP -> {
                                        if (notesScroll.value > 0) {
                                            scope.launch { notesScroll.animateScrollTo((notesScroll.value - 130).coerceAtLeast(0)) }
                                        }
                                        true
                                    }
                                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                                        if (notesScroll.value < notesScroll.maxValue) {
                                            scope.launch { notesScroll.animateScrollTo((notesScroll.value + 130).coerceAtMost(notesScroll.maxValue)) }
                                        } else {
                                            runCatching { dlFocus.requestFocus() }
                                        }
                                        true
                                    }
                                    else -> false
                                }
                            } else false
                        }
                        .padding(14.dp)
                ) {
                    Column(Modifier.fillMaxWidth().verticalScroll(notesScroll)) {
                        Text(
                            info.notes.ifBlank { "常规性能优化与体验改进，建议立即更新。" },
                            color = p.textPrimary,
                            fontSize = 14.sp,
                            lineHeight = 22.sp
                        )
                    }
                }

                if (isDownloading) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("正在下载更新包...", color = p.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("$downloadPct%", color = p.accentText, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(p.surfaceElevated)) {
                            Box(Modifier.fillMaxWidth((downloadPct / 100f).coerceIn(0f, 1f)).fillMaxHeight().background(p.accent, RoundedCornerShape(3.dp)))
                        }
                    }
                } else {
                    if (!errorMessage.isNullOrBlank()) {
                        Text("下载提示：$errorMessage", color = p.warning, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        OndaFocusPill(
                            label = "稍后再说",
                            active = false,
                            modifier = Modifier.weight(1f).focusRequester(laterFocus).focusProperties { up = notesFocus },
                            onClick = onDismiss
                        )
                        OndaFocusPill(
                            label = if (!errorMessage.isNullOrBlank()) "重试下载" else "立即更新",
                            active = true,
                            modifier = Modifier.weight(1f).focusRequester(dlFocus).focusProperties { up = notesFocus },
                            onClick = onStartDownload
                        )
                    }
                }
            }
        }
    }
}

/**
 * Unified Onda Diagnostics Log Search & Export Screen:
 * Full-screen theme-adaptive log finder (All / Errors / Crash filters) + unified 480dp Log Generator QR Modal.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaDiagnosticsDialog(
    app: OndaApp,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalOndaPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var filterMode by remember { mutableIntStateOf(0) } // 0=全部, 1=告警/错误, 2=崩溃记录
    var refreshTick by remember { mutableIntStateOf(0) }
    var showExportModal by remember { mutableStateOf(false) }

    val allLines = remember(refreshTick) { OndaDiagnostics.recentLines().reversed() }
    val qoeSummary = remember(allLines) { OndaDiagnostics.computeQoeSummary(allLines) }
    val filteredLines = remember(allLines, filterMode) {
        when (filterMode) {
            1 -> allLines.filter { it.contains(" ERR ") || it.contains("Error", true) || it.contains("Fail", true) || it.contains("[Crash]") }
            2 -> {
                val crash = OndaDiagnostics.lastCrash
                if (crash.isNotBlank()) listOf(crash) else allLines.filter { it.contains("[Crash]") }
            }
            else -> allLines
        }
    }

    val firstFocus = remember { FocusRequester() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnBackPress = false)
    ) {
        var dialogFocused by remember { mutableStateOf(false) }
        LaunchedEffect(showExportModal) {
            if (!showExportModal) {
                repeat(16) {
                    delay(30)
                    if (dialogFocused) return@LaunchedEffect
                    runCatching { firstFocus.requestFocus() }
                }
            }
        }
        Box(
            Modifier.fillMaxSize().background(p.background)
                .onFocusChanged { dialogFocused = it.hasFocus }
                .onPreviewKeyEvent { ev ->
                    if (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BACK && !showExportModal) {
                        if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0) {
                            onDismiss()
                        }
                        true
                    } else false
                }
        ) {
            Column(
                Modifier.fillMaxSize().padding(horizontal = 36.dp, vertical = 26.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Header
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OndaLittleTvLogo(size = 28.dp, tint = p.accent)
                        Column {
                            Text("诊断日志中心", color = p.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                            Text("共 ${allLines.size} 条运行记录 · $qoeSummary", color = p.textSecondary, fontSize = 12.sp)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OndaFocusPill("生成 / 扫码导出", active = true, modifier = Modifier.focusRequester(firstFocus)) {
                            showExportModal = true
                        }
                        OndaFocusPill("刷新", active = false) { refreshTick++ }
                        OndaFocusPill("返回", active = false, onClick = onDismiss)
                    }
                }

                // Filter bar
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OndaFocusPill("全部 (${allLines.size})", active = filterMode == 0) { filterMode = 0 }
                    OndaFocusPill("告警与错误", active = filterMode == 1) { filterMode = 1 }
                    OndaFocusPill("崩溃记录", active = filterMode == 2) { filterMode = 2 }
                }

                // Log list
                Box(
                    Modifier.weight(1f).fillMaxWidth()
                        .background(p.surface, RoundedCornerShape(18.dp))
                        .border(1.dp, p.border, RoundedCornerShape(18.dp))
                        .padding(14.dp)
                ) {
                    if (filteredLines.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                if (filterMode == 2) "当前版本暂无崩溃记录" else "暂无匹配的日志记录",
                                color = p.textSecondary,
                                fontSize = 15.sp
                            )
                        }
                    } else {
                        LazyColumn(
                            Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(filteredLines, key = { i, line -> "${filterMode}_${i}_${line.hashCode()}" }) { _, line ->
                                val isWarnOrErr = line.contains(" ERR ") || line.contains("Error", true) || line.contains("[Crash]") || line.startsWith("VersionCode=")
                                var focused by remember { mutableStateOf(false) }
                                Box(
                                    Modifier.fillMaxWidth()
                                        .onFocusChanged { focused = it.isFocused }
                                        .focusable()
                                        .background(
                                            if (focused) p.accent.copy(alpha = if (p.isDark) 0.22f else 0.14f) else p.surfaceElevated.copy(alpha = 0.65f),
                                            RoundedCornerShape(10.dp)
                                        )
                                        .border(1.dp, if (focused) p.accent else Color.Transparent, RoundedCornerShape(10.dp))
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = line,
                                        color = if (isWarnOrErr) p.warning else p.textPrimary,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        lineHeight = 17.sp,
                                        maxLines = if (focused) 12 else 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (showExportModal) {
                OndaLogExportModal(
                    app = app,
                    onExportLocal = {
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { OndaDiagnostics.exportToLocalFile(ctx) }
                            res.onSuccess { onToast("已导出本地报告：${it.name}") }
                                .onFailure { onToast("导出失败：${it.message}") }
                        }
                    },
                    onDismiss = { showExportModal = false }
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun OndaLogExportModal(
    app: OndaApp,
    onExportLocal: () -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalOndaPalette.current
    val scope = rememberCoroutineScope()
    var lanUrl by remember { mutableStateOf<String?>(null) }
    var qrBmp by remember { mutableStateOf<ImageBitmap?>(null) }
    var generating by remember { mutableStateOf(true) }
    var genTick by remember { mutableIntStateOf(0) }
    val closeFocus = remember { FocusRequester() }
    var modalFocused by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { app.lanLogServer.stop() }
    }

    LaunchedEffect(genTick) {
        generating = true
        delay(120)
        val result = withContext(Dispatchers.IO) {
            val u = app.lanLogServer.start(scope)
            val qr = u?.let { runCatching { generateQrBitmap(it, 320) }.getOrNull() }
            u to qr
        }
        if (!isActive) {
            app.lanLogServer.stop()
            return@LaunchedEffect
        }
        lanUrl = result.first
        qrBmp = result.second
        generating = false
        repeat(12) {
            delay(30)
            if (modalFocused) return@LaunchedEffect
            runCatching { closeFocus.requestFocus() }
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color(0xB805060A))
            .onFocusChanged { modalFocused = it.hasFocus }
            .onPreviewKeyEvent { ev ->
                if (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0) {
                        onDismiss()
                    }
                    true
                } else false
            },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.width(480.dp)
                .shadow(if (p.isDark) 0.dp else 16.dp, RoundedCornerShape(24.dp))
                .background(p.surface, RoundedCornerShape(24.dp))
                .border(1.dp, p.border, RoundedCornerShape(24.dp))
                .padding(26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("生成并导出诊断日志", color = p.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text("使用同一局域网下的手机扫码查看或一键下载 .txt 报告", color = p.textSecondary, fontSize = 13.sp)

            Box(
                Modifier.size(210.dp)
                    .background(Color(0xFFE8EDF2), RoundedCornerShape(16.dp))
                    .border(1.dp, p.border, RoundedCornerShape(16.dp))
                    .padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                when {
                    generating -> OndaInlineWaveLoader("正在生成...", textColor = Color(0xFF161B22))
                    qrBmp != null -> Image(qrBmp!!, contentDescription = "Onda LAN Log QR", modifier = Modifier.fillMaxSize())
                    else -> Text("未检测到局域网 IP", color = Color(0xFFB45309), fontSize = 13.sp)
                }
            }

            if (!lanUrl.isNullOrBlank()) {
                Text(lanUrl!!, color = p.accentText, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
            }

            Row(
                Modifier.fillMaxWidth().focusProperties {
                    up = FocusRequester.Cancel
                    down = FocusRequester.Cancel
                },
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OndaFocusPill(
                    "导出本地 .txt",
                    active = false,
                    modifier = Modifier.weight(1f).focusProperties { left = FocusRequester.Cancel },
                    onClick = onExportLocal
                )
                OndaFocusPill("重新生成", active = false, modifier = Modifier.weight(1f)) { genTick++ }
                OndaFocusPill(
                    "关闭",
                    active = true,
                    modifier = Modifier.weight(1f).focusRequester(closeFocus).focusProperties { right = FocusRequester.Cancel },
                    onClick = onDismiss
                )
            }
        }
    }
}
