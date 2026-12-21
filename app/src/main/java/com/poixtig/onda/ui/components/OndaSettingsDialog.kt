package com.poixtig.onda.ui.components

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.poixtig.onda.BuildConfig
import com.poixtig.onda.OndaApp
import com.poixtig.onda.data.prefs.AspectMode
import com.poixtig.onda.data.prefs.CacheLimitTier
import com.poixtig.onda.data.prefs.CodecPref
import com.poixtig.onda.data.prefs.DnsMode
import com.poixtig.onda.data.prefs.LiquidGlassMode
import com.poixtig.onda.data.prefs.OndaSettings
import com.poixtig.onda.data.prefs.OndaUpdateChannel
import com.poixtig.onda.data.prefs.QualityPref
import com.poixtig.onda.data.prefs.ThemeMode
import com.poixtig.onda.ui.theme.LocalOndaPalette
import com.poixtig.onda.update.OndaUpdateInfo
import com.poixtig.onda.update.OndaUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaSettingsDialog(
    app: OndaApp,
    settings: OndaSettings,
    availableUpdate: OndaUpdateInfo?,
    onUpdateFound: (OndaUpdateInfo?) -> Unit,
    dlnaStatusText: String = "",
    onToast: (String) -> Unit,
    onLogoutCleared: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val outerPalette = LocalOndaPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val firstFocus = remember { FocusRequester() }
    val updateRowFocus = remember { FocusRequester() }
    val diagRowFocus = remember { FocusRequester() }
    var lastChildFocus by remember { mutableStateOf<FocusRequester?>(null) }
    var downloadPct by remember { mutableIntStateOf(-1) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var showUpdateNotesModal by remember { mutableStateOf(false) }
    var updateErr by remember { mutableStateOf<String?>(null) }
    var showDiagnosticsModal by remember { mutableStateOf(false) }
    var cacheSizeText by remember { mutableStateOf("计算中...") }
    var isClearingCache by remember { mutableStateOf(false) }
    LaunchedEffect(settings.cacheLimitTier) {
        cacheSizeText = withContext(Dispatchers.IO) {
            String.format(Locale.US, "%.1f MB", app.getCacheSizeBytes() / (1024.0 * 1024.0))
        }
    }

    Dialog(
        onDismissRequest = { if (downloadPct < 0) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnBackPress = false)
    ) {
        var dialogFocused by remember { mutableStateOf(false) }
        LaunchedEffect(showUpdateNotesModal, showDiagnosticsModal) {
            if (!showUpdateNotesModal && !showDiagnosticsModal) {
                val target = lastChildFocus ?: firstFocus
                repeat(16) {
                    delay(30)
                    if (dialogFocused) return@LaunchedEffect
                    val ok = runCatching { target.requestFocus(); true }.getOrDefault(false)
                    if (!ok && target !== firstFocus) runCatching { firstFocus.requestFocus() }
                }
            }
        }
        Box(
            Modifier.fillMaxSize().background(Color(0x5A000000))
                .onFocusChanged { dialogFocused = it.hasFocus }
                .onPreviewKeyEvent { ev ->
                    if (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BACK && !showUpdateNotesModal && !showDiagnosticsModal) {
                        if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && downloadPct < 0) {
                            onDismiss()
                        }
                        true
                    } else false
                },
            contentAlignment = Alignment.Center
        ) {
            CompositionLocalProvider(
                LocalOndaPalette provides outerPalette.copy(
                    isDark = true,
                    surface = Color(0x40252A36),
                    surfaceElevated = Color(0x5532394A),
                    textPrimary = Color(0xFFF6F7FA),
                    textSecondary = Color(0xFFA9B2C3),
                    border = Color(0x2EFFFFFF)
                )
            ) {
                val p = LocalOndaPalette.current
                Row(
                    Modifier.fillMaxWidth(0.78f).fillMaxHeight(0.84f)
                        .tvOsGlassSurface(RoundedCornerShape(24.dp), dark = true)
                        .padding(22.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    LazyColumn(
                        Modifier.weight(1f).focusProperties { left = FocusRequester.Cancel; right = FocusRequester.Cancel },
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item { Text("Onda 设置 · v${BuildConfig.VERSION_NAME}", color = p.textPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold) }
                        item {
                            SettingRow("外观主题", settings.themeMode.label, Modifier.focusRequester(firstFocus)) {
                                val all = ThemeMode.entries
                                val next = all[(all.indexOf(settings.themeMode) + 1) % all.size]
                                app.preferences.update { it.copy(themeMode = next) }
                            }
                        }
                        item {
                            SettingRow("液态玻璃质感", settings.liquidGlassMode.label) {
                                val all = LiquidGlassMode.entries
                                val next = all[(all.indexOf(settings.liquidGlassMode) + 1) % all.size]
                                app.preferences.update { it.copy(liquidGlassMode = next) }
                                onToast("液态玻璃质感：${next.label}")
                            }
                        }
                        item {
                            SettingRow("减弱动态效果", if (settings.reduceMotion) "已开启（关闭扫光动效）" else "关闭（标准动效）") {
                                val next = !settings.reduceMotion
                                app.preferences.update { it.copy(reduceMotion = next) }
                                onToast(if (next) "已开启减弱动态效果" else "已恢复标准动效")
                            }
                        }
                        item {
                            SettingRow("网络 DNS 策略", settings.dnsMode.label) {
                                val all = DnsMode.entries
                                val next = all[(all.indexOf(settings.dnsMode) + 1) % all.size]
                                app.preferences.update { it.copy(dnsMode = next) }
                            }
                        }
                        item {
                            SettingRow("默认清晰度", settings.qualityPref.label) {
                                val all = QualityPref.entries
                                val next = all[(all.indexOf(settings.qualityPref) + 1) % all.size]
                                app.preferences.update { it.copy(qualityPref = next) }
                            }
                        }
                        item {
                            SettingRow("默认画面比例", settings.aspectMode.label) {
                                val all = AspectMode.entries
                                val next = all[(all.indexOf(settings.aspectMode) + 1) % all.size]
                                app.preferences.update { it.copy(aspectMode = next) }
                            }
                        }
                        item {
                            SettingRow("视频编码偏好", settings.effectiveCodecPref.label) {
                                val all = CodecPref.entries
                                val next = all[(all.indexOf(settings.effectiveCodecPref) + 1) % all.size]
                                app.preferences.update { it.copy(codecPref = next, forceH264 = (next == CodecPref.AVC)) }
                            }
                        }
                        item {
                            SettingRow("5 秒重复弹幕合并 (×N)", if (settings.danmakuDedupMerge) "已开启" else "已关闭") {
                                app.preferences.update { it.copy(danmakuDedupMerge = !it.danmakuDedupMerge) }
                            }
                        }
                        item {
                            SettingRow("人像防挡弹幕 (官方蒙版)", if (settings.danmakuAntiBlock) "开启" else "关闭") {
                                app.preferences.update { it.copy(danmakuAntiBlock = !it.danmakuAntiBlock) }
                            }
                        }
                        item {
                            SettingRow("自动跳过片头片尾 (OP/ED)", if (settings.skipOpEd) "已开启" else "已关闭") {
                                app.preferences.update { it.copy(skipOpEd = !it.skipOpEd) }
                            }
                        }
                        item {
                            SettingRow("极客播放信息浮窗", if (settings.showPlayerStats) "已开启" else "已关闭") {
                                app.preferences.update { it.copy(showPlayerStats = !it.showPlayerStats) }
                            }
                        }
                        item {
                            SettingRow("官方字幕字号", when { settings.subtitleSizeScale >= 1.35f -> "超大"; settings.subtitleSizeScale >= 1.15f -> "偏大"; else -> "标准" }) {
                                val next = when { settings.subtitleSizeScale < 1.1f -> 1.2f; settings.subtitleSizeScale < 1.3f -> 1.4f; else -> 1.0f }
                                app.preferences.update { it.copy(subtitleSizeScale = next) }
                            }
                        }
                        item {
                            SettingRow("开屏直接播放推荐流", if (settings.startupAutoPlayRecommend) "已开启" else "已关闭") {
                                app.preferences.update { it.copy(startupAutoPlayRecommend = !it.startupAutoPlayRecommend) }
                            }
                        }
                        item {
                            SettingRow("首页每行列数", "${settings.homeGridColumns} 列") {
                                val next = if (settings.homeGridColumns == 4) 3 else 4
                                app.preferences.update { it.copy(homeGridColumns = next) }
                            }
                        }
                        item {
                            SettingRow("播放页右上角时钟", if (settings.showClockCapsule) "已开启" else "已关闭") {
                                app.preferences.update { it.copy(showClockCapsule = !it.showClockCapsule) }
                            }
                        }
                        item {
                            SettingRow("缓存上限（自动清理）", settings.cacheLimitTier.label) {
                                val tiers = CacheLimitTier.entries
                                val next = tiers[(tiers.indexOf(settings.cacheLimitTier) + 1) % tiers.size]
                                app.preferences.update { it.copy(cacheLimitTier = next) }
                                onToast("缓存上限：${next.label}")
                                scope.launch {
                                    val rem = withContext(Dispatchers.IO) { app.enforceCacheQuota() }
                                    cacheSizeText = String.format(Locale.US, "%.1f MB", rem / (1024.0 * 1024.0))
                                }
                            }
                        }
                        item {
                            val limitSuffix = " / ${settings.cacheLimitTier.limitMb} MB"
                            SettingRow("当前缓存占用", if (isClearingCache) "清理中..." else "$cacheSizeText$limitSuffix · 点击清理") {
                                if (!isClearingCache) {
                                    isClearingCache = true
                                    scope.launch {
                                        val rem = withContext(Dispatchers.IO) {
                                            runCatching {
                                                coil.Coil.imageLoader(app).memoryCache?.clear()
                                                coil.Coil.imageLoader(app).diskCache?.clear()
                                                app.cacheDir.listFiles()?.forEach { f ->
                                                    if (!f.name.startsWith("onda-update-") && f.name != "updates") runCatching { f.deleteRecursively() }
                                                }
                                            }
                                            app.getCacheSizeBytes()
                                        }
                                        cacheSizeText = String.format(Locale.US, "%.1f MB", rem / (1024.0 * 1024.0))
                                        isClearingCache = false
                                        onToast("已清理应用缓存")
                                    }
                                }
                            }
                        }
                        item {
                            SettingRow("空降助手 (自动跳过恰饭)", if (settings.sponsorBlockEnabled) "已开启" else "已关闭") {
                                app.preferences.update { it.copy(sponsorBlockEnabled = !it.sponsorBlockEnabled) }
                            }
                        }
                        item {
                            SettingRow("官方 CC / AI 中文字幕", if (settings.subtitleEnabled) "已开启" else "已关闭") {
                                app.preferences.update { it.copy(subtitleEnabled = !it.subtitleEnabled) }
                            }
                        }
                        item {
                            val aiLbl = if (settings.danmakuAiLevel == 0) "关闭" else "${settings.danmakuAiLevel} 级"
                            SettingRow("弹幕智能云屏蔽", aiLbl) {
                                val next = (settings.danmakuAiLevel + 1) % 11
                                app.preferences.update { it.copy(danmakuAiLevel = next) }
                            }
                        }
                        item {
                            val aLbl = when {
                                settings.danmakuAreaRatio <= 0.30f -> "1/4 屏 (25%)"
                                settings.danmakuAreaRatio <= 0.55f -> "半屏 (50%)"
                                settings.danmakuAreaRatio <= 0.80f -> "3/4 屏 (75%)"
                                else -> "全屏 (100%)"
                            }
                            SettingRow("弹幕占屏比", aLbl) {
                                val areas = listOf(0.25f, 0.50f, 0.75f, 1.0f)
                                val idx = areas.indexOfFirst { kotlin.math.abs(it - settings.danmakuAreaRatio) < 0.08f }.coerceAtLeast(0)
                                app.preferences.update { it.copy(danmakuAreaRatio = areas[(idx + 1) % areas.size]) }
                            }
                        }
                        item {
                            SettingRow("屏蔽彩色弹幕", if (settings.danmakuBlockColor) "已开启" else "已关闭") {
                                app.preferences.update { it.copy(danmakuBlockColor = !it.danmakuBlockColor) }
                            }
                        }
                        item {
                            val castLabel = if (settings.dlnaCastEnabled) dlnaStatusText.ifBlank { "已开启 (Onda)" } else "已关闭"
                            SettingRow("原生投屏接收 (DLNA)", castLabel) {
                                val next = !settings.dlnaCastEnabled
                                app.preferences.update { it.copy(dlnaCastEnabled = next) }
                                onToast(if (next) "已开启原生投屏接收（设备名：Onda）" else "已关闭原生投屏接收")
                            }
                        }
                        item {
                            SettingRow("更新通道", settings.updateChannel.label) {
                                val next = if (settings.updateChannel == OndaUpdateChannel.STABLE) {
                                    OndaUpdateChannel.BETA
                                } else {
                                    OndaUpdateChannel.STABLE
                                }
                                app.preferences.update { it.copy(updateChannel = next) }
                                onUpdateFound(null)
                                onToast("更新通道已切换为：${next.label}")
                            }
                        }
                        item {
                            val updStatus = when {
                                downloadPct >= 0 -> "正在加速下载 $downloadPct%"
                                checkingUpdate -> "正在多镜像并发测速..."
                                availableUpdate != null -> "发现新版本 v${availableUpdate.versionName}（查看更新日志）"
                                else -> "点击立即检查"
                            }
                            SettingRow("检查应用更新", updStatus, Modifier.focusRequester(updateRowFocus)) {
                                if (checkingUpdate || downloadPct >= 0) return@SettingRow
                                if (availableUpdate != null) {
                                    lastChildFocus = updateRowFocus
                                    updateErr = null
                                    showUpdateNotesModal = true
                                } else {
                                    checkingUpdate = true
                                    onToast("正在检测 ${settings.updateChannel.label} 更新...")
                                    scope.launch {
                                        OndaUpdater.checkLatest(app.httpClient, settings.updateChannel)
                                            .onSuccess { info ->
                                                checkingUpdate = false
                                                onUpdateFound(info)
                                                if (info != null) {
                                                    lastChildFocus = updateRowFocus
                                                    updateErr = null
                                                    showUpdateNotesModal = true
                                                } else {
                                                    onToast("当前已是最新版本")
                                                }
                                            }
                                            .onFailure {
                                                checkingUpdate = false
                                                onToast("检查更新失败：${it.message}")
                                            }
                                    }
                                }
                            }
                        }
                        if (downloadPct >= 0) {
                            item { Text("正在下载安装包... $downloadPct%", color = p.pink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                        }
                        item {
                            SettingRow("诊断日志（查找与导出）", "查看 / 扫码导出", Modifier.focusRequester(diagRowFocus)) {
                                lastChildFocus = diagRowFocus
                                showDiagnosticsModal = true
                            }
                        }
                        if (settings.isLoggedIn) {
                            item {
                                SettingRow("退出登录 (${settings.nickname.ifBlank { settings.dedeUserId }})", "清除会话") {
                                    app.preferences.update { it.copy(sessdata = "", biliJct = "", dedeUserId = "", nickname = "") }
                                    onLogoutCleared()
                                    onToast("已退出登录")
                                }
                            }
                        }
                    }
                }
            }
            if (showUpdateNotesModal && availableUpdate != null) {
                OndaUpdateDialog(
                    info = availableUpdate,
                    downloadPct = downloadPct,
                    errorMessage = updateErr,
                    onStartDownload = {
                        updateErr = null
                        downloadPct = 0
                        scope.launch {
                            OndaUpdater.downloadApk(ctx, app.httpClient, availableUpdate) { downloadPct = it }
                                .onSuccess { f ->
                                    downloadPct = -1
                                    showUpdateNotesModal = false
                                    val launched = OndaUpdater.launchInstaller(ctx, f)
                                    if (!launched) {
                                        onToast("请允许安装未知应用后重试，安装包已下载")
                                    }
                                }
                                .onFailure {
                                    downloadPct = -1
                                    updateErr = it.message ?: "网络异常"
                                }
                        }
                    },
                    onDismiss = {
                        if (downloadPct < 0) {
                            updateErr = null
                            showUpdateNotesModal = false
                        }
                    }
                )
            }
            if (showDiagnosticsModal) {
                OndaDiagnosticsDialog(
                    app = app,
                    onToast = onToast,
                    onDismiss = { showDiagnosticsModal = false }
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SettingRow(title: String, value: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = LocalOndaPalette.current
    var f by remember { mutableStateOf(false) }
    Row(
        modifier = modifier.fillMaxWidth()
            .onFocusChanged { f = it.isFocused }
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                    onClick(); true
                } else false
            }
            .background(if (f) p.pink else p.surfaceElevated, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            title,
            color = if (f) Color(0xFFE4E7ED) else p.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            value,
            color = if (f) Color(0xFFE4E7ED) else p.textSecondary,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

